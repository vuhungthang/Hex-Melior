package ly.anoma.hex.language

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.zip.ZipException
import java.util.zip.ZipFile
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.words.Json
import ly.anoma.hex.words.JsonRefusal
import ly.anoma.hex.words.StrictJson

/** Size ceilings for an unpacked pack: count, per-file and total. The shipped pl-1 pack has 6 entries and
 * 10,516,417 unpacked bytes; these limits leave room for a future version without accepting a zip bomb. */
internal data class PackLimits(
    val maxEntries: Int = 16,
    val maxFileBytes: Long = 16_000_000L,
    val maxTotalBytes: Long = 24_000_000L,
    val maxManifestBytes: Long = 64_000L,
    val maxLayoutBytes: Long = 64_000L,
    val maxLicenseBytes: Long = 256_000L,
)

/** A validation failure carrying the page-facing reason. */
internal class PackRefusal(val error: PackError) : Exception(error.message, null, false, false)

/** A validated manifest parsed from `manifest.json`, matching the bundled catalogue or an installed pack. */
internal data class PackManifest(
    val id: String,
    val languageTag: String,
    val name: String,
    val nativeName: String,
    val version: Int,
    val minAppVersionCode: Int,
    val capabilities: PackCapabilities,
    val files: Map<String, PackFile>,
    val totalBytes: Long,
) {
    internal data class PackFile(val size: Long, val sha256: String)
}

/** Bounded extraction and full validation of a pack archive, plus the cheap checks used when an installed
 * version is read again after a restart. Never leaves partial output on a failure: callers remove staging. */
internal object PackArchive {
    internal class Extracted(val manifest: PackManifest, val layout: PackedLayout)
    internal class Inspected(val manifest: PackManifest, val layout: PackedLayout)

    private val SHA256 = Regex("[0-9a-f]{64}")

    fun allowedNames(languageTag: String): Set<String> = setOf(
        "manifest.json", "layout.json", "LICENSES.txt",
        "$languageTag.hextm", "$languageTag.valid", "$languageTag.capitals",
    )

    fun requiredNames(languageTag: String): Set<String> = setOf(
        "manifest.json", "layout.json", "LICENSES.txt", "$languageTag.hextm", "$languageTag.valid",
    )

    /** Unpacks [zip] into [staging] (which must be empty), then verifies the manifest, layout, validity list,
     * capitals list and HXTM model. [entry] pins the expected id, language, version, minimum app version and
     * capabilities; the caller has already checked the zip's own size and SHA-256. */
    fun extract(zip: File, staging: File, entry: CatalogueEntry, appVersionCode: Int,
                limits: PackLimits = PackLimits()): Extracted {
        if (staging.exists() && staging.list()?.isNotEmpty() == true) throw PackRefusal(PackError.Storage)
        if (!staging.exists() && !staging.mkdirs()) throw PackRefusal(PackError.Storage)
        val allowed = allowedNames(entry.languageTag)
        val extracted = LinkedHashMap<String, File>()
        var count = 0
        var total = 0L
        val buffer = ByteArray(64 * 1024)
        try {
            ZipFile(zip).use { archive ->
                val entries = archive.entries()
                while (entries.hasMoreElements()) {
                    val next = entries.nextElement()
                    val name = next.name
                    if (next.isDirectory || !safeName(name) || name !in allowed || name in extracted ||
                        count >= limits.maxEntries) throw PackRefusal(PackError.Archive)
                    count++
                    val declared = next.size
                    if (declared > limits.maxFileBytes) throw PackRefusal(PackError.Archive)
                    val canonical = staging.canonicalFile
                    val output = File(staging, name)
                    if (output.canonicalFile.parentFile != canonical) throw PackRefusal(PackError.Archive)
                    var written = 0L
                    val head = ByteArray(4)
                    var headCount = 0
                    archive.getInputStream(next).use { input ->
                        FileOutputStream(output).use { out ->
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (headCount < 4) {
                                    val copied = minOf(read, 4 - headCount)
                                    System.arraycopy(buffer, 0, head, headCount, copied)
                                    headCount += copied
                                }
                                written += read
                                total += read
                                if (written > limits.maxFileBytes || total > limits.maxTotalBytes)
                                    throw PackRefusal(PackError.Archive)
                                out.write(buffer, 0, read)
                            }
                            out.fd.sync()
                        }
                    }
                    rejectExecutableHead(head, headCount)
                    if (declared >= 0 && written != declared) throw PackRefusal(PackError.Archive)
                    extracted[name] = output
                }
            }
        } catch (e: PackRefusal) {
            throw e
        } catch (_: ZipException) {
            throw PackRefusal(PackError.Archive)
        } catch (_: IOException) {
            throw PackRefusal(PackError.Archive)
        }
        for (required in requiredNames(entry.languageTag)) if (required !in extracted) throw PackRefusal(PackError.Archive)
        val manifestFile = extracted.getValue("manifest.json")
        if (manifestFile.length() > limits.maxManifestBytes) throw PackRefusal(PackError.Manifest)
        val manifest = parseManifest(manifestFile.readBytes(), entry, appVersionCode, limits,
            validateAppVersion = true, enforceCatalogueCapabilities = true)
        if (extracted.keys != manifest.files.keys + "manifest.json") throw PackRefusal(PackError.Manifest)
        // Hash and validate text files from one read each; only the memory-mapped model is hashed streaming.
        val contents = HashMap<String, ByteArray>()
        val modelName = "${entry.languageTag}.hextm"
        for ((name, declared) in manifest.files) {
            val file = extracted[name] ?: throw PackRefusal(PackError.Manifest)
            if (file.length() != declared.size) throw PackRefusal(PackError.Manifest)
            if (name == modelName) {
                if (sha256Hex(file) != declared.sha256) throw PackRefusal(PackError.Manifest)
            } else {
                val bytes = file.readBytes()
                if (bytes.size.toLong() != declared.size || sha256Hex(bytes) != declared.sha256)
                    throw PackRefusal(PackError.Manifest)
                contents[name] = bytes
            }
        }
        val layout = parseLayout(contents.getValue("layout.json"), entry.languageTag, limits.maxLayoutBytes)
        validateText(contents.getValue("LICENSES.txt"), limits.maxLicenseBytes)
        validateValid(contents.getValue("${entry.languageTag}.valid"), limits)
        val capitalsName = "${entry.languageTag}.capitals"
        contents[capitalsName]?.let { validateCapitals(it, limits) }
        val capitals = extracted[capitalsName]
        if (!TypingModel.verified(extracted.getValue(modelName), entry.languageTag,
                extracted.getValue("${entry.languageTag}.valid"), capitals))
            throw PackRefusal(PackError.Model)
        return Extracted(manifest, layout)
    }

    /** Validates an installed version's manifest, directory contents, expected catalogue identity (language,
     * capabilities and, for the current or pointer-named version, version/unpacked size) and layout without
     * reading/hashing every data file. Hash and structure verification then runs in [verifyInstalled] on the
     * store's background maintenance thread. */
    fun inspectInstalled(directory: File, entry: CatalogueEntry?, appVersionCode: Int,
                         limits: PackLimits = PackLimits(), activeVersion: Int? = null): Inspected {
        val manifestFile = File(directory, "manifest.json")
        if (!manifestFile.isFile || manifestFile.length() > limits.maxManifestBytes)
            throw PackRefusal(PackError.Manifest)
        val manifest = parseManifest(manifestFile.readBytes(), null, appVersionCode, limits,
            validateAppVersion = true, enforceCatalogueCapabilities = false)
        if (entry != null) {
            if (manifest.id != entry.id || manifest.languageTag != entry.languageTag ||
                manifest.name != entry.name || manifest.nativeName != entry.nativeName ||
                manifest.capabilities != entry.capabilities)
                throw PackRefusal(PackError.Manifest)
            val expectedVersion = activeVersion ?: entry.version
            if (manifest.version != expectedVersion || manifest.version > entry.version)
                throw PackRefusal(PackError.Manifest)
            if (manifest.minAppVersionCode != entry.minAppVersionCode) throw PackRefusal(PackError.Manifest)
        } else if (activeVersion != null && manifest.version != activeVersion) {
            throw PackRefusal(PackError.Manifest)
        }
        val language = manifest.languageTag
        val expected = manifest.files.keys + "manifest.json"
        val onDisk = directory.listFiles().orEmpty().map { it.name }.toSet()
        if (onDisk != expected || onDisk.any { !File(directory, it).isFile }) throw PackRefusal(PackError.Manifest)
        for ((name, declared) in manifest.files) {
            val file = File(directory, name)
            if (file.length() != declared.size) throw PackRefusal(PackError.Manifest)
        }
        val layout = parseLayout(File(directory, "layout.json").readBytes(), language, limits.maxLayoutBytes)
        return Inspected(manifest, layout)
    }

    /** Full background verification of an installed version: every file's stored SHA-256 and size, text,
     * validity/capitals lists and the deep HXTM structural validation, before the decoder may use it. */
    fun verifyInstalled(directory: File, manifest: PackManifest, limits: PackLimits = PackLimits()) {
        val language = manifest.languageTag
        val modelName = "$language.hextm"
        val contents = HashMap<String, ByteArray>()
        for ((name, declared) in manifest.files) {
            val file = File(directory, name)
            if (!file.isFile || file.length() != declared.size) throw PackRefusal(PackError.Manifest)
            if (name == modelName) {
                if (sha256Hex(file) != declared.sha256) throw PackRefusal(PackError.Manifest)
            } else {
                val bytes = file.readBytes()
                if (bytes.size.toLong() != declared.size || sha256Hex(bytes) != declared.sha256)
                    throw PackRefusal(PackError.Manifest)
                contents[name] = bytes
            }
        }
        parseLayout(contents.getValue("layout.json"), language, limits.maxLayoutBytes)
        validateText(contents.getValue("LICENSES.txt"), limits.maxLicenseBytes)
        validateValid(contents.getValue("$language.valid"), limits)
        contents["$language.capitals"]?.let { validateCapitals(it, limits) }
        val capitals = File(directory, "$language.capitals").takeIf { it.isFile }
        if (!TypingModel.verified(File(directory, modelName), language,
                File(directory, "$language.valid"), capitals))
            throw PackRefusal(PackError.Model)
    }

    /** Reads and fully validates an installed version directory after activation or restart. File sizes must
     * match the manifest, JSON and the HXTM header are checked, and the validity/capitals files must end with a
     * newline; the full list scan and file hashes happened when the version was extracted. */
    fun loadInstalled(directory: File, appVersionCode: Int, limits: PackLimits = PackLimits()): InstalledPack {
        val inspected = inspectInstalled(directory, null, appVersionCode, limits)
        verifyInstalled(directory, inspected.manifest, limits)
        val manifest = inspected.manifest
        return InstalledPack(
            id = manifest.id, languageTag = manifest.languageTag, name = manifest.name, nativeName = manifest.nativeName,
            version = manifest.version, minAppVersionCode = manifest.minAppVersionCode,
            capabilities = manifest.capabilities, directory = directory, layout = inspected.layout,
            installedBytes = manifest.totalBytes,
        )
    }

    private fun parseManifest(bytes: ByteArray, entry: CatalogueEntry?, appVersionCode: Int, limits: PackLimits,
                              validateAppVersion: Boolean, enforceCatalogueCapabilities: Boolean): PackManifest {
        val root = parseJsonObject(bytes, PackError.Manifest)
        val top = setOf("schema", "id", "languageTag", "name", "nativeName", "version", "minAppVersionCode",
            "capabilities", "files", "totalBytes")
        if (root.members.keys != top) throw PackRefusal(PackError.Manifest)
        if (int(root, "schema") != 1) throw PackRefusal(PackError.Manifest)
        val id = string(root, "id")
        val language = string(root, "languageTag")
        val name = string(root, "name")
        val nativeName = string(root, "nativeName")
        val version = int(root, "version")
        val minApp = int(root, "minAppVersionCode")
        if (id.isBlank() || language.isBlank() || name.isBlank() || nativeName.isBlank() ||
            version < 1 || minApp < 1) throw PackRefusal(PackError.Manifest)
        if (entry != null) {
            if (id != entry.id || language != entry.languageTag || name != entry.name ||
                nativeName != entry.nativeName || version != entry.version) throw PackRefusal(PackError.Manifest)
            if (minApp != entry.minAppVersionCode) throw PackRefusal(PackError.Manifest)
        }
        if (validateAppVersion && minApp > appVersionCode) throw PackRefusal(PackError.AppTooOld)
        val capabilities = parseCapabilities(root)
        if (enforceCatalogueCapabilities && entry != null && capabilities != entry.capabilities)
            throw PackRefusal(PackError.Manifest)
        val filesObject = obj(root, "files")
        val required = requiredNames(language) - "manifest.json"
        val allowed = allowedNames(language) - "manifest.json"
        if (!filesObject.members.keys.containsAll(required) || filesObject.members.keys.any { it !in allowed })
            throw PackRefusal(PackError.Manifest)
        val files = LinkedHashMap<String, PackManifest.PackFile>()
        var sum = 0L
        for ((fileName, value) in filesObject.members) {
            val file = value as? Json.Obj ?: throw PackRefusal(PackError.Manifest)
            if (file.members.keys != setOf("size", "sha256")) throw PackRefusal(PackError.Manifest)
            val size = long(file, "size")
            val sha = string(file, "sha256")
            val cap = when (fileName) {
                "LICENSES.txt" -> limits.maxLicenseBytes
                "layout.json" -> limits.maxLayoutBytes
                "manifest.json" -> limits.maxManifestBytes
                else -> limits.maxFileBytes
            }
            if (size !in 1..cap || !SHA256.matches(sha)) throw PackRefusal(PackError.Manifest)
            sum += size
            files[fileName] = PackManifest.PackFile(size, sha)
        }
        val total = long(root, "totalBytes")
        if (total != sum || total > limits.maxTotalBytes) throw PackRefusal(PackError.Manifest)
        if (entry != null && total != entry.unpackedBytes) throw PackRefusal(PackError.Manifest)
        return PackManifest(id, language, name, nativeName, version, minApp, capabilities, files, total)
    }

    private fun parseCapabilities(root: Json.Obj): PackCapabilities {
        val caps = obj(root, "capabilities")
        val keys = setOf("layout", "longPress", "suggestions", "correction", "autocorrect", "capitals")
        if (caps.members.keys != keys) throw PackRefusal(PackError.Manifest)
        return PackCapabilities(bool(caps, "layout"), bool(caps, "longPress"), bool(caps, "suggestions"),
            bool(caps, "correction"), bool(caps, "autocorrect"), bool(caps, "capitals"))
    }

    private fun parseLayout(bytes: ByteArray, languageTag: String, maxBytes: Long): PackedLayout {
        if (bytes.size > maxBytes) throw PackRefusal(PackError.Layout)
        val root = parseJsonObject(bytes, PackError.Layout)
        if (root.members.keys != setOf("schema", "languageTag", "rows", "holds"))
            throw PackRefusal(PackError.Layout)
        if (int(root, "schema") != 1 || string(root, "languageTag") != languageTag)
            throw PackRefusal(PackError.Layout)
        val rowsJson = root.members["rows"] as? Json.Arr ?: throw PackRefusal(PackError.Layout)
        if (rowsJson.items.size != 3) throw PackRefusal(PackError.Layout)
        val rows = rowsJson.items.map { item ->
            val row = (item as? Json.Str)?.value ?: throw PackRefusal(PackError.Layout)
            if (row.length !in 1..16) throw PackRefusal(PackError.Layout)
            for (c in row) if (!c.isLetter() || c != c.lowercaseChar()) throw PackRefusal(PackError.Layout)
            row
        }
        val allKeys = rows.joinToString("")
        if (allKeys.length != allKeys.toSet().size) throw PackRefusal(PackError.Layout)
        val holdsJson = obj(root, "holds")
        val holds = LinkedHashMap<Char, List<String>>()
        for ((key, value) in holdsJson.members) {
            if (key.length != 1) throw PackRefusal(PackError.Layout)
            val letter = key[0]
            if (!letter.isLetter() || letter != letter.lowercaseChar() || letter !in allKeys)
                throw PackRefusal(PackError.Layout)
            val list = (value as? Json.Arr)?.items?.map {
                (it as? Json.Str)?.value ?: throw PackRefusal(PackError.Layout)
            } ?: throw PackRefusal(PackError.Layout)
            if (list.isEmpty() || list.first() != key || list.any { it.length != 1 || !it[0].isLetter() })
                throw PackRefusal(PackError.Layout)
            if (list.toSet().size != list.size) throw PackRefusal(PackError.Layout)
            holds[letter] = list
        }
        return PackedLayout(languageTag, rows, holds)
    }

    private fun validateText(bytes: ByteArray, maxBytes: Long) {
        if (bytes.size.toLong() !in 1..maxBytes) throw PackRefusal(PackError.Manifest)
        utf8(bytes, PackError.Manifest)
        if (bytes.any { it == 0.toByte() }) throw PackRefusal(PackError.Manifest)
    }

    private fun validateValid(bytes: ByteArray, limits: PackLimits) {
        if (bytes.size.toLong() !in 1..limits.maxFileBytes) throw PackRefusal(PackError.Manifest)
        if (bytes.last() != '\n'.code.toByte()) throw PackRefusal(PackError.Manifest)
        var start = 0
        var prevStart = -1
        var prevEnd = -1
        var lines = 0
        while (start < bytes.size) {
            var end = start
            while (end < bytes.size && bytes[end] != '\n'.code.toByte()) end++
            if (end == bytes.size) throw PackRefusal(PackError.Manifest)
            if (end == start) throw PackRefusal(PackError.Manifest)
            var tab = -1
            for (i in start until end) {
                val b = bytes[i].toInt() and 0xff
                if (b == 0 || b == '\r'.code) throw PackRefusal(PackError.Manifest)
                if (b == '\t'.code && i > start && tab < 0) tab = i
                else if (b == '\t'.code) throw PackRefusal(PackError.Manifest)
            }
            val wordEnd = if (tab >= 0) tab else end
            if (wordEnd == start) throw PackRefusal(PackError.Manifest)
            if (!validWord(bytes, start, wordEnd)) throw PackRefusal(PackError.Manifest)
            if (tab >= 0) parseNumber(bytes, tab + 1, end, 255)
            if (prevStart >= 0 && compareUnsigned(bytes, prevStart, prevEnd, start, wordEnd) >= 0)
                throw PackRefusal(PackError.Manifest)
            prevStart = start
            prevEnd = wordEnd
            start = end + 1
            if (++lines > 3_000_000) throw PackRefusal(PackError.Manifest)
        }
    }

    private fun validateCapitals(bytes: ByteArray, limits: PackLimits) {
        if (bytes.size.toLong() !in 1..limits.maxFileBytes) throw PackRefusal(PackError.Manifest)
        if (bytes.last() != '\n'.code.toByte()) throw PackRefusal(PackError.Manifest)
        var start = 0
        var prevStart = -1
        var prevEnd = -1
        var lines = 0
        while (start < bytes.size) {
            var end = start
            while (end < bytes.size && bytes[end] != '\n'.code.toByte()) end++
            if (end == bytes.size || end == start) throw PackRefusal(PackError.Manifest)
            var tab = -1
            for (i in start until end) {
                val b = bytes[i].toInt() and 0xff
                if (b == 0 || b == '\r'.code) throw PackRefusal(PackError.Manifest)
                if (b == '\t'.code) { if (tab >= 0 || i == start) throw PackRefusal(PackError.Manifest); tab = i }
            }
            if (tab < 0 || tab + 1 >= end) throw PackRefusal(PackError.Manifest)
            if (!validWord(bytes, start, tab)) throw PackRefusal(PackError.Manifest)
            parseNumber(bytes, tab + 1, end, 100)
            if (prevStart >= 0 && compareUnsigned(bytes, prevStart, prevEnd, start, tab) >= 0)
                throw PackRefusal(PackError.Manifest)
            prevStart = start
            prevEnd = tab
            start = end + 1
            if (++lines > 3_000_000) throw PackRefusal(PackError.Manifest)
        }
    }

    /** Strict UTF-8, lowercase, 1–64 uppercase-free letters (BMP, matching the previous Char checks), no
     * per-word String or decoder allocation. */
    private fun validWord(bytes: ByteArray, start: Int, end: Int): Boolean {
        if (start >= end) return false
        var i = start
        var length = 0
        while (i < end) {
            val b0 = bytes[i].toInt() and 0xff
            val cp: Int
            val next: Int
            when {
                b0 < 0x80 -> { cp = b0; next = i + 1 }
                b0 in 0xC2..0xDF -> {
                    if (i + 1 >= end) return false
                    val b1 = bytes[i + 1].toInt() and 0xff
                    if (b1 !in 0x80..0xBF) return false
                    cp = ((b0 and 0x1F) shl 6) or (b1 and 0x3F)
                    next = i + 2
                }
                b0 in 0xE0..0xEF -> {
                    if (i + 2 >= end) return false
                    val b1 = bytes[i + 1].toInt() and 0xff
                    val b2 = bytes[i + 2].toInt() and 0xff
                    val firstOk = when (b0) {
                        0xE0 -> b1 in 0xA0..0xBF
                        0xED -> b1 in 0x80..0x9F
                        else -> b1 in 0x80..0xBF
                    }
                    if (!firstOk || b2 !in 0x80..0xBF) return false
                    cp = ((b0 and 0x0F) shl 12) or ((b1 and 0x3F) shl 6) or (b2 and 0x3F)
                    next = i + 3
                }
                b0 in 0xF0..0xF4 -> {
                    if (i + 3 >= end) return false
                    val b1 = bytes[i + 1].toInt() and 0xff
                    val b2 = bytes[i + 2].toInt() and 0xff
                    val b3 = bytes[i + 3].toInt() and 0xff
                    val firstOk = when (b0) {
                        0xF0 -> b1 in 0x90..0xBF
                        0xF4 -> b1 in 0x80..0x8F
                        else -> b1 in 0x80..0xBF
                    }
                    if (!firstOk || b2 !in 0x80..0xBF || b3 !in 0x80..0xBF) return false
                    cp = ((b0 and 0x07) shl 18) or ((b1 and 0x3F) shl 12) or
                        ((b2 and 0x3F) shl 6) or (b3 and 0x3F)
                    next = i + 4
                }
                else -> return false
            }
            if (cp > 0xFFFF || !Character.isLetter(cp) || Character.toLowerCase(cp) != cp) return false
            if (++length > 64) return false
            i = next
        }
        return length in 1..64
    }

    /** A decimal field with at most [max]; rejects empty, non-digits and values above [max]. */
    private fun parseNumber(bytes: ByteArray, from: Int, to: Int, max: Int): Int {
        if (from >= to) throw PackRefusal(PackError.Manifest)
        var value = 0
        for (i in from until to) {
            val b = bytes[i].toInt() and 0xff
            val digit = b - '0'.code
            if (digit !in 0..9 || value > (max - digit) / 10) throw PackRefusal(PackError.Manifest)
            value = value * 10 + digit
        }
        return value
    }

    private fun compareUnsigned(bytes: ByteArray, aStart: Int, aEnd: Int, bStart: Int, bEnd: Int): Int {
        val aLen = aEnd - aStart; val bLen = bEnd - bStart
        for (i in 0 until minOf(aLen, bLen)) {
            val diff = (bytes[aStart + i].toInt() and 0xff) - (bytes[bStart + i].toInt() and 0xff)
            if (diff != 0) return diff
        }
        return aLen - bLen
    }

    private fun rejectExecutableHead(head: ByteArray, count: Int) {
        if (count >= 4 && head[0] == 0x7f.toByte() && head[1] == 'E'.code.toByte() &&
            head[2] == 'L'.code.toByte() && head[3] == 'F'.code.toByte()) throw PackRefusal(PackError.Archive)
        if (count >= 2 && ((head[0] == 'M'.code.toByte() && head[1] == 'Z'.code.toByte()) ||
                (head[0] == '#'.code.toByte() && head[1] == '!'.code.toByte()))) throw PackRefusal(PackError.Archive)
    }

    private fun safeName(name: String): Boolean =
        name.isNotEmpty() && name.length <= 64 && name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "._-" } &&
            !name.startsWith('.') && !name.contains("..")

    private fun parseJsonObject(bytes: ByteArray, error: PackError): Json.Obj {
        val text = utf8(bytes, error)
        if ('\u0000' in text) throw PackRefusal(error)
        return try {
            StrictJson.parse(text) as? Json.Obj ?: throw PackRefusal(error)
        } catch (_: JsonRefusal) {
            throw PackRefusal(error)
        }
    }

    private fun utf8(bytes: ByteArray, error: PackError): String = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        throw PackRefusal(error)
    }

    private fun obj(parent: Json.Obj, key: String): Json.Obj =
        parent.members[key] as? Json.Obj ?: throw PackRefusal(PackError.Manifest)

    private fun string(parent: Json.Obj, key: String): String =
        (parent.members[key] as? Json.Str)?.value ?: throw PackRefusal(PackError.Manifest)

    private fun bool(parent: Json.Obj, key: String): Boolean =
        (parent.members[key] as? Json.Bool)?.value ?: throw PackRefusal(PackError.Manifest)

    private fun int(parent: Json.Obj, key: String): Int {
        val text = (parent.members[key] as? Json.Num)?.text ?: throw PackRefusal(PackError.Manifest)
        return if (Regex("-?[0-9]{1,9}").matches(text)) text.toIntOrNull() ?: throw PackRefusal(PackError.Manifest)
        else throw PackRefusal(PackError.Manifest)
    }

    private fun long(parent: Json.Obj, key: String): Long {
        val text = (parent.members[key] as? Json.Num)?.text ?: throw PackRefusal(PackError.Manifest)
        return if (Regex("-?[0-9]{1,18}").matches(text)) text.toLongOrNull() ?: throw PackRefusal(PackError.Manifest)
        else throw PackRefusal(PackError.Manifest)
    }
}

internal fun sha256Hex(bytes: ByteArray): String =
    hexDigest(MessageDigest.getInstance("SHA-256").digest(bytes))

internal fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(128 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return hexDigest(digest.digest())
}

internal fun hexDigest(digest: ByteArray): String {
    val digits = "0123456789abcdef"
    val chars = CharArray(digest.size * 2)
    for (i in digest.indices) {
        val value = digest[i].toInt() and 0xff
        chars[i * 2] = digits[value ushr 4]
        chars[i * 2 + 1] = digits[value and 0x0f]
    }
    return String(chars)
}
