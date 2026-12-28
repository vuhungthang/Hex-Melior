package ly.anoma.hex.language

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Test-only pack fixtures: tiny manifests around the real committed Polish HXTM model and capitals. */
internal object PackTestFixtures {
    private val repo = File("../..").canonicalFile
    val model: ByteArray by lazy { File(repo, "ios/HEXKeyboard/TypingModel/pl.hextm").readBytes() }
    val capitals: ByteArray by lazy { File(repo, "ios/HEXKeyboard/TypingModel/pl.capitals").readBytes() }
    val neverSuggest = File("src/main/assets/typing/never-suggest.tsv").canonicalFile
    val capabilities = PackCapabilities(layout = true, longPress = true, suggestions = true, correction = true,
        autocorrect = false, capitals = true)

    private val layout = """
        {
          "schema": 1,
          "languageTag": "pl",
          "rows": ["qwertyuiop", "asdfghjkl", "zxcvbnm"],
          "holds": {
            "a": ["a", "ą"], "c": ["c", "ć"], "e": ["e", "ę"], "l": ["l", "ł"],
            "n": ["n", "ń"], "o": ["o", "ó"], "s": ["s", "ś"], "z": ["z", "ż", "ź"]
          }
        }
    """.trimIndent() + "\n"

    val layoutBytes: ByteArray get() = layout.toByteArray(Charsets.UTF_8)

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun compareUtf8(a: String, b: String): Int {
        val x = a.toByteArray(Charsets.UTF_8); val y = b.toByteArray(Charsets.UTF_8)
        for (i in 0 until minOf(x.size, y.size)) {
            val diff = (x[i].toInt() and 0xff) - (y[i].toInt() and 0xff)
            if (diff != 0) return diff
        }
        return x.size - y.size
    }

    class Fixture(
        val zip: File,
        val entry: CatalogueEntry,
        val bytes: ByteArray,
        val files: Map<String, ByteArray>,
    )

    fun defaultFiles(
        language: String = "pl",
        validWords: List<String> = listOf("ala", "żółw"),
        capitalsBytes: ByteArray? = capitals,
        modelBytes: ByteArray = model,
        layoutBytes: ByteArray = this.layoutBytes,
        licenses: String = "Test pack licences. CC BY 4.0 test fixture.\n",
        extra: Map<String, ByteArray> = emptyMap(),
    ): MutableMap<String, ByteArray> {
        val map = linkedMapOf(
            "layout.json" to layoutBytes,
            "LICENSES.txt" to licenses.toByteArray(Charsets.UTF_8),
            "$language.hextm" to modelBytes,
            "$language.valid" to validWords.sortedWith(::compareUtf8)
                .joinToString("") { "$it\n" }.toByteArray(Charsets.UTF_8),
        )
        if (capitalsBytes != null) map["$language.capitals"] = capitalsBytes
        map.putAll(extra)
        return map
    }

    fun manifest(
        files: Map<String, ByteArray>,
        version: Int = 1,
        minApp: Int = 8,
        caps: PackCapabilities = capabilities,
        id: String = "pl",
        language: String = "pl",
        name: String = "Polish",
        nativeName: String = "Polski",
    ): ByteArray {
        val entries = files.toSortedMap().entries.joinToString(",\n") { (name, bytes) ->
            "    \"$name\": {\"size\": ${bytes.size}, \"sha256\": \"${sha256(bytes)}\"}"
        }
        val total = files.values.sumOf { it.size.toLong() }
        val text = """
            {
              "schema": 1,
              "id": "$id",
              "languageTag": "$language",
              "name": "$name",
              "nativeName": "$nativeName",
              "version": $version,
              "minAppVersionCode": $minApp,
              "capabilities": {
                "layout": ${caps.layout}, "longPress": ${caps.longPress}, "suggestions": ${caps.suggestions},
                "correction": ${caps.correction}, "autocorrect": ${caps.autocorrect}, "capitals": ${caps.capitals}
              },
              "files": {
            $entries
              },
              "totalBytes": $total
            }
        """.trimIndent() + "\n"
        return text.toByteArray(Charsets.UTF_8)
    }

    fun zip(dir: File, entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.setLevel(1)
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    fun fixture(
        dir: File,
        version: Int = 1,
        minApp: Int = 8,
        caps: PackCapabilities = capabilities,
        manifestVersion: Int = version,
        manifestMinApp: Int = minApp,
        manifestCaps: PackCapabilities = caps,
        manifestId: String = "pl",
        manifestLanguage: String = "pl",
        manifestName: String = "Polish",
        manifestNativeName: String = "Polski",
        files: MutableMap<String, ByteArray> = defaultFiles(),
        extra: Map<String, ByteArray> = emptyMap(),
        archiveTransform: ((ByteArray) -> ByteArray)? = null,
    ): Fixture {
        dir.mkdirs()
        val manifest = manifest(files, manifestVersion, manifestMinApp, manifestCaps, manifestId,
            manifestLanguage, manifestName, manifestNativeName)
        val entries = linkedMapOf("manifest.json" to manifest)
        entries.putAll(files)
        entries.putAll(extra)
        var bytes = zip(dir, entries)
        if (archiveTransform != null) bytes = archiveTransform(bytes)
        val zipFile = File(dir, "pack-${System.nanoTime()}.zip")
        zipFile.writeBytes(bytes)
        val entry = CatalogueEntry(
            id = "pl", languageTag = "pl", name = "Polish", nativeName = "Polski", version = version,
            minAppVersionCode = minApp, sizeBytes = bytes.size.toLong(),
            unpackedBytes = files.values.sumOf { it.size.toLong() },
            sha256 = sha256(bytes), url = null, capabilities = caps,
        )
        return Fixture(zipFile, entry, bytes, entries)
    }

    fun binaryFixture(dir: File, bytes: ByteArray, version: Int = 1, minApp: Int = 8,
                      caps: PackCapabilities = capabilities): Fixture {
        dir.mkdirs()
        val file = File(dir, "pack-${System.nanoTime()}.zip")
        file.writeBytes(bytes)
        val entry = CatalogueEntry("pl", "pl", "Polish", "Polski", version, minApp, bytes.size.toLong(),
            bytes.size.toLong(), sha256(bytes), null, caps)
        return Fixture(file, entry, bytes, emptyMap())
    }
}
