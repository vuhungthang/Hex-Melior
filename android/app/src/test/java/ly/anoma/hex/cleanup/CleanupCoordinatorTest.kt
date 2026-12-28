package ly.anoma.hex.cleanup

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanupCoordinatorTest {
    private val config = CleanupConfig(true, "https://api.example.com/v1", "test-model", "test-key")

    /** Serves [replyFor] after [delayMs], so completion order can be made to differ from submit order. */
    private class DelayedTransport(private val delayMs: (String) -> Long,
                                   private val replyFor: (String) -> String) : CleanupTransport {
        val calls = AtomicInteger()
        val disconnects = AtomicInteger()
        override fun exchange(url: String, apiKey: String, body: ByteArray, call: CleanupCall,
                              deadlineNanos: Long): RawResponse {
            calls.incrementAndGet()
            val request = String(body, StandardCharsets.UTF_8)
            val transcript = request.substringAfter("<<<transcript>>>\n").substringBefore("\n<<<end")
            val supplied = replyFor(transcript)
            val json = """{"choices":[{"message":{"content":"${supplied.replace("\\", "\\\\").replace("\"", "\\\"")}"},"finish_reason":"stop"}]}"""
            val stream = object : InputStream() {
                private var sent = false
                override fun read(): Int {
                    val bytes = read(ByteArray(1), 0, 1)
                    return if (bytes < 0) -1 else json.toByteArray(StandardCharsets.UTF_8)[0].toInt()
                }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (!sent) { Thread.sleep(delayMs(transcript)); sent = true }
                    val delegate = streamBytes
                    val n = delegate.read(b, off, len)
                    return n
                }
                val streamBytes = ByteArrayInputStream(json.toByteArray(StandardCharsets.UTF_8))
            }
            return RawResponse(200, "application/json", null, stream) { disconnects.incrementAndGet() }
        }
    }

    private class Recorder {
        val deliveries = CopyOnWriteArrayList<Triple<String, Boolean, CleanupFailure?>>()
        val latch = CountDownLatch(2)
        val deliver: (String, Boolean, CleanupFailure?) -> Unit = { text, cleaned, reason ->
            deliveries += Triple(text, cleaned, reason)
            latch.countDown()
        }
    }

    @Test fun insertionsStayInSpokenOrderWhenTheSecondReplyIsFaster() {
        // First dictation replies slowly, second fast: the second's insertion waits for the first.
        val transport = DelayedTransport(
            delayMs = { if (it.contains("first")) 400 else 10 },
            replyFor = { if (it.contains("first")) "First spoken text here." else "Second spoken text here." })
        val coordinator = CleanupCoordinator(transport, poster = { it.run() })
        val recorder = Recorder()
        try {
            coordinator.submit("first spoken text here", 1L, { config }, { 1L }, eligibleNow = { true }, recorder.deliver)
            coordinator.submit("second spoken text here", 1L, { config }, { 1L }, eligibleNow = { true }, recorder.deliver)
            assertTrue(recorder.latch.await(10, TimeUnit.SECONDS))
            assertEquals(
                listOf(Triple("First spoken text here.", true, null), Triple("Second spoken text here.", true, null)),
                recorder.deliveries.toList())
        } finally { coordinator.close() }
    }

    @Test fun skipInsertsTheOriginalAtOnceAndDiscardsTheLateReply() {
        val transport = DelayedTransport(delayMs = { 600 }, replyFor = { "Cleaned late text." })
        val coordinator = CleanupCoordinator(transport, poster = { it.run() })
        val delivered = CopyOnWriteArrayList<Triple<String, Boolean, CleanupFailure?>>()
        val latch = CountDownLatch(1)
        try {
            val handle = coordinator.submit("original spoken text", 1L, { config }, { 1L }, eligibleNow = { true }) { text, cleaned, reason ->
                delivered += Triple(text, cleaned, reason)
                latch.countDown()
            }
            Thread.sleep(100)
            handle.skip()
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertEquals(listOf(Triple("original spoken text", false, null)), delivered.toList())
            Thread.sleep(800)
            assertEquals(1, delivered.size)
        } finally { coordinator.close() }
    }

    @Test fun aReplyPastTheDeadlineIsDiscardedForTheOriginal() {
        val transport = DelayedTransport(delayMs = { 1500 }, replyFor = { "Cleaned late text." })
        val coordinator = CleanupCoordinator(transport, poster = { it.run() }, timeoutMs = 200)
        val delivered = CopyOnWriteArrayList<Triple<String, Boolean, CleanupFailure?>>()
        val latch = CountDownLatch(1)
        try {
            coordinator.submit("original spoken text", 1L, { config }, { 1L }, eligibleNow = { true }) { text, cleaned, reason ->
                delivered += Triple(text, cleaned, reason)
                latch.countDown()
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertEquals(listOf(Triple("original spoken text", false, CleanupFailure.Timeout)), delivered.toList())
        } finally { coordinator.close() }
    }

    @Test fun routeBindingMovedBeforeSendingMakesNoRequest() {
        val transport = DelayedTransport(delayMs = { 0 }, replyFor = { "Cleaned text." })
        val coordinator = CleanupCoordinator(transport, poster = { it.run() })
        val latch = CountDownLatch(1)
        val delivered = CopyOnWriteArrayList<Triple<String, Boolean, CleanupFailure?>>()
        try {
            coordinator.submit("original spoken text", 1L, { config }, { 1L }, eligibleNow = { true },
                routeValid = { false }) { text, cleaned, reason ->
                delivered += Triple(text, cleaned, reason)
                latch.countDown()
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertEquals(0, transport.calls.get())
            assertEquals(listOf(Triple("original spoken text", false, CleanupFailure.Ineligible)), delivered.toList())
        } finally { coordinator.close() }
    }

    @Test fun ineligibleBeforeSendingMakesNoRequest() {
        val transport = DelayedTransport(delayMs = { 0 }, replyFor = { "Cleaned text." })
        val coordinator = CleanupCoordinator(transport, poster = { it.run() })
        val latch = CountDownLatch(1)
        val delivered = CopyOnWriteArrayList<Triple<String, Boolean, CleanupFailure?>>()
        try {
            coordinator.submit("original spoken text", 1L, { config }, { 1L }, eligibleNow = { false }) { text, cleaned, reason ->
                delivered += Triple(text, cleaned, reason)
                latch.countDown()
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertEquals(0, transport.calls.get())
            assertEquals(listOf(Triple("original spoken text", false, CleanupFailure.Ineligible)), delivered.toList())
        } finally { coordinator.close() }
    }

    @Test fun eligibilityLostDuringReloadSendsNothingAndInsertsTheOriginal() {
        val transport = DelayedTransport(delayMs = { 0 }, replyFor = { "Cleaned text." })
        val coordinator = CleanupCoordinator(transport, poster = { it.run() })
        val eligible = AtomicBoolean(true)
        val latch = CountDownLatch(1)
        val delivered = CopyOnWriteArrayList<Triple<String, Boolean, CleanupFailure?>>()
        try {
            coordinator.submit("original spoken text", 1L,
                reload = { eligible.set(false); config },
                currentRevision = { 1L },
                eligibleNow = { eligible.get() }) { text, cleaned, reason ->
                delivered += Triple(text, cleaned, reason)
                latch.countDown()
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertEquals("eligibility must be rechecked before connecting", 0, transport.calls.get())
            assertEquals(listOf(Triple("original spoken text", false, CleanupFailure.Ineligible)), delivered.toList())
        } finally { coordinator.close() }
    }

    @Test fun eligibilityLostBetweenConnectingAndWritingSendsNothingAndInsertsTheOriginal() {
        val eligible = AtomicBoolean(true)
        var wroteBody = false
        val transport = object : CleanupTransport {
            override fun exchange(url: String, apiKey: String, body: ByteArray, call: CleanupCall,
                                  deadlineNanos: Long): RawResponse {
                call.requireSendable() // before connecting
                eligible.set(false) // field becomes ineligible while connecting
                call.requireSendable() // right before writing
                wroteBody = true
                val json = """{"choices":[{"message":{"content":"Cleaned text."},"finish_reason":"stop"}]}"""
                return RawResponse(200, "application/json", null,
                    ByteArrayInputStream(json.toByteArray(StandardCharsets.UTF_8))) {}
            }
        }
        val coordinator = CleanupCoordinator(transport, poster = { it.run() })
        val latch = CountDownLatch(1)
        val delivered = CopyOnWriteArrayList<Triple<String, Boolean, CleanupFailure?>>()
        try {
            coordinator.submit("original spoken text", 1L, { config }, { 1L },
                eligibleNow = { eligible.get() }) { text, cleaned, reason ->
                delivered += Triple(text, cleaned, reason)
                latch.countDown()
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertFalse("no transcript may be written after eligibility is lost", wroteBody)
            assertEquals(listOf(Triple("original spoken text", false, CleanupFailure.Ineligible)), delivered.toList())
        } finally { coordinator.close() }
    }

    @Test fun becomingIneligibleMidRequestAbortsToTheOriginal() {
        val eligible = AtomicBoolean(true)
        val transport = DelayedTransport(delayMs = { 500 }, replyFor = { "Cleaned text." })
        val coordinator = CleanupCoordinator(transport, poster = { it.run() })
        val latch = CountDownLatch(1)
        val delivered = CopyOnWriteArrayList<Triple<String, Boolean, CleanupFailure?>>()
        try {
            coordinator.submit("original spoken text", 1L, { config }, { 1L }, eligibleNow = { eligible.get() }) { text, cleaned, reason ->
                delivered += Triple(text, cleaned, reason)
                latch.countDown()
            }
            Thread.sleep(150)
            eligible.set(false)
            coordinator.abortIneligible()
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertEquals(listOf(Triple("original spoken text", false, CleanupFailure.Ineligible)), delivered.toList())
            Thread.sleep(700)
            assertEquals(1, delivered.size)
        } finally { coordinator.close() }
    }

    @Test fun aNetworkFailureDeliversTheOriginalWithItsReason() {
        val transport = object : CleanupTransport {
            override fun exchange(url: String, apiKey: String, body: ByteArray, call: CleanupCall,
                                  deadlineNanos: Long): RawResponse = throw IOException("down")
        }
        val coordinator = CleanupCoordinator(transport, poster = { it.run() })
        val latch = CountDownLatch(1)
        val delivered = CopyOnWriteArrayList<Triple<String, Boolean, CleanupFailure?>>()
        try {
            coordinator.submit("original spoken text", 1L, { config }, { 1L }, eligibleNow = { true }) { text, cleaned, reason ->
                delivered += Triple(text, cleaned, reason)
                latch.countDown()
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertEquals(listOf(Triple("original spoken text", false, CleanupFailure.Network)), delivered.toList())
        } finally { coordinator.close() }
    }

    // Repair round 1, items 2, 3 and 8.
    @Test fun passthroughDictationWaitsBehindAPendingCleanUp() {
        val transport = DelayedTransport(
            delayMs = { 400 },
            replyFor = { "First spoken text here." })
        val coordinator = CleanupCoordinator(transport, poster = { it.run() })
        val recorder = Recorder()
        try {
            coordinator.submit("first spoken text here", 1L, { config }, { 1L }, eligibleNow = { true }, recorder.deliver)
            assertTrue(coordinator.hasPending())
            // A short second dictation skips clean-up itself but must still land second.
            coordinator.submitImmediate("second spoken text here", recorder.deliver)
            assertTrue(recorder.latch.await(10, TimeUnit.SECONDS))
            assertEquals(
                listOf(Triple("First spoken text here.", true, null),
                    Triple("second spoken text here", false, null)),
                recorder.deliveries.toList())
        } finally { coordinator.close() }
    }

    @Test fun staleRevisionMakesNoRequest() {
        val transport = DelayedTransport(delayMs = { 0 }, replyFor = { "Cleaned text here." })
        val coordinator = CleanupCoordinator(transport, poster = { it.run() })
        val latch = CountDownLatch(1)
        val delivered = CopyOnWriteArrayList<Triple<String, Boolean, CleanupFailure?>>()
        try {
            coordinator.submit("original spoken text", 1L, { config }, { 2L }, eligibleNow = { true }) { text, cleaned, reason ->
                delivered += Triple(text, cleaned, reason)
                latch.countDown()
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertEquals(0, transport.calls.get())
            assertEquals(listOf(Triple("original spoken text", false, CleanupFailure.Ineligible)), delivered.toList())
        } finally { coordinator.close() }
    }

    @Test fun unusableReloadedSettingsMakeNoRequest() {
        val transport = DelayedTransport(delayMs = { 0 }, replyFor = { "Cleaned text here." })
        val coordinator = CleanupCoordinator(transport, poster = { it.run() })
        val latch = CountDownLatch(1)
        val delivered = CopyOnWriteArrayList<Triple<String, Boolean, CleanupFailure?>>()
        try {
            coordinator.submit("original spoken text", 1L, { null }, { 1L }, eligibleNow = { true }) { text, cleaned, reason ->
                delivered += Triple(text, cleaned, reason)
                latch.countDown()
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertEquals(0, transport.calls.get())
            assertEquals(listOf(Triple("original spoken text", false, CleanupFailure.Ineligible)), delivered.toList())
        } finally { coordinator.close() }
    }

    @Test fun cancelStaleDisconnectsAndDiscardsTheLateReply() {
        val transport = DelayedTransport(delayMs = { 600 }, replyFor = { "Cleaned text here." })
        val coordinator = CleanupCoordinator(transport, poster = { it.run() })
        val latch = CountDownLatch(1)
        val delivered = CopyOnWriteArrayList<Triple<String, Boolean, CleanupFailure?>>()
        try {
            coordinator.submit("original spoken text", 1L, { config }, { 1L }, eligibleNow = { true }) { text, cleaned, reason ->
                delivered += Triple(text, cleaned, reason)
                latch.countDown()
            }
            Thread.sleep(150)
            coordinator.cancelStale(2L)
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertEquals(listOf(Triple("original spoken text", false, CleanupFailure.Ineligible)), delivered.toList())
            assertTrue("disconnects=${transport.disconnects.get()}", transport.disconnects.get() > 0)
            Thread.sleep(800)
            assertEquals(1, delivered.size)
        } finally { coordinator.close() }
    }

    // Repair round 2, item 1: revision bumps while the reload is paused; the recheck after
    // the reload must stop the send with zero requests.
    @Test fun revisionBumpDuringReloadStopsTheSend() {
        val transport = DelayedTransport(delayMs = { 0 }, replyFor = { "Cleaned text here." })
        val coordinator = CleanupCoordinator(transport, poster = { it.run() })
        val rev = java.util.concurrent.atomic.AtomicLong(1L)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val latch = CountDownLatch(1)
        val delivered = CopyOnWriteArrayList<Triple<String, Boolean, CleanupFailure?>>()
        try {
            coordinator.submit("original spoken text", 1L,
                reload = { entered.countDown(); release.await(10, TimeUnit.SECONDS); config },
                currentRevision = { rev.get() },
                eligibleNow = { true }) { text, cleaned, reason ->
                delivered += Triple(text, cleaned, reason)
                latch.countDown()
            }
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            rev.set(2L)
            release.countDown()
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertEquals(0, transport.calls.get())
            assertEquals(listOf(Triple("original spoken text", false, CleanupFailure.Ineligible)), delivered.toList())
        } finally { coordinator.close() }
    }

    @Test fun keptOfferWinsOverAFailureNotice() {
        assertEquals(CleanupDeliveryNotice.KeptOffer,
            cleanupDeliveryNotice(cleanedUsable = false, insertedDirectly = false, keptPending = true, hasFailure = true))
        assertEquals(CleanupDeliveryNotice.KeptOffer,
            cleanupDeliveryNotice(cleanedUsable = true, insertedDirectly = false, keptPending = true, hasFailure = false))
        assertEquals(CleanupDeliveryNotice.UseOriginal,
            cleanupDeliveryNotice(cleanedUsable = true, insertedDirectly = true, keptPending = false, hasFailure = false))
        assertEquals(CleanupDeliveryNotice.Failure,
            cleanupDeliveryNotice(cleanedUsable = false, insertedDirectly = true, keptPending = false, hasFailure = true))
        assertEquals(CleanupDeliveryNotice.None,
            cleanupDeliveryNotice(cleanedUsable = false, insertedDirectly = true, keptPending = false, hasFailure = false))
    }

    @Test fun gateCoversEveryIneligibleFieldKindAndShortTexts() {
        assertTrue(CleanupGate.eligible(false, true, false, false, true, 3))
        assertFalse(CleanupGate.eligible(true, true, false, false, true, 9))       // password
        assertFalse(CleanupGate.eligible(false, false, false, false, true, 9))     // no personalised learning
        assertFalse(CleanupGate.eligible(false, true, true, false, true, 9))       // URL (exact)
        assertFalse(CleanupGate.eligible(false, true, false, false, false, 9))     // email / no word field
        assertFalse(CleanupGate.eligible(false, true, false, true, true, 9))       // TYPE_NULL (key events)
        assertFalse(CleanupGate.eligible(false, true, false, false, true, 2))      // under three words
        assertTrue(CleanupGate.fieldEligible(false, true, false, false, true))
    }
}
