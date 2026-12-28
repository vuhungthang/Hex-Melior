package ly.anoma.hex.onlinedictation

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kotlin.concurrent.thread
import ly.anoma.hex.cleanup.CleanupCall
import ly.anoma.hex.cleanup.CleanupFailure
import ly.anoma.hex.cleanup.CleanupUrls
import ly.anoma.hex.cleanup.RawResponse
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineTranscriptionTest {
    private val config = OnlineConfig(true, "https://api.example.com/v1", "test-model", "test-key-not-real")
    private val pcm = shortArrayOf(0, 1, -1, 32767, -32768)

    /** A downstream double: serves [respond]s streams, records the last request. */
    private class FakeTransport(val respond: () -> RawResponse) : OnlineTransport {
        var calls = 0
        var lastUrl: String? = null
        var lastBody: ByteArray? = null
        var lastKey: String? = null
        var lastContentType: String? = null
        override fun exchange(url: String, apiKey: String, body: ByteArray, contentType: String, call: CleanupCall,
                              deadlineNanos: Long): RawResponse {
            calls++
            lastUrl = url
            lastBody = body
            lastKey = apiKey
            lastContentType = contentType
            return respond()
        }
    }

    private fun jsonResponse(body: String, status: Int = 200, encoding: String? = null,
                             contentType: String = "application/json"): RawResponse =
        RawResponse(status, contentType, encoding, ByteArrayInputStream(body.toByteArray(StandardCharsets.UTF_8))) {}

    private fun transcribeWith(transport: OnlineTransport, languages: List<String> = listOf("vi"),
                               cfg: OnlineConfig = config, timeoutMs: Long = OnlineTranscriptionClient.TIMEOUT_MS,
                               call: CleanupCall = CleanupCall()): OnlineOutcome =
        OnlineTranscriptionClient.transcribe(cfg, pcm, pcm.size, languages, transport, call, timeoutMs)

    // Requirement 9: exact multipart bytes and WAV header, language rule, reply parsing and limits, redirects/
    // HTTP/timeouts.

    @Test fun wavHeaderIs16kHzMonoPcm16() {
        val wav = WavWriter.wav(pcm, pcm.size)
        assertEquals(44 + pcm.size * 2, wav.size)
        fun text(at: Int, len: Int) = String(wav, at, len, StandardCharsets.US_ASCII)
        fun le32(at: Int) = (wav[at].toInt() and 0xFF) or ((wav[at + 1].toInt() and 0xFF) shl 8) or
            ((wav[at + 2].toInt() and 0xFF) shl 16) or ((wav[at + 3].toInt() and 0xFF) shl 24)
        fun le16(at: Int) = (wav[at].toInt() and 0xFF) or ((wav[at + 1].toInt() and 0xFF) shl 8)
        assertEquals("RIFF", text(0, 4))
        assertEquals(36 + pcm.size * 2, le32(4))
        assertEquals("WAVE", text(8, 4))
        assertEquals("fmt ", text(12, 4))
        assertEquals(16, le32(16))
        assertEquals(1, le16(20)) // PCM
        assertEquals(1, le16(22)) // mono
        assertEquals(16_000, le32(24))
        assertEquals(32_000, le32(28))
        assertEquals(2, le16(32))
        assertEquals(16, le16(34))
        assertEquals("data", text(36, 4))
        assertEquals(pcm.size * 2, le32(40))
        // Payload is little-endian PCM16, sample for sample.
        for ((i, sample) in pcm.withIndex()) {
            val v = sample.toInt()
            assertEquals(v and 0xFF, wav[44 + i * 2].toInt() and 0xFF)
            assertEquals((v shr 8) and 0xFF, wav[44 + i * 2 + 1].toInt() and 0xFF)
        }
        // Count bounds the payload: nothing past count is included.
        assertEquals(44 + 2 * 2, WavWriter.wav(pcm, 2).size)
    }

    @Test fun multipartBytesAreExact() {
        val fake = FakeTransport { jsonResponse("""{"text":"xin chào"}""") }
        assertEquals(OnlineOutcome.Success("xin chào"), transcribeWith(fake))
        assertEquals("https://api.example.com/v1/audio/transcriptions", fake.lastUrl)
        assertEquals("test-key-not-real", fake.lastKey)
        assertEquals("multipart/form-data; boundary=${MultipartBody.BOUNDARY}", fake.lastContentType)
        val wav = WavWriter.wav(pcm, pcm.size)
        val expected = ByteArrayOutputStream()
        fun text(s: String) { expected.write(s.toByteArray(StandardCharsets.UTF_8)) }
        val b = MultipartBody.BOUNDARY
        text("--$b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"dictation.wav\"\r\n" +
            "Content-Type: audio/wav\r\n\r\n")
        expected.write(wav)
        text("\r\n")
        text("--$b\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\ntest-model\r\n")
        text("--$b\r\nContent-Disposition: form-data; name=\"response_format\"\r\n\r\njson\r\n")
        text("--$b\r\nContent-Disposition: form-data; name=\"language\"\r\n\r\nvi\r\n")
        text("--$b--\r\n")
        assertArrayEquals(expected.toByteArray(), fake.lastBody)
    }

    @Test fun boundaryNeverOccursInTheAudio() {
        // Exam item 8: the chosen boundary is absent from the WAV bytes, whatever they hold. Here the
        // payload IS the fixed boundary string twice over, so the fixed one must be passed over.
        val bytes = (MultipartBody.BOUNDARY + MultipartBody.BOUNDARY).toByteArray(StandardCharsets.US_ASCII)
        val samples = ShortArray(bytes.size / 2) { i ->
            ((bytes[i * 2].toInt() and 0xFF) or ((bytes[i * 2 + 1].toInt() and 0xFF) shl 8)).toShort()
        }
        val wav = WavWriter.wav(samples, samples.size)
        val boundary = MultipartBody.boundaryFor(wav)
        assertEquals("${MultipartBody.BOUNDARY}-1", boundary)
        assertTrue(MultipartBody.contentType(boundary).endsWith(boundary))
        val body = MultipartBody.build(wav, "m", null, boundary)
        val head = String(body, 0, 60, StandardCharsets.ISO_8859_1)
        assertTrue(head.startsWith("--$boundary\r\n"))
        // Ordinary audio keeps the fixed boundary.
        assertEquals(MultipartBody.BOUNDARY, MultipartBody.boundaryFor(WavWriter.wav(pcm, pcm.size)))
    }

    @Test fun languageSentOnlyWhenExactlyOneIsPossible() {
        assertEquals("vi", onlineLanguageFor(listOf("vi")))
        assertEquals(null, onlineLanguageFor(listOf("vi", "en")))
        assertEquals(null, onlineLanguageFor(emptyList()))
        // Through the client: two candidates leave the field out entirely.
        val fake = FakeTransport { jsonResponse("""{"text":"hello"}""") }
        transcribeWith(fake, languages = listOf("vi", "en"))
        val sent = String(fake.lastBody!!, StandardCharsets.UTF_8)
        assertFalse(sent.contains("name=\"language\""))
        assertTrue(sent.contains("name=\"response_format\""))
        // And zero candidates (the Test button's sample) likewise.
        val fake2 = FakeTransport { jsonResponse("""{"text":"hello"}""") }
        transcribeWith(fake2, languages = emptyList())
        assertFalse(String(fake2.lastBody!!, StandardCharsets.UTF_8).contains("name=\"language\""))
    }

    @Test fun endpointRules() {
        assertEquals("https://api.example.com/v1/audio/transcriptions",
            CleanupUrls.transcriptionEndpoint("https://api.example.com/v1"))
        assertEquals("https://api.example.com/v1/audio/transcriptions",
            CleanupUrls.transcriptionEndpoint("https://api.example.com/v1/audio/transcriptions"))
        assertEquals("https://inference.tinfoil.sh/v1/audio/transcriptions",
            CleanupUrls.transcriptionEndpoint("https://inference.tinfoil.sh/v1/"))
        assertEquals(null, CleanupUrls.transcriptionEndpoint("http://api.example.com/v1"))
        assertEquals(null, CleanupUrls.transcriptionEndpoint(""))
    }

    @Test fun replyParsingIgnoresUnknownFieldsAndRejectsBadShapes() {
        assertEquals(OnlineReply.Result.Text("xin chào"),
            OnlineReply.parse("""{"text":"xin chào","usage":{"seconds":2},"duration":1.5}"""))
        assertEquals(OnlineReply.Result.Text(""),
            OnlineReply.parse("""{"text":""}""")) // empty means no speech, still a reply
        assertEquals(OnlineReply.Result.Text("hello world"),
            OnlineReply.parse("""{"text":"  hello world  "}"""))
        assertTrue(OnlineReply.parse("""{"error":{"message":"nope"},"text":"x"}""") is OnlineReply.Result.Rejected)
        assertTrue(OnlineReply.parse("""{"choices":[]}""") is OnlineReply.Result.Rejected)
        assertTrue(OnlineReply.parse("""{"text":3}""") is OnlineReply.Result.Rejected)
        assertTrue(OnlineReply.parse("""{"text":null}""") is OnlineReply.Result.Rejected)
        assertTrue(OnlineReply.parse("not json") is OnlineReply.Result.Rejected)
        assertTrue(OnlineReply.parse("") is OnlineReply.Result.Rejected)
        assertTrue(OnlineReply.parse("data: {\"text\":\"x\"}\n") is OnlineReply.Result.Rejected)
        val tooLong = "a".repeat(OnlineReply.MAX_TEXT_CHARS + 1)
        assertEquals(CleanupFailure.TooLarge,
            (OnlineReply.parse("""{"text":"$tooLong"}""") as OnlineReply.Result.Rejected).reason)
    }

    @Test fun replyTextWithControlOrBidiCharactersRejectsButOrdinaryTextPasses() {
        // Exam item 23: no control/invisible/bidi characters; ordinary punctuation, numbers and spoken
        // web addresses are fine. (The clean-up word guard does not apply — there is no original.)
        assertTrue(OnlineReply.parse("""{"text":"hello\u0001world"}""") is OnlineReply.Result.Rejected)
        assertTrue(OnlineReply.parse("""{"text":"hello\u202Eworld"}""") is OnlineReply.Result.Rejected)
        assertTrue(OnlineReply.parse("""{"text":"hello\u200Bworld"}""") is OnlineReply.Result.Rejected)
        assertTrue(OnlineReply.parse("""{"text":"hello\uFEFFworld"}""") is OnlineReply.Result.Rejected)
        // Variation selectors and Hangul fillers are invisible additions too (CleanupGuard's counted set).
        assertTrue(OnlineReply.parse("""{"text":"hello\uFE0Fworld"}""") is OnlineReply.Result.Rejected)
        assertTrue(OnlineReply.parse("""{"text":"hello\uDB40\uDD00world"}""") is OnlineReply.Result.Rejected)
        assertTrue(OnlineReply.parse("""{"text":"hello\u3164world"}""") is OnlineReply.Result.Rejected)
        assertTrue(OnlineReply.parse("""{"text":"hello\uFFA0world"}""") is OnlineReply.Result.Rejected)
        assertTrue(OnlineReply.parse("""{"text":"hello\u115Fworld"}""") is OnlineReply.Result.Rejected)
        // Ordinary Vietnamese sent decomposed (NFD) composes under NFC and is accepted.
        assertEquals(OnlineReply.Result.Text("ti\u1EBFng vi\u1EC7t"),
            OnlineReply.parse("{\"text\":\"tie\\u0302\\u0301ng vie\\u0323\\u0302t\"}"))
        assertEquals(OnlineReply.Result.Text("Visit example.com at 9:30, or write Ana — it’s fine!"),
            OnlineReply.parse("""{"text":"Visit example.com at 9:30, or write Ana — it’s fine!"}"""))
        // More text than a 5-sample recording could hold refuses at the client (fallback, upstream).
        val long = "word ".repeat(40).trim()
        assertEquals(CleanupFailure.TooLarge,
            (transcribeWith(FakeTransport { jsonResponse("""{"text":"$long"}""") }) as OnlineOutcome.Failure).reason)
    }

    @Test fun lineBreaksFoldToOneSpaceButOtherControlsStillRefuse() {
        // Round 2 item 1: ordinary multi-line replies are accepted, folded to single spaces, while
        // every other control or invisible character is still refused.
        assertEquals(OnlineReply.Result.Text("xin chào bạn"),
            OnlineReply.parse("""{"text":"xin chào\nbạn"}"""))
        assertEquals(OnlineReply.Result.Text("xin chào bạn"),
            OnlineReply.parse("""{"text":"xin chào\r\nbạn"}"""))
        assertEquals(OnlineReply.Result.Text("xin chào bạn"),
            OnlineReply.parse("""{"text":"xin chào\tbạn"}"""))
        assertEquals(OnlineReply.Result.Text("hello world"),
            OnlineReply.parse("""{"text":"\nhello \n\n world\n"}"""))
        val folded = (OnlineReply.parse("""{"text":"a\r\n\tb"}""") as OnlineReply.Result.Text).text
        assertEquals("a b", folded)
        assertFalse(folded.contains('\n') || folded.contains('\r') || folded.contains('\t'))
        for (bad in listOf("\\u0000", "\\u0001", "\\u0085", "\\u2028", "\\u200B")) {
            assertTrue("expected refusal for $bad",
                OnlineReply.parse("{\"text\":\"hello${bad}world\"}") is OnlineReply.Result.Rejected)
        }
    }

    @Test fun boundaryAvoidsModelAndLanguageBytesToo() {
        // Round 2 item 2: a model (or language) spelled exactly like the boundary must not put the
        // delimiter inside the body.
        val wav = WavWriter.wav(pcm, pcm.size)
        assertEquals("${MultipartBody.BOUNDARY}-1",
            MultipartBody.boundaryFor(wav, MultipartBody.BOUNDARY))
        assertEquals("${MultipartBody.BOUNDARY}-1",
            MultipartBody.boundaryFor(wav, "plain-model", MultipartBody.BOUNDARY))
        // Through the client: the suffixed boundary frames the body and is the declared content type.
        val fake = FakeTransport { jsonResponse("""{"text":"xin chào"}""") }
        val named = config.copy(model = MultipartBody.BOUNDARY)
        assertEquals(OnlineOutcome.Success("xin chào"), transcribeWith(fake, cfg = named))
        assertEquals("multipart/form-data; boundary=${MultipartBody.BOUNDARY}-1", fake.lastContentType)
        val sentText = String(fake.lastBody!!, StandardCharsets.ISO_8859_1)
        assertTrue(sentText.startsWith("--${MultipartBody.BOUNDARY}-1\r\n"))
    }

    @Test fun privateUseUnassignedAndNoncharactersRefuse() {
        // Final integration step 2: private-use (BMP and supplementary), unassigned and
        // noncharacter code points in an online reply are refused again (they were before
        // round 1); AI clean-up's guard is untouched by this.
        assertTrue(OnlineReply.parse("""{"text":"pay\uE000pal now"}""") is OnlineReply.Result.Rejected)
        assertTrue(OnlineReply.parse("""{"text":"pay\uDB80\uDC00pal now"}""") is OnlineReply.Result.Rejected) // U+F0000
        assertTrue(OnlineReply.parse("""{"text":"pay\u0378pal now"}""") is OnlineReply.Result.Rejected) // unassigned
        assertTrue(OnlineReply.parse("""{"text":"pay\uFFFEpal now"}""") is OnlineReply.Result.Rejected) // noncharacter
        assertTrue(OnlineReply.parse("""{"text":"pay\uFDD0pal now"}""") is OnlineReply.Result.Rejected) // noncharacter
        assertEquals(OnlineReply.Result.Text("pay pal now 123"),
            OnlineReply.parse("""{"text":"pay pal now 123"}"""))
    }

    @Test fun failuresMapToPlainReasonsAndNothingIsSentBeforeChecks() {
        assertEquals(CleanupFailure.HttpError,
            (transcribeWith(FakeTransport { jsonResponse("{}", status = 401) }) as OnlineOutcome.Failure).reason)
        assertEquals(CleanupFailure.Redirect,
            (transcribeWith(FakeTransport { jsonResponse("{}", status = 302) }) as OnlineOutcome.Failure).reason)
        val sse = RawResponse(200, "text/event-stream", null,
            ByteArrayInputStream("data: {}\n".toByteArray(StandardCharsets.UTF_8))) {}
        assertEquals(CleanupFailure.Sse,
            (transcribeWith(FakeTransport { sse }) as OnlineOutcome.Failure).reason)
        assertEquals(CleanupFailure.BadReply,
            (transcribeWith(FakeTransport { jsonResponse("oops") }) as OnlineOutcome.Failure).reason)
        val big = ByteArray(OnlineTranscriptionClient.MAX_BODY_BYTES + 1) { 'a'.code.toByte() }
        val bigResponse = RawResponse(200, "application/json", null, ByteArrayInputStream(big)) {}
        assertEquals(CleanupFailure.TooLarge,
            (transcribeWith(FakeTransport { bigResponse }) as OnlineOutcome.Failure).reason)
        // Invalid UTF-8 rejects; gzip is understood.
        val badUtf8 = RawResponse(200, "application/json", null,
            ByteArrayInputStream(byteArrayOf(0xFF.toByte(), 0xFE.toByte()))) {}
        assertEquals(CleanupFailure.InvalidUtf8,
            (transcribeWith(FakeTransport { badUtf8 }) as OnlineOutcome.Failure).reason)
        val gzipped = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write("""{"text":"xin chào"}""".toByteArray(StandardCharsets.UTF_8)) }
        }.toByteArray()
        val gzip = RawResponse(200, "application/json", "gzip", ByteArrayInputStream(gzipped)) {}
        assertEquals(OnlineOutcome.Success("xin chào"), transcribeWith(FakeTransport { gzip }))
        // URL/key/model checks happen before any request.
        var reached = false
        val guard = FakeTransport { reached = true; jsonResponse("""{"text":"x"}""") }
        assertEquals(CleanupFailure.InvalidUrl,
            (transcribeWith(guard, cfg = config.copy(baseUrl = "http://api.example.com")) as OnlineOutcome.Failure).reason)
        assertEquals(CleanupFailure.InvalidUrl,
            (transcribeWith(guard, cfg = config.copy(apiKey = null)) as OnlineOutcome.Failure).reason)
        assertEquals(CleanupFailure.InvalidUrl,
            (transcribeWith(guard, cfg = config.copy(model = "bad\"model")) as OnlineOutcome.Failure).reason)
        assertFalse(reached)
    }

    /** One byte every [perByteMs]: a drip-feed the total deadline must cut. */
    private class DripStream(private val bytes: ByteArray, private val perByteMs: Long) : InputStream() {
        private var index = 0
        override fun read(): Int {
            if (index >= bytes.size) return -1
            Thread.sleep(perByteMs)
            return bytes[index++].toInt() and 0xFF
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (index >= bytes.size) return -1
            Thread.sleep(perByteMs)
            val value = bytes[index++].toInt() and 0xFF
            b[off] = value.toByte()
            return 1
        }
    }

    @Test fun dripFedBodyTimesOutAtTheDeadline() {
        val drip = DripStream("""{"text":"xin chào, đây là một câu dài để đọc chậm"}""".toByteArray(StandardCharsets.UTF_8), 30)
        var disconnects = 0
        val response = RawResponse(200, "application/json", null, drip) { disconnects++ }
        val started = System.nanoTime()
        val outcome = transcribeWith(FakeTransport { response }, timeoutMs = 150)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(CleanupFailure.Timeout, (outcome as OnlineOutcome.Failure).reason)
        assertTrue("took ${elapsedMs}ms", elapsedMs < 5_000)
        assertTrue(disconnects > 0)
    }

    @Test fun cancellationDisconnectsAndDiscards() {
        // Deterministic: cancel lands while the transport is still in flight (latched), so the
        // response arrives for an already-cancelled call and must be disconnected, not read.
        val call = CleanupCall()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val disconnects = AtomicInteger(0)
        val response = RawResponse(200, "application/json", null,
            ByteArrayInputStream("{}".toByteArray(StandardCharsets.UTF_8))) { disconnects.incrementAndGet() }
        val transport = object : OnlineTransport {
            override fun exchange(url: String, apiKey: String, body: ByteArray, contentType: String,
                                  call: CleanupCall, deadlineNanos: Long): RawResponse {
                entered.countDown()
                release.await(10, java.util.concurrent.TimeUnit.SECONDS)
                return response
            }
        }
        val outcome = java.util.concurrent.atomic.AtomicReference<OnlineOutcome?>(null)
        val thread = Thread {
            outcome.set(OnlineTranscriptionClient.transcribe(config, pcm, pcm.size, listOf("vi"),
                transport, call, 30_000))
        }
        thread.start()
        assertTrue("exchange entered", entered.await(10, java.util.concurrent.TimeUnit.SECONDS))
        call.cancel()
        release.countDown()
        thread.join(10_000)
        assertFalse(thread.isAlive)
        assertEquals(CleanupFailure.Cancelled, (outcome.get() as OnlineOutcome.Failure).reason)
        assertTrue("response disconnected after cancel", disconnects.get() > 0)
    }

    @Test fun settingsChangedMidRequestStopsBeforeAnyWrite() {
        // stillValid goes false (revision moved) while the transport "connects": requireSendable semantics are
        // the shared transport's; here the fake honours the call the way HttpOnlineTransport does.
        val call = CleanupCall()
        call.stillValid = { false }
        var reached = false
        val transport = object : OnlineTransport {
            override fun exchange(url: String, apiKey: String, body: ByteArray, contentType: String,
                                  c: CleanupCall, deadlineNanos: Long): RawResponse {
                c.requireSendable() // throws before anything is written, exactly as the real transport does
                reached = true
                return jsonResponse("""{"text":"x"}""")
            }
        }
        val outcome = OnlineTranscriptionClient.transcribe(config, pcm, pcm.size, listOf("vi"),
            transport, call, 5_000)
        assertEquals(CleanupFailure.Cancelled, (outcome as OnlineOutcome.Failure).reason)
        assertFalse(reached)
    }

    @Test fun realHttpTransportPostsMultipartOnceAndNeverFollowsARedirect() {
        // Same one-connection-at-a-time raw-socket double as the clean-up transport test (no HttpServer here):
        // answers 200 JSON with usage, or 302; records what arrived. Local mock only — no real provider.
        val hits = AtomicInteger()
        val elsewhere = AtomicInteger()
        val bodies = ArrayList<ByteArray>()
        val contentTypes = ArrayList<String?>()
        val keys = ArrayList<String?>()
        val auths = ArrayList<String?>()
        val server = ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val serving = thread(isDaemon = true) {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    socket.soTimeout = 10_000
                    val input = socket.getInputStream()
                    fun readLine(): String? {
                        val line = StringBuilder()
                        while (true) {
                            val b = input.read()
                            if (b < 0) return if (line.isEmpty()) null else line.toString()
                            if (b == '\n'.code) break
                            if (b != '\r'.code) line.append(b.toChar())
                        }
                        return line.toString()
                    }
                    val requestLine = readLine() ?: continue
                    val path = requestLine.split(' ').getOrNull(1).orEmpty()
                    var contentLength = 0
                    var auth: String? = null
                    var ctype: String? = null
                    while (true) {
                        val line = readLine() ?: break
                        if (line.isEmpty()) break
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            val name = line.substring(0, colon).trim().lowercase()
                            val value = line.substring(colon + 1).trim()
                            when (name) {
                                "content-length" -> contentLength = value.toIntOrNull() ?: 0
                                "authorization" -> auth = value
                                "content-type" -> ctype = value
                            }
                        }
                    }
                    val body = ByteArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = input.read(body, read, contentLength - read)
                        if (n < 0) break
                        read += n
                    }
                    synchronized(bodies) { bodies += body; keys += auth; contentTypes += ctype; auths += path }
                    hits.incrementAndGet()
                    val out = socket.getOutputStream()
                    when {
                        path.startsWith("/elsewhere") -> {
                            elsewhere.incrementAndGet()
                            out.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
                        }
                        path.startsWith("/redirect-audio") -> {
                            out.write("HTTP/1.1 302 Found\r\nLocation: /elsewhere\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
                        }
                        else -> {
                            val reply = """{"text":"xin chào","usage":{"seconds":1}}""".toByteArray(StandardCharsets.UTF_8)
                            out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${reply.size}\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
                            out.write(reply)
                        }
                    }
                    out.flush()
                    socket.close()
                }
            } catch (_: Exception) { /* closed at test end */ }
        }
        try {
            val base = "http://127.0.0.1:$port"
            val call = CleanupCall()
            val body = MultipartBody.build(WavWriter.wav(pcm, pcm.size), "test-model", "vi")
            val response = HttpOnlineTransport.exchange("$base/v1/audio/transcriptions", "k", body,
                MultipartBody.contentType(), call, System.nanoTime() + 10_000_000_000L)
            assertEquals(200, response.status)
            val read = response.stream.readBytes()
            response.disconnect()
            assertTrue(String(read, StandardCharsets.UTF_8).contains("xin chào"))
            assertEquals(1, hits.get())
            assertEquals(listOf("/v1/audio/transcriptions"), auths)
            assertEquals("Bearer k", keys.single())
            assertEquals("multipart/form-data; boundary=${MultipartBody.BOUNDARY}", contentTypes.single())
            val sent = bodies.single()
            // The WAV bytes ride inside the multipart body, with model and format fields around them.
            val wav = WavWriter.wav(pcm, pcm.size)
            assertTrue(sent.indices.any { start -> wav.indices.all { sent[start + it] == wav[it] } })
            val sentText = String(sent, StandardCharsets.ISO_8859_1)
            assertTrue(sentText.contains("name=\"model\""))
            assertTrue(sentText.contains("test-model"))
            assertTrue(sentText.contains("name=\"language\""))
            val redirect = HttpOnlineTransport.exchange("$base/redirect-audio", "k", ByteArray(0),
                MultipartBody.contentType(), CleanupCall(), System.nanoTime() + 10_000_000_000L)
            assertEquals(302, redirect.status)
            redirect.disconnect()
            assertEquals(0, elsewhere.get())
        } finally {
            runCatching { server.close() }
            serving.join(2_000)
        }
    }
}
