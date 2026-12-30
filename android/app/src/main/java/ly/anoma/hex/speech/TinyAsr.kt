package ly.anoma.hex.speech

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.io.BufferedOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/** One pack's pinned download (revision, gzipped size and SHA-256), built at enum init. */
private fun tinyPack(packId: String, gzSize: Long, gzSha256: String) = ModelStore(
    "tinyasr-$packId", gzSize, gzSha256,
    "https://huggingface.co/TelegramMessenger/TinyASR/resolve/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models/$packId.tzf.gz",
    "tzf.gz", wifiFirst = true)

/** Telegram TinyASR (dkaraush/tinyasr, Apache-2.0): INT4 Zipformer packs on Hugging Face
 * (TelegramMessenger/TinyASR), one pack file per set of languages, plus the shared Silero VAD
 * and tinylid language detector. Every file is pinned by revision, gzipped size and SHA-256
 * here, downloaded only when the person asks (ModelStore), gunzipped and re-verified against the
 * unpacked SHA-256 below before use. Nothing is bundled in the APK and nothing is fetched by
 * dictation itself: until a pack is downloaded, dictation falls back to Whisper locally. */
internal enum class TinyAsrPack(val packId: String, val codes: Set<String>, val unpackedSize: Long,
                                val unpackedSha256: String, val store: ModelStore) {
    EnEsItPt("en-es-it-pt", setOf("en", "es", "it", "pt"), 36923569L,
        "93d31b5893148bc52012611ad0075fd84d1b51eee5b32bac8fca39fa1c8afdf3",
        tinyPack("en-es-it-pt", 32201841L, "7f2dcfcf16abd076769291aff538afa48ae08697c1ec69b90c7b9896f28b2e20")),
    Vi("vi", setOf("vi"), 41179177L,
        "6c4f2ad58ad6444bae8c636c98d0ed6ef8305f266bac5769d948dcb366ade31f",
        tinyPack("vi", 36794068L, "57435cb0ccc03aabd571b15fe550dcb5474f7abc75d4e7f541aaa7d5cf6d25fe")),
    FrDe("fr-de", setOf("fr", "de"), 37013290L,
        "18d414e8063fc51930fde88790432d1072043f8a23962c494371471d3cdbb4dc",
        tinyPack("fr-de", 32274593L, "bad824503ae2250abab9004e36e863746e540209e01200a2294314e185a6b226")),
    NlSvNoDaIsAf("nl-sv-no-da-is-af", setOf("nl", "sv", "no", "da", "is", "af"), 42774575L,
        "e1e95c3cee91f2c3f812ef772588260b91312858924b791976af831baa1604be",
        tinyPack("nl-sv-no-da-is-af", 38278216L, "f3953e13b986071c11fc333ae6d9ca973fc0a67e9364fb5203e4ac7082e8d234")),
    PlCsSk("pl-cs-sk", setOf("pl", "cs", "sk"), 39697123L,
        "85fe86f3c4dd21c290d8e564def1b3c0b45c92590a39f17baf3205d16189ca84",
        tinyPack("pl-cs-sk", 31813763L, "66ecf9a7b787e9dc77e8b1eb56357e38f309101ea8c531825b34961f8da891fd")),
    EnRuUk("en-ru-uk", setOf("en", "ru", "uk"), 38257705L,
        "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69",
        tinyPack("en-ru-uk", 33400935L, "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53")),
    HuFiEt("hu-fi-et", setOf("hu", "fi", "et"), 42240304L,
        "0195c174615b8ebf537631b4d7e701afccb4267fbca371d0db6b58ab89790566",
        tinyPack("hu-fi-et", 37774766L, "1a9748a89206e1dd0d34111d36e9c26e6ce81118da9258287601adcaaebca353")),
    TrAz("tr-az", setOf("tr", "az"), 37020527L,
        "7026d94521e77c9a85daa14a24a5b255cb27fce9455de2bb4d1c92a3ff2cd3e6",
        tinyPack("tr-az", 31313496L, "8c24de3262e4615cb0734a32be7ebf9e48eaddf60d9a9bfd4f95d16bb0691a78")),
    IdMs("id-ms", setOf("id", "ms"), 37020915L,
        "6cf71c6dff66da4e56b82cba4aa1b2042674cd3da3ba599e84e9fdf9b3533b3b",
        tinyPack("id-ms", 31307736L, "5f4dc3a9a59b4ffbac3dfcef3cbd487c1859cb3967f38c1400e7a85230ae7eac"));

    fun serves(language: DictationLanguage) = language.code in codes

    companion object {
        /** The first pack (catalogue order) that can write [language]: English prefers the
         * en-es-it-pt pack over en-ru-uk, so one download covers the common European set. */
        fun packFor(language: DictationLanguage): TinyAsrPack? = entries.firstOrNull { it.serves(language) }

        /** The distinct packs [languages] need — each language's preferred pack — in catalogue order. */
        fun packsFor(languages: List<DictationLanguage>): List<TinyAsrPack> =
            entries.filter { pack -> languages.any { packFor(it) == pack } }

        /** Whether one pack per language covers every one of [languages]. */
        fun coversAll(languages: List<DictationLanguage>) =
            languages.isNotEmpty() && languages.all { packFor(it) != null }

        /** The packs covering at least one dictation language Hex offers (the Models page list). */
        val offered get() = entries.filter { pack -> DictationLanguage.available.any(pack::serves) }
    }
}

/** The shared TinyASR files every pack needs beside it: Silero VAD (required) and tinylid
 * (the spoken-language detector; without it dictation uses the spoken language as-is). */
internal object TinyAsrComponents {
    const val UNPACKED_VAD_SIZE = 2204103L
    const val UNPACKED_VAD_SHA256 = "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31"
    const val UNPACKED_LID_SIZE = 4443098L
    const val UNPACKED_LID_SHA256 = "fd4535843d26625a3267b5ca269e145007c62188da718672930bb409653e64bc"
    val vad = ModelStore("tinyasr-vad", 1936861L, "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13",
        "https://huggingface.co/TelegramMessenger/TinyASR/resolve/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models/silero_vad.onnx.gz",
        "onnx.gz", wifiFirst = true)
    val lid = ModelStore("tinyasr-lid", 3877996L, "40237963d6012b31ac8a62a3efe887f0a1a1a07ed6dd99bf0b3e48b739029876",
        "https://huggingface.co/TelegramMessenger/TinyASR/resolve/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models/tinylid.bin.gz",
        "bin.gz", wifiFirst = true)
}

/** Gunzips verified downloads to the files tinyasr_load_file reads, checking each unpacked
 * file against its pinned size and SHA-256 (hashed once per process, as ModelStore does).
 * A mismatch deletes the unpacked file and reports unavailable, so dictation falls back to
 * Whisper rather than loading anything unverified. */
internal object TinyAsrModels {
    private val ticks = MutableStateFlow(0)
    val installTicks = ticks.asStateFlow()
    private fun bump() { synchronized(ticks) { ticks.value = ticks.value + 1 } }
    @Volatile private var vadChecked: Pair<File, Long>? = null
    @Volatile private var lidChecked: Pair<File, Long>? = null
    private val packChecked = mutableMapOf<TinyAsrPack, Pair<File, Long>>()

    fun packFile(context: Context, pack: TinyAsrPack): File =
        File(context.applicationContext.noBackupFilesDir, "tinyasr-${pack.packId}-${pack.unpackedSha256}.tzf")
    fun vadFile(context: Context): File =
        File(context.applicationContext.noBackupFilesDir, "tinyasr-vad-${TinyAsrComponents.UNPACKED_VAD_SHA256}.onnx")
    fun lidFile(context: Context): File =
        File(context.applicationContext.noBackupFilesDir, "tinyasr-lid-${TinyAsrComponents.UNPACKED_LID_SHA256}.bin")

    /** [pack]'s unpacked model file, gunzipped and verified now, or null when its download is
     * not (yet) verified. Call off the UI thread: the first call hashes tens of MB. */
    fun ensurePack(context: Context, pack: TinyAsrPack): File? {
        val app = context.applicationContext
        return ensureUnpacked(app, pack.store, packFile(app, pack), pack.unpackedSize, pack.unpackedSha256,
            checkedNow = { synchronized(packChecked) { packChecked[pack] } },
            markChecked = { stamp -> synchronized(packChecked) { packChecked[pack] = stamp } })
    }
    fun ensureVad(context: Context): File? {
        val app = context.applicationContext
        return ensureUnpacked(app, TinyAsrComponents.vad, vadFile(app),
            TinyAsrComponents.UNPACKED_VAD_SIZE, TinyAsrComponents.UNPACKED_VAD_SHA256,
            checkedNow = { vadChecked }, markChecked = { vadChecked = it })
    }
    fun ensureLid(context: Context): File? {
        val app = context.applicationContext
        return ensureUnpacked(app, TinyAsrComponents.lid, lidFile(app),
            TinyAsrComponents.UNPACKED_LID_SIZE, TinyAsrComponents.UNPACKED_LID_SHA256,
            checkedNow = { lidChecked }, markChecked = { lidChecked = it })
    }

    private fun ensureUnpacked(app: Context, store: ModelStore, target: File, unpackedSize: Long,
                               unpackedSha256: String, checkedNow: () -> Pair<File, Long>?,
                               markChecked: (Pair<File, Long>) -> Unit): File? {
        if (target.isFile && target.length() == unpackedSize) {
            val stamp = target to target.lastModified()
            if (checkedNow() == stamp) return target
            if (sha256Of(target) == unpackedSha256) { markChecked(stamp); return target }
            target.delete()
        }
        val gz = store.verified(app) ?: return null
        val part = File(target.parentFile, target.name + ".part")
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            GZIPInputStream(gz.inputStream().buffered()).use { input ->
                BufferedOutputStream(FileOutputStream(part)).use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        total += count
                    }
                    output.flush()
                }
            }
            if (total != unpackedSize || digest.digest().joinToString("") { "%02x".format(it) } != unpackedSha256) {
                part.delete()
                return null
            }
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            markChecked(target to target.lastModified())
            bump()
            target
        } catch (_: Exception) {
            part.delete()
            null
        }
    }

    private fun sha256Of(file: File): String? = try {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                digest.update(buffer, 0, count)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Exception) {
        null
    }

    /** Whether dictation in [languages] can run on TinyASR now: the VAD and a pack per
     * language, downloaded, gunzipped and hash-verified. tinylid is not required (its absence
     * only narrows detection to the spoken language). Purely a readiness probe for the UI. */
    fun readyFor(context: Context, languages: List<DictationLanguage>): Boolean {
        if (!TinyAsrPack.coversAll(languages)) return false
        val app = context.applicationContext
        if (ensureVad(app) == null) return false
        return TinyAsrPack.packsFor(languages).all { ensurePack(app, it) != null }
    }

    fun deletePack(context: Context, pack: TinyAsrPack) {
        val app = context.applicationContext
        pack.store.delete(app)
        packFile(app, pack).delete()
        synchronized(packChecked) { packChecked.remove(pack) }
        bump()
    }

    fun deleteComponents(context: Context) {
        val app = context.applicationContext
        TinyAsrComponents.vad.delete(app); TinyAsrComponents.lid.delete(app)
        vadFile(app).delete(); lidFile(app).delete()
        vadChecked = null; lidChecked = null
        bump()
    }

    fun refreshAll(context: Context) {
        val app = context.applicationContext
        TinyAsrPack.entries.forEach { it.store.refresh(app) }
        TinyAsrComponents.vad.refresh(app)
        TinyAsrComponents.lid.refresh(app)
    }
}

/** The decoded pieces libhextinyasr returns: one JSON array per line, each piece's "text" a
 * word (punctuation attached, as the model writes it). Joined with single spaces, as the
 * streaming API's words are ordered. Pure, for the tests. */
internal object TinyAsrText {
    fun textFromPieces(bytes: ByteArray): String {
        val json = bytes.decodeToString()
        val words = mutableListOf<String>()
        var i = 0
        while (true) {
            val at = json.indexOf("\"text\"", i)
            if (at < 0) break
            var p = at + 6
            while (p < json.length && (json[p] == ' ' || json[p] == '\t' || json[p] == ':')) p++
            if (p >= json.length || json[p] != '"') { i = at + 6; continue }
            val (word, next) = readJsonString(json, p)
            if (word.isNotBlank()) words += word
            i = next
        }
        return words.joinToString(" ").trim()
    }

    private fun readJsonString(text: String, start: Int): Pair<String, Int> {
        val out = StringBuilder()
        var i = start + 1
        while (i < text.length) {
            when (val c = text[i]) {
                '"' -> return out.toString() to i + 1
                '\\' -> {
                    if (i + 1 >= text.length) return out.toString() to text.length
                    when (val e = text[i + 1]) {
                        '"' -> out.append('"'); 'n' -> out.append('\n'); 't' -> out.append('\t')
                        'r' -> out.append('\r'); 'b' -> out.append('\b'); 'f' -> out.append('\u000C')
                        '/' -> out.append('/'); '\\' -> out.append('\\')
                        'u' -> {
                            // \uXXXX occupies i..i+5; a following \uXXXX (i+6..i+11) may be its pair.
                            val code = hex4(text, i + 2)
                            if (code != null) {
                                val low = if (code in 0xD800..0xDBFF && text.getOrNull(i + 6) == '\\' && text.getOrNull(i + 7) == 'u')
                                    hex4(text, i + 8)?.takeIf { it in 0xDC00..0xDFFF } else null
                                if (low != null) {
                                    out.appendCodePoint(0x10000 + ((code - 0xD800) shl 10) + (low - 0xDC00))
                                    i += 12
                                } else {
                                    out.appendCodePoint(if (code in 0xD800..0xDFFF) 0xFFFD else code)
                                    i += 6
                                }
                                continue
                            }
                        }
                        else -> out.append(e)
                    }
                    i += 2
                }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString() to text.length
    }

    private fun hex4(text: String, at: Int): Int? {
        if (at + 4 > text.length) return null
        var value = 0
        for (k in at until at + 4) {
            val digit = Character.digit(text[k], 16)
            if (digit < 0) return null
            value = value * 16 + digit
        }
        return value
    }
}

/** libhextinyasr.so: one loaded pack (a handle), tinylid beside it. [decode] returns the
 * pieces' JSON (one array per line, UTF-8) or null on failure or discard; [TinyAsrText]
 * reads the words. Loading any of it can throw LinkageError where the library cannot load,
 * which SpeechModel turns into the same fallback as a missing model file. */
internal object TinyAsr {
    init { System.loadLibrary("hextinyasr") }
    external fun load(asrPath: String, vadPath: String, threads: Int): Long
    external fun free(handle: Long)
    external fun loadLid(lidPath: String, vadPath: String, threads: Int): Long
    external fun freeLid(handle: Long)
    /** The language among [candidates] (comma-separated codes) [pcm] is spoken in, or null
     * when tinylid hears no speech or none of them. */
    external fun detect(handle: Long, pcm: ShortArray, count: Int, candidates: String): String?
    external fun decode(handle: Long, pcm: ShortArray, count: Int, lang: String, job: Long): ByteArray?
    external fun abort(job: Long)
}
