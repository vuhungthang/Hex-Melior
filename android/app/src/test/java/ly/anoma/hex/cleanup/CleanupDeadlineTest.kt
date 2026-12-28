package ly.anoma.hex.cleanup

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Repair round 1, item 4: the deadline is a watchdog, not a read timeout. A local socket server
 * hangs each phase in real time (connect/write/headers/body); every attempt must end near the
 * deadline with the socket disconnected, never at the server's pleasure. */
class CleanupDeadlineTest {
    private val config = CleanupConfig(true, "https://api.example.com/v1", "test-model", "test-key")

    private fun elapsedMs(start: Long) = (System.nanoTime() - start) / 1_000_000

    /** Runs [block] under a short deadline; returns "exceeded", "io" or "ok". */
    private fun runBounded(timeoutMs: Long = 900, block: (CleanupCall) -> Unit): Pair<String, Long> {
        val call = CleanupCall()
        val started = System.nanoTime()
        val outcome = try {
            CleanupDeadline.run(timeoutMs, call) { block(call) }
            "ok"
        } catch (_: CleanupDeadline.Exceeded) {
            "exceeded"
        } catch (_: IOException) {
            "io"
        }
        return outcome to elapsedMs(started)
    }

    private fun serveOnce(handler: (Socket) -> Unit): Pair<Int, Thread> {
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val thread = thread(isDaemon = true) {
            try {
                val socket = server.accept()
                socket.soTimeout = 15_000
                handler(socket)
                runCatching { socket.close() }
            } catch (_: Exception) { /* test over */ }
            runCatching { server.close() }
        }
        return server.localPort to thread
    }

    private fun readRequestHead(input: InputStream): String {
        val head = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) break
            head.append(b.toChar())
            if (head.endsWith("\r\n\r\n")) break
        }
        return head.toString()
    }

    private fun readBody(input: InputStream, head: String) {
        val length = Regex("(?i)content-length:\\s*(\\d+)").find(head)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        var left = length
        val buffer = ByteArray(8192)
        while (left > 0) {
            val n = input.read(buffer, 0, minOf(buffer.size, left))
            if (n < 0) break
            left -= n
        }
    }

    @Test fun headersThatNeverArriveEndAtTheDeadline() {
        val (port, serverThread) = serveOnce { socket ->
            val input = socket.getInputStream()
            val head = readRequestHead(input)
            readBody(input, head)
            Thread.sleep(10_000)
        }
        val (outcome, ms) = runBounded { call ->
            val response = HttpCleanupTransport.exchange("http://127.0.0.1:$port/v1/chat/completions", "k",
                CleanupClient.requestBody("m", "đi chợ mua thịt cá rau"), call, System.nanoTime() + 900_000_000L)
            response.stream.readBytes()
        }
        serverThread.join(2_000)
        assertTrue("outcome=$outcome ms=$ms", outcome == "exceeded" && ms < 3_500)
    }

    @Test fun bodyThatStallsMidwayEndsAtTheDeadline() {
        val (port, serverThread) = serveOnce { socket ->
            val input = socket.getInputStream()
            val head = readRequestHead(input)
            readBody(input, head)
            val out = socket.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 1000\r\nConnection: close\r\n\r\nabc"
                .toByteArray(StandardCharsets.ISO_8859_1))
            out.flush()
            Thread.sleep(10_000)
        }
        val (outcome, ms) = runBounded { call ->
            val response = HttpCleanupTransport.exchange("http://127.0.0.1:$port/v1/chat/completions", "k",
                CleanupClient.requestBody("m", "đi chợ mua thịt cá rau"), call, System.nanoTime() + 900_000_000L)
            response.stream.readBytes()
        }
        serverThread.join(2_000)
        assertTrue("outcome=$outcome ms=$ms", outcome == "exceeded" && ms < 3_500)
    }

    @Test fun bodyNeverDrainedWriteEndsAtTheDeadline() {
        val (port, serverThread) = serveOnce { socket ->
            // Accept and never read: the client's large POST blocks in write.
            Thread.sleep(10_000)
            runCatching { socket.close() }
        }
        val bigBody = ByteArray(8 * 1024 * 1024) { 'a'.code.toByte() }
        val (outcome, ms) = runBounded { call ->
            HttpCleanupTransport.exchange("http://127.0.0.1:$port/v1/chat/completions", "k", bigBody, call,
                System.nanoTime() + 900_000_000L)
        }
        serverThread.join(2_000)
        assertTrue("outcome=$outcome ms=$ms", outcome == "exceeded" && ms < 3_500)
    }

    @Test fun connectThatNeverCompletesEndsAtTheDeadline() {
        // 192.0.2.0/24 (TEST-NET-1) is unroutable by specification: SYNs go unanswered.
        val (outcome, ms) = runBounded { call ->
            HttpCleanupTransport.exchange("http://192.0.2.1:65000/v1/chat/completions", "k", ByteArray(0), call,
                System.nanoTime() + 900_000_000L)
        }
        // The future-based watchdog decides at the deadline even if the connect itself is
        // still blocked in the kernel; some sandboxes refuse instantly instead of dropping.
        assertTrue("outcome=$outcome ms=$ms", ms < 3_500 && outcome != "ok")
    }

    @Test fun cleanTimesOutWhenATransportBlocksInExchangeUntilDisconnected() {
        val released = AtomicBoolean(false)
        val transport = object : CleanupTransport {
            override fun exchange(url: String, apiKey: String, body: ByteArray, call: CleanupCall,
                                  deadlineNanos: Long): RawResponse {
                call.disconnect = { released.set(true) }
                val deadline = System.nanoTime() + 30_000_000_000L
                while (!released.get() && System.nanoTime() < deadline) Thread.sleep(10)
                throw IOException("interrupted by disconnect")
            }
        }
        val started = System.nanoTime()
        val outcome = CleanupClient.clean(config, "đi chợ mua thịt cá rau", transport, CleanupCall(), timeoutMs = 600)
        val ms = elapsedMs(started)
        assertTrue("outcome=$outcome ms=$ms", outcome is CleanupOutcome.Failure &&
            (outcome as CleanupOutcome.Failure).reason == CleanupFailure.Timeout && ms < 3_500 && released.get())
    }

    // Repair round 2, item 1: a call cancelled before disconnect was ever registered must
    // never reach the transport.
    @Test fun preCancelledCallNeverReachesTheTransport() {
        val calls = AtomicInteger()
        val transport = object : CleanupTransport {
            override fun exchange(url: String, apiKey: String, body: ByteArray, call: CleanupCall,
                                  deadlineNanos: Long): RawResponse {
                calls.incrementAndGet()
                return RawResponse(200, "application/json", null,
                    java.io.ByteArrayInputStream(ByteArray(0))) {}
            }
        }
        val call = CleanupCall()
        call.cancel()
        val outcome = CleanupClient.clean(config, "đi chợ mua thịt cá rau", transport, call, timeoutMs = 2_000)
        assertTrue(outcome is CleanupOutcome.Failure &&
            (outcome as CleanupOutcome.Failure).reason == CleanupFailure.Cancelled)
        org.junit.Assert.assertEquals(0, calls.get())
    }

    @Test fun deadlineRunPropagatesOrdinaryFailuresUnchanged() {
        val call = CleanupCall()
        try {
            CleanupDeadline.run(5_000, call) { throw IOException("boom") }
            fail("should have thrown")
        } catch (_: CleanupDeadline.Exceeded) {
            fail("ordinary IOException must not become a timeout")
        } catch (e: IOException) {
            assertTrue(e.message == "boom")
        }
        assertEquals2(CleanupDeadline.run(5_000, CleanupCall()) { 41 + 1 }, 42)
    }

    private fun assertEquals2(actual: Int, expected: Int) = org.junit.Assert.assertEquals(expected, actual)
}
