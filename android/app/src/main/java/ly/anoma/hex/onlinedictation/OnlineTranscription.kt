package ly.anoma.hex.onlinedictation

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale
import java.util.zip.GZIPInputStream
import ly.anoma.hex.cleanup.CleanupCall
import ly.anoma.hex.cleanup.CleanupDeadline
import ly.anoma.hex.cleanup.CleanupGuard
import ly.anoma.hex.cleanup.CleanupFailure
import ly.anoma.hex.cleanup.CleanupUrls
import ly.anoma.hex.cleanup.RawResponse
import ly.anoma.hex.cleanup.httpPostExchange
import ly.anoma.hex.words.Json
import ly.anoma.hex.words.StrictJson
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** Why an online attempt fell back to the local model, in the same plain terms AI clean-up uses.
 * Never carries the key, the URL, the audio or the server's body. */
internal sealed interface OnlineOutcome {
    /** The provider's text; empty means it heard no speech. */
    data class Success(val text: String) : OnlineOutcome
    data class Failure(val reason: CleanupFailure, val httpStatus: Int? = null) : OnlineOutcome
}

/** The network step, behind an interface so tests inject fakes (and a local server) instead of a real
 * provider. Implementations must not follow redirects. [contentType] is the multipart type built here. */
internal interface OnlineTransport {
    fun exchange(url: String, apiKey: String, body: ByteArray, contentType: String, call: CleanupCall,
                 deadlineNanos: Long): RawResponse
}

/** [OnlineTransport] over the same streaming POST AI clean-up uses (5 s to connect, no redirect ever
 * followed, read timeout re-tightened to the time left before every read), with this attempt's 20 s read cap. */
internal object HttpOnlineTransport : OnlineTransport {
    override fun exchange(url: String, apiKey: String, body: ByteArray, contentType: String, call: CleanupCall,
                          deadlineNanos: Long): RawResponse =
        httpPostExchange(url, apiKey, body, call, deadlineNanos, contentType,
            OnlineTranscriptionClient.TIMEOUT_MS)
}

/** 16 kHz mono PCM16 WAV bytes built in memory. The recording is never written to disk. */
internal object WavWriter {
    const val SAMPLE_RATE = 16_000

    fun wav(pcm: ShortArray, count: Int): ByteArray {
        val n = count.coerceIn(0, pcm.size)
        val dataBytes = n * 2
        val out = ByteArray(44 + dataBytes)
        fun ascii(at: Int, s: String) { for ((i, c) in s.withIndex()) out[at + i] = c.code.toByte() }
        fun le16(at: Int, v: Int) { out[at] = (v and 0xFF).toByte(); out[at + 1] = ((v shr 8) and 0xFF).toByte() }
        fun le32(at: Int, v: Int) {
            out[at] = (v and 0xFF).toByte(); out[at + 1] = ((v shr 8) and 0xFF).toByte()
            out[at + 2] = ((v shr 16) and 0xFF).toByte(); out[at + 3] = ((v shr 24) and 0xFF).toByte()
        }
        ascii(0, "RIFF"); le32(4, 36 + dataBytes); ascii(8, "WAVE"); ascii(12, "fmt ")
        le32(16, 16); le16(20, 1); le16(22, 1); le32(24, SAMPLE_RATE); le32(28, SAMPLE_RATE * 2)
        le16(32, 2); le16(34, 16); ascii(36, "data"); le32(40, dataBytes)
        for (i in 0 until n) {
            val v = pcm[i].toInt()
            out[44 + i * 2] = (v and 0xFF).toByte()
            out[44 + i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }

    /** The Test button's sample: a short generated tone, never the microphone and never a person's voice. */
    fun sampleTonePcm(seconds: Double = 0.6, frequencyHz: Double = 440.0): ShortArray {
        val n = (SAMPLE_RATE * seconds).roundToInt()
        return ShortArray(n) { i ->
            (sin(2.0 * PI * frequencyHz * i / SAMPLE_RATE) * 8_000).roundToInt().toShort()
        }
    }
}

/** The multipart body for `POST {base}/audio/transcriptions`: the WAV file, the model as set, response_format
 * json, and the language only when exactly one dictation language is possible. Field values are written as the
 * settings spell them; a value carrying a quote or a line break would break the framing, so it is refused by
 * the caller falling back to the local model (see [OnlineTranscriptionClient.transcribe]). */
internal object MultipartBody {
    const val BOUNDARY = "HexOnlineDictationBoundary7f3a"

    fun contentType(boundary: String = BOUNDARY): String = "multipart/form-data; boundary=$boundary"

    /** A boundary that does not occur in [data], nor in the [model] or [language] field bytes (the fixed
     * one, then suffixed, until it is absent everywhere it would be framed), so neither the audio nor a
     * field value spelled like the boundary can cut the framing short. */
    fun boundaryFor(data: ByteArray, model: String? = null, language: String? = null): String {
        val parts = listOfNotNull(
            data,
            model?.toByteArray(StandardCharsets.UTF_8),
            language?.toByteArray(StandardCharsets.UTF_8))
        var candidate = BOUNDARY
        var suffix = 0
        while (parts.any { contains(it, candidate.toByteArray(StandardCharsets.US_ASCII)) }) {
            suffix++
            candidate = "$BOUNDARY-$suffix"
        }
        return candidate
    }

    private fun contains(data: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > data.size) return false
        outer@ for (start in 0..data.size - needle.size) {
            for (i in needle.indices) if (data[start + i] != needle[i]) continue@outer
            return true
        }
        return false
    }

    fun build(wavBytes: ByteArray, model: String, language: String?,
              boundary: String = boundaryFor(wavBytes, model, language)): ByteArray {
        val out = ByteArrayOutputStream()
        fun text(s: String) { out.write(s.toByteArray(StandardCharsets.UTF_8)) }
        fun field(name: String, value: String) {
            text("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
        }
        text("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"dictation.wav\"\r\n" +
            "Content-Type: audio/wav\r\n\r\n")
        out.write(wavBytes)
        text("\r\n")
        field("model", model)
        field("response_format", "json")
        if (language != null) field("language", language)
        text("--$boundary--\r\n")
        return out.toByteArray()
    }

    /** Whether [value] can sit safely as a multipart field value (no quote, CR or LF to break the framing). */
    fun fieldSafe(value: String): Boolean = value.none { it == '"' || it == '\r' || it == '\n' }
}

/** Reading a transcriptions reply: `{"text": "..."}` parsed with [StrictJson] (org.json does not run in JVM
 * unit tests, as StrictJson's own note says). Unknown fields (usage and the like) are ignored; an error object,
 * a missing or non-string text, an overlong text, invalid JSON and an SSE body are all rejected. An empty text
 * is a successful reply meaning no speech. The result is NFC, trimmed. Pure, so every shape tests on the JVM. */
internal object OnlineReply {
    const val MAX_TEXT_CHARS = 16_384

    sealed interface Result {
        data class Text(val text: String) : Result
        data class Rejected(val reason: CleanupFailure = CleanupFailure.BadReply) : Result
    }

    fun parse(body: String): Result {
        val trimmedBody = body.trim()
        if (trimmedBody.isEmpty()) return Result.Rejected()
        if (trimmedBody.startsWith("data:") || "\ndata:" in trimmedBody) return Result.Rejected(CleanupFailure.Sse)
        val root = try { StrictJson.parse(trimmedBody, MAX_DEPTH) as? Json.Obj } catch (_: Exception) { null }
            ?: return Result.Rejected()
        val error = root.members["error"]
        if (error != null && error !is Json.Null) return Result.Rejected()
        val text = (root.members["text"] as? Json.Str)?.value ?: return Result.Rejected()
        // Ordinary line/tab breaks are folding, not danger: every whitespace run containing \r, \n or
        // \t becomes one space BEFORE the length and unsafe checks, so the result never holds a break
        // or tab, while every other control or invisible character is still refused below.
        val cleaned = foldBreaks(Normalizer.normalize(text.trim(), Normalizer.Form.NFC))
        if (cleaned.length > MAX_TEXT_CHARS) return Result.Rejected(CleanupFailure.TooLarge)
        if (hasUnsafeChars(cleaned)) return Result.Rejected()
        return Result.Text(cleaned)
    }

    /** Control, invisible-format, bidi-override/mark, line/paragraph-separator, variation-selector
     * and Hangul-filler characters, and unpaired surrogates, have no place in transcribed speech
     * (ordinary punctuation, numbers and spoken web addresses are fine; ordinary Vietnamese sent
     * decomposed composes under the parser's NFC and then passes). The counted-invisible set is
     * [CleanupGuard]'s own rule, shared rather than restated. A reply carrying any is refused: there
     * is no original to guard against here, unlike AI clean-up's word guard, which does not apply. */
    internal fun hasUnsafeChars(text: String): Boolean {
        if (CleanupGuard.hasCountedInvisible(text)) return true
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            // Private-use (BMP and supplementary planes), unassigned and noncharacters are refused
            // again here (the shared counted-invisible set never covered them); unpaired surrogates
            // with them. This is online replies only — AI clean-up's guard is unchanged.
            when (Character.getType(cp)) {
                Character.PRIVATE_USE.toInt(), Character.UNASSIGNED.toInt(),
                Character.SURROGATE.toInt() -> return true
            }
            if (cp in 0xFDD0..0xFDEF || (cp and 0xFFFE) == 0xFFFE) return true // noncharacters
        }
        return false
    }

    /** Every run of space/tab/CR/LF that contains a CR, LF or tab collapses to one space; runs of
     * spaces alone are untouched. Other whitespace-like controls (VT, FF, ...) are not folded and
     * are refused by [hasUnsafeChars] as before. */
    internal fun foldBreaks(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                var j = i
                var hasBreak = false
                while (j < text.length && (text[j] == ' ' || text[j] == '\t' || text[j] == '\r' || text[j] == '\n')) {
                    if (text[j] != ' ') hasBreak = true
                    j++
                }
                if (hasBreak) out.append(' ') else out.append(text, i, j)
                i = j
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private const val MAX_DEPTH = 16
}

/** The language sent with the audio: the one dictation language when exactly one is possible, else none
 * (the provider then detects it). [languages] are the codes the dictation listens for. */
internal fun onlineLanguageFor(languages: List<String>): String? = languages.singleOrNull()

/** The one online attempt: POST `{base}/audio/transcriptions` as multipart/form-data (file, model,
 * response_format=json, language only when exactly one language is possible) with the Bearer key, one attempt,
 * never a retry, never a redirect, a 20 s total deadline (5 s to connect) and a 256 KB body cap enforced while
 * reading, so a drip-fed reply times out with the rest. Strict UTF-8, gzip understood. The WAV lives only in
 * this request body in memory. Runs on the caller's background thread, under [CleanupDeadline] like clean-up. */
internal object OnlineTranscriptionClient {
    const val TIMEOUT_MS = 20_000L
    const val MAX_BODY_BYTES = 256 * 1024

    fun transcribe(config: OnlineConfig, pcm: ShortArray, count: Int, languages: List<String>,
                   transport: OnlineTransport, call: CleanupCall, timeoutMs: Long = TIMEOUT_MS,
                   nowNanos: () -> Long = System::nanoTime): OnlineOutcome {
        val endpoint = CleanupUrls.transcriptionEndpoint(config.baseUrl)
            ?: return OnlineOutcome.Failure(CleanupFailure.InvalidUrl)
        val apiKey = config.apiKey?.takeIf { it.isNotBlank() }
            ?: return OnlineOutcome.Failure(CleanupFailure.InvalidUrl)
        val language = onlineLanguageFor(languages)
        if (!MultipartBody.fieldSafe(config.model) || (language != null && !MultipartBody.fieldSafe(language))) {
            return OnlineOutcome.Failure(CleanupFailure.InvalidUrl)
        }
        val wavBytes = WavWriter.wav(pcm, count)
        val boundary = MultipartBody.boundaryFor(wavBytes, config.model, language)
        val body = MultipartBody.build(wavBytes, config.model, language, boundary)
        val started = nowNanos()
        val deadlineNanos = started + timeoutMs * 1_000_000L
        return try {
            CleanupDeadline.run(timeoutMs, call) {
                doTranscribe(endpoint, apiKey, body, MultipartBody.contentType(boundary),
                    transport, call, deadlineNanos, nowNanos, maxTextCharsFor(count))
            }
        } catch (_: CleanupDeadline.Exceeded) {
            OnlineOutcome.Failure(CleanupFailure.Timeout)
        } catch (_: IOException) {
            OnlineOutcome.Failure(
                if (call.cancelled) CleanupFailure.Cancelled
                else if (nowNanos() > deadlineNanos) CleanupFailure.Timeout else CleanupFailure.Network)
        } catch (_: Exception) {
            OnlineOutcome.Failure(if (call.cancelled) CleanupFailure.Cancelled else CleanupFailure.Network)
        }
    }

    /** One attempt's exchange and reply handling; IO failures propagate to [transcribe]'s mapping. */
    /** More text than the recording could hold is not a transcription of it: at most [CHARS_PER_SECOND]
     * characters per second of audio (generous for fast speech in any script), at least [MIN_TEXT_CHARS]
     * for the shortest padded dictation. */
    fun maxTextCharsFor(count: Int): Int = maxOf(MIN_TEXT_CHARS, count * CHARS_PER_SECOND / WavWriter.SAMPLE_RATE)

    private const val CHARS_PER_SECOND = 50
    private const val MIN_TEXT_CHARS = 64

    private fun doTranscribe(endpoint: String, apiKey: String, body: ByteArray, contentType: String,
                             transport: OnlineTransport, call: CleanupCall, deadlineNanos: Long,
                             nowNanos: () -> Long, maxTextChars: Int): OnlineOutcome {
        if (call.cancelled) return OnlineOutcome.Failure(CleanupFailure.Cancelled)
        val response = transport.exchange(endpoint, apiKey, body, contentType, call, deadlineNanos)
        call.disconnect = { runCatching { response.disconnect() } }
        if (call.cancelled) {
            runCatching { response.disconnect() }
            return OnlineOutcome.Failure(CleanupFailure.Cancelled)
        }
        try {
            if (response.status in 300..399) return OnlineOutcome.Failure(CleanupFailure.Redirect, response.status)
            if (response.status !in 200..299) return OnlineOutcome.Failure(CleanupFailure.HttpError, response.status)
            if (response.contentType?.lowercase(Locale.ROOT)?.contains("event-stream") == true) {
                return OnlineOutcome.Failure(CleanupFailure.Sse)
            }
            val source = if (response.contentEncoding?.lowercase(Locale.ROOT)?.contains("gzip") == true) {
                try { GZIPInputStream(response.stream) } catch (_: IOException) {
                    return OnlineOutcome.Failure(CleanupFailure.BadReply)
                }
            } else response.stream
            val bytes = try {
                readCapped(source, call, deadlineNanos, nowNanos)
            } catch (_: TooLarge) {
                return OnlineOutcome.Failure(CleanupFailure.TooLarge)
            } ?: return OnlineOutcome.Failure(
                if (call.cancelled) CleanupFailure.Cancelled
                else if (nowNanos() > deadlineNanos) CleanupFailure.Timeout else CleanupFailure.Network)
            val text = try {
                StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: Exception) {
                return OnlineOutcome.Failure(CleanupFailure.InvalidUtf8)
            }
            return when (val reply = OnlineReply.parse(text)) {
                is OnlineReply.Result.Text -> {
                    if (call.cancelled) OnlineOutcome.Failure(CleanupFailure.Cancelled)
                    else if (reply.text.length > maxTextChars) OnlineOutcome.Failure(CleanupFailure.TooLarge)
                    else OnlineOutcome.Success(reply.text)
                }
                is OnlineReply.Result.Rejected -> OnlineOutcome.Failure(reply.reason)
            }
        } finally {
            runCatching { response.disconnect() }
            runCatching { response.stream.close() }
        }
    }

    /** Reads to the end under the deadline and the cap; null on timeout, cancel, overflow or IO error
     * (the caller names it from [CleanupCall.cancelled] and the clock). */
    private fun readCapped(source: InputStream, call: CleanupCall, deadlineNanos: Long,
                           nowNanos: () -> Long): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            if (call.cancelled || nowNanos() > deadlineNanos) return null
            val n = try { source.read(buffer) } catch (_: IOException) { return null }
            if (n < 0) break
            if (call.cancelled || nowNanos() > deadlineNanos) return null
            if (out.size() + n > MAX_BODY_BYTES) throw TooLarge()
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private class TooLarge : Exception()
}
