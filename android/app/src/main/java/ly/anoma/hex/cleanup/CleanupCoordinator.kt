package ly.anoma.hex.cleanup

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** Field eligibility for AI clean-up, from the field's typing facts ([ly.anoma.hex.keyboard.FieldTyping]):
 * never a password field, never one that asks for no personalised learning, never a URL, email or
 * TYPE_NULL field, and [minWords] words or more. Pure over those facts, so it tests on the JVM. */
internal object CleanupGate {
    const val MIN_WORDS = 3

    fun fieldEligible(secure: Boolean, learns: Boolean, exact: Boolean, keyEvents: Boolean, wordsField: Boolean): Boolean =
        !secure && learns && !exact && !keyEvents && wordsField

    fun eligible(secure: Boolean, learns: Boolean, exact: Boolean, keyEvents: Boolean, wordsField: Boolean,
                 wordCount: Int): Boolean =
        fieldEligible(secure, learns, exact, keyEvents, wordsField) && wordCount >= MIN_WORDS
}

/** Runs clean-up attempts on its own executor (never the main or transcription thread, so a second
 * dictation can be recorded and decoded meanwhile) and delivers each result — cleaned text, or the
 * original with its failure reason — strictly in spoken order. A slow first request therefore holds
 * a fast second one's insertion, exactly as dictation itself queues. Skipping or aborting completes
 * the job with the original at once and discards any late reply; [eligibleNow] is rechecked just
 * before sending and again before a cleaned result is delivered. */
internal class CleanupCoordinator(
    private val transport: CleanupTransport,
    private val poster: (Runnable) -> Unit,
    private val timeoutMs: Long = CleanupClient.TIMEOUT_MS,
    /** The engine behind the provider call: the HTTP one over [transport] unless a test (or a
     * future on-device model) supplies its own. */
    private val engine: InstructionsEngine = HttpInstructionsEngine(transport),
    private val executor: ExecutorService =
        Executors.newCachedThreadPool { r -> Thread(r, "Hex AI cleanup").apply { isDaemon = true } },
) {
    private class Delivery(val text: String, val cleaned: Boolean, val reason: CleanupFailure?,
                           val deliver: (String, Boolean, CleanupFailure?) -> Unit)

    internal class Job(val seq: Long, val original: String, val revision: Long,
                      val reload: () -> CleanupConfig?, val currentRevision: () -> Long,
                      val eligibleNow: () -> Boolean, val routeValid: () -> Boolean,
                      val deliver: (String, Boolean, CleanupFailure?) -> Unit) {
        val call = CleanupCall()
        @Volatile var done = false
    }

    /** One submitted dictation: [skip] inserts the original at once (the strip's control). */
    inner class Handle internal constructor(private val job: Job) {
        fun skip() {
            job.call.cancel()
            complete(job, job.original, cleaned = false, reason = null)
        }

        /** Aborts without a failure notice of its own: the delivery carries [CleanupFailure.Ineligible]. */
        internal fun abortIneligible() {
            job.call.cancel()
            complete(job, job.original, cleaned = false, reason = CleanupFailure.Ineligible)
        }
    }

    private val lock = Any()
    private val sequence = AtomicLong()
    private val jobs = HashMap<Long, Job>()
    private val finished = HashMap<Long, Delivery>()
    private var nextToDeliver = -1L
    private var closed = false

    /** Called (off the main thread) whenever the number of dictations being cleaned changes. */
    var onActiveChanged: ((Int) -> Unit)? = null

    val activeCount: Int get() = synchronized(lock) { jobs.values.count { !it.done } }

    /** Submits a dictation for clean-up under settings [revision] (snapshotted at its start, no key
     * carried). Just before sending, the revision is rechecked and settings re-read via [reload]
     * (which decrypts the key on this executor); a moved revision or unusable settings completes
     * the original without any request. A cleaned result is likewise dropped to the original if
     * the revision moved while in flight. */
    fun submit(original: String, revision: Long, reload: () -> CleanupConfig?, currentRevision: () -> Long,
               eligibleNow: () -> Boolean,
               deliver: (String, Boolean, CleanupFailure?) -> Unit): Handle =
        submit(original, revision, reload, currentRevision, eligibleNow, routeValid = { true }, deliver)

    /** As above, also refusing to send when [routeValid] stops holding (the destination's binding
     * named at recording start moved). */
    fun submit(original: String, revision: Long, reload: () -> CleanupConfig?, currentRevision: () -> Long,
               eligibleNow: () -> Boolean, routeValid: () -> Boolean,
               deliver: (String, Boolean, CleanupFailure?) -> Unit): Handle {
        val job = Job(sequence.getAndIncrement(), original, revision, reload, currentRevision, eligibleNow, routeValid, deliver)
        job.call.stillValid = {
            currentRevision() == revision && routeValid() &&
                runCatching { eligibleNow() }.getOrDefault(false)
        }
        synchronized(lock) {
            if (nextToDeliver < 0L) nextToDeliver = job.seq
            jobs[job.seq] = job
        }
        notifyActive()
        executor.execute {
            if (job.done || closed) return@execute
            if (!runCatching { eligibleNow() }.getOrDefault(false) ||
                !runCatching { routeValid() }.getOrDefault(false)) {
                complete(job, original, cleaned = false, reason = CleanupFailure.Ineligible)
                return@execute
            }
            if (job.revision != runCatching { currentRevision() }.getOrDefault(Long.MIN_VALUE)) {
                complete(job, original, cleaned = false, reason = CleanupFailure.Ineligible)
                return@execute
            }
            val config = runCatching { reload() }.getOrNull()
            // Rechecked after the reload, immediately before connecting: a switch-off, Clear or
            // host/model/key change that landed while reloading (revision bumped, binding moved,
            // or the call cancelled) stops the send here, so no stale key or transcript leaves the phone.
            if (config == null || job.call.cancelled ||
                job.revision != runCatching { currentRevision() }.getOrDefault(Long.MIN_VALUE) ||
                !runCatching { routeValid() }.getOrDefault(false) ||
                !runCatching { eligibleNow() }.getOrDefault(false)) {
                complete(job, original, cleaned = false, reason = CleanupFailure.Ineligible)
                return@execute
            }
            val outcome = engine.edit(config.instructions, original, config, job.call, timeoutMs)
            if (job.done || closed) return@execute
            when (outcome) {
                is CleanupOutcome.Success -> {
                    val stale = job.revision != runCatching { currentRevision() }.getOrDefault(Long.MIN_VALUE) ||
                        !runCatching { routeValid() }.getOrDefault(false)
                    if (stale || !runCatching { eligibleNow() }.getOrDefault(false)) {
                        complete(job, original, cleaned = false, reason = CleanupFailure.Ineligible)
                    } else {
                        complete(job, outcome.text, cleaned = true, reason = null)
                    }
                }
                is CleanupOutcome.Failure -> {
                    val reason = if (!runCatching { eligibleNow() }.getOrDefault(false)) CleanupFailure.Ineligible
                        else outcome.reason
                    complete(job, original, cleaned = false, reason = reason)
                }
            }
        }
        return Handle(job)
    }

    /** A dictation that skips clean-up itself (too short, ineligible, switched off) while an earlier
     * one is still pending: it completes at once but is delivered only after every earlier dictation,
     * so insertions stay in spoken order. With nothing pending, callers insert directly as before. */
    fun submitImmediate(original: String, deliver: (String, Boolean, CleanupFailure?) -> Unit): Handle {
        val job = Job(sequence.getAndIncrement(), original, Long.MIN_VALUE, { null }, { Long.MIN_VALUE },
            { true }, { true }, deliver)
        synchronized(lock) {
            if (nextToDeliver < 0L) nextToDeliver = job.seq
            jobs[job.seq] = job
        }
        notifyActive()
        complete(job, original, cleaned = false, reason = null)
        return Handle(job)
    }

    /** Whether any dictation is still awaiting delivery (in flight or buffered behind one). */
    fun hasPending(): Boolean = synchronized(lock) {
        nextToDeliver >= 0L && (jobs.isNotEmpty() || finished.isNotEmpty())
    }

    /** Cancels every in-flight job from an older settings [nowRevision]: disconnects it and
     * completes it with the original once; any late reply is discarded. */
    fun cancelStale(nowRevision: Long) {
        val candidates = synchronized(lock) {
            jobs.values.filter { !it.done && it.revision != Long.MIN_VALUE && it.revision != nowRevision }
        }
        for (job in candidates) Handle(job).abortIneligible()
    }

    /** The job being cleaned longest shows in the strip: it is the next one to be inserted. */
    fun head(): Handle? = synchronized(lock) {
        jobs[nextToDeliver]?.takeIf { !it.done }?.let { Handle(it) }
    }

    /** Aborts every in-flight job whose field is no longer eligible (a field change under it). */
    fun abortIneligible() {
        val candidates = synchronized(lock) { jobs.values.filter { !it.done } }
        for (job in candidates) {
            if (!runCatching { job.eligibleNow() }.getOrDefault(false)) Handle(job).abortIneligible()
        }
    }

    fun close() {
        closed = true
        val active = synchronized(lock) { jobs.values.filter { !it.done } }
        active.forEach { it.call.cancel(); it.done = true }
        executor.shutdownNow()
        notifyActive()
    }

    private fun complete(job: Job, text: String, cleaned: Boolean, reason: CleanupFailure?) {
        val toDeliver: List<Delivery>
        synchronized(lock) {
            if (job.done) return
            job.done = true
            finished[job.seq] = Delivery(text, cleaned, reason, job.deliver)
            toDeliver = ArrayList()
            while (true) {
                val next = finished.remove(nextToDeliver) ?: break
                jobs.remove(nextToDeliver)
                nextToDeliver++
                toDeliver += next
            }
        }
        notifyActive()
        for (delivery in toDeliver) {
            poster { delivery.deliver(delivery.text, delivery.cleaned, delivery.reason) }
        }
    }

    private fun notifyActive() {
        val listener = onActiveChanged ?: return
        val count = activeCount
        runCatching { listener(count) }
    }
}

/** Which strip notice a clean-up delivery earns. A dictation that went to Kept (its field went
 * away) offers "Insert dictation" there: that offer wins over a failure notice, which would
 * overwrite it and strand the kept text unreachable. */
internal enum class CleanupDeliveryNotice { None, Failure, UseOriginal, KeptOffer }

internal fun cleanupDeliveryNotice(cleanedUsable: Boolean, insertedDirectly: Boolean, keptPending: Boolean,
                                   hasFailure: Boolean): CleanupDeliveryNotice = when {
    keptPending -> CleanupDeliveryNotice.KeptOffer
    cleanedUsable && insertedDirectly -> CleanupDeliveryNotice.UseOriginal
    hasFailure && insertedDirectly -> CleanupDeliveryNotice.Failure
    else -> CleanupDeliveryNotice.None
}
