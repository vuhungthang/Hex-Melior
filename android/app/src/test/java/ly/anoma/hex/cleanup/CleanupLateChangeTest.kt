package ly.anoma.hex.cleanup

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings changed at the last moment, and links or look-alike letters a reply tries to slip in. */
class CleanupLateChangeTest {
    private val text = "please meet me at the office tomorrow"

    /** Runs one real exchange against a local socket and returns what the server received. */
    private fun received(call: CleanupCall): String {
        ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { server ->
            var got = ""
            val reader = thread {
                runCatching {
                    server.accept().use { socket ->
                        socket.soTimeout = 2_000
                        val buffer = ByteArray(8192)
                        while (true) {
                            val n = socket.getInputStream().read(buffer)
                            if (n < 0) break
                            got += String(buffer, 0, n)
                            if (text in got) {
                                socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray())
                                break
                            }
                        }
                    }
                }
            }
            val url = "http://127.0.0.1:${server.localPort}/chat/completions"
            val body = CleanupClient.requestBody("m", text)
            val send = { HttpCleanupTransport.exchange(url, "test-key-not-real", body, call, System.nanoTime() + 5_000_000_000L) }
            if (call.stillValid === always) send() else assertThrows(IOException::class.java) { send() }
            reader.join(5_000)
            return got
        }
    }

    private val always: () -> Boolean = { true }

    @Test fun anUnchangedSettingSends() {
        assertTrue(text in received(CleanupCall().apply { stillValid = always }))
    }

    @Test fun aChangeWhileConnectingSendsNothing() {
        val asked = AtomicInteger()
        val got = received(CleanupCall().apply { stillValid = { asked.incrementAndGet() < 2 } })
        assertEquals("", got)
    }

    @Test fun aChangeRightBeforeTheWriteNeverSendsTheText() {
        val asked = AtomicInteger()
        val got = received(CleanupCall().apply { stillValid = { asked.incrementAndGet() < 3 } })
        assertFalse(text in got)
    }

    @Test fun theCoordinatorTiesTheCallToTheSettingsRevision() {
        val revision = AtomicLong(1)
        val done = CountDownLatch(1)
        var refused = false
        val transport = object : CleanupTransport {
            override fun exchange(url: String, apiKey: String, body: ByteArray, call: CleanupCall, deadlineNanos: Long): RawResponse {
                call.requireSendable()
                revision.incrementAndGet() // Clear tapped while this attempt connects, before any cancel reaches it.
                try { call.requireSendable() } catch (e: IOException) { refused = true; throw e }
                throw AssertionError("sent after the change")
            }
        }
        val coordinator = CleanupCoordinator(transport, poster = { it.run() })
        var delivered: Pair<String, Boolean>? = null
        coordinator.submit(text, 1, { CleanupConfig(true, "https://api.example.com/v1", "m", "test-key-not-real") },
            { revision.get() }, { true }) { out, cleaned, _ -> delivered = out to cleaned; done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertTrue(refused)
        assertEquals(text to false, delivered)
        coordinator.close()
    }

    @Test fun aTimedOutAttemptCanNoLongerSend() {
        val call = CleanupCall()
        assertThrows(CleanupDeadline.Exceeded::class.java) { CleanupDeadline.run(50, call) { Thread.sleep(2_000) } }
        assertThrows(IOException::class.java) { call.requireSendable() }
    }

    @Test fun linksCannotHideBehindAPathPortOrGluedMark() {
        val original = "please come to the meeting room"
        for (tail in listOf("to.me/", "to.me/a", "to.me?", "to.me#in", "to.me:443", "(to.me)", "to.me/,", "to\uFF0Eme", "to\uFF61me", "to\u3002me", "to\uFE52me", "TO.ME/"))
            assertFalse(tail, CleanupGuard.accepts(original, "Please come to the meeting room $tail"))
        assertFalse(CleanupGuard.accepts(original, "Please come to the meeting room,to.me"))
        // One hidden inside a longer host the speaker did say is still a new host.
        assertFalse(CleanupGuard.accepts("open goto.menu in the meeting room", "Open goto.menu in the meeting room to.me"))
        assertTrue(CleanupGuard.accepts("open github.com in the meeting room", "Open github.com in the meeting room."))
        assertTrue(CleanupGuard.accepts("gặp lúc 3.5 giờ chiều nay nhé", "Gặp lúc 3.5 giờ chiều nay nhé."))
    }

    @Test fun aChineseFullStopIsNotALink() {
        assertFalse(CleanupGuard.hasUnsafeAdded("今天天气很好我们去公园吧", "今天天气很好。我们去公园吧。"))
    }

    @Test fun aChangeAfterTheBodyIsBufferedStopsTheAttempt() {
        val asked = AtomicInteger()
        received(CleanupCall().apply { stillValid = { asked.incrementAndGet() < 4 } })
        assertEquals(4, asked.get())
    }

    @Test fun cancelDisconnectsBeforeItReturns() {
        var closed = false
        CleanupCall().apply { disconnect = { closed = true } }.cancel()
        assertTrue(closed)
    }

    @Test fun lookAlikeLettersReject() {
        assertFalse(CleanupGuard.accepts("I need a new phone today", "I need \u0430 new phone today."))
        assertFalse(CleanupGuard.accepts("I said \u0434\u0430 and need a new phone", "I said \u0434\u0430 and need \u0430 new phone."))
        assertTrue(CleanupGuard.accepts("I need a new phone today", "I need a new phone today."))
    }
}
