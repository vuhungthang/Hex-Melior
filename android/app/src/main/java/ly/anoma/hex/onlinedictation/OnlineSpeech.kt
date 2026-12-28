package ly.anoma.hex.onlinedictation

import android.content.Context
import ly.anoma.hex.cleanup.CleanupCall
import ly.anoma.hex.cleanup.CleanupUrls
import ly.anoma.hex.speech.DictationTimes
import ly.anoma.hex.speech.Heard
import ly.anoma.hex.speech.LanguageChoice
import ly.anoma.hex.speech.LocalSpeech
import ly.anoma.hex.speech.RanOn
import ly.anoma.hex.speech.Recognizer
import ly.anoma.hex.speech.SpeechModel
import ly.anoma.hex.speech.SpeechOptions

/** Said with a fallback dictation's text: the online try failed and the local model wrote it instead.
 * The keyboard shows it in the phone's language; nothing here carries text, audio or the key. */
internal const val ONLINE_FAILED_NOTE = "Online dictation failed: used the local model"

/** The keyboard's recognizer with online dictation in front of the local one: a dictation that carries an
 * [OnlineSnapshot] (only keyboard dictation does, and only from an eligible field) is sent once to the provider
 * the person set, on this background thread — never the main thread, so typing keeps flowing, and a second
 * dictation's recording still queues behind it in spoken order (MicCapture). Settings are re-read just before
 * sending under the snapshot's revision, so turning it off, clearing the key or changing the host while a
 * request waits stops the audio being sent ([CleanupCall.stillValid] is asked before each write, and
 * [cancelInFlight] disconnects it). Any failure — no network, the 20 s timeout, an HTTP error, a bad reply,
 * invalid settings — runs the SAME audio through the selected local model, so no words are lost, with
 * [ONLINE_FAILED_NOTE]; a dictation the person discarded ([abort]) is never retried. A blank provider reply
 * is a failure and falls back the same way. The result then follows the existing path (SpokenText, vocabulary,
 * order, AI clean-up).
 * Diagnostics name it honestly ([RanOn.Online] / [RanOn.OnlineFallback]) with durations only. */
internal class OnlineSpeech(
    private val local: Recognizer,
    private val transport: OnlineTransport,
    private val settings: OnlineDictationSettings,
    /** Whether the field open now still allows sending, rechecked just before the audio would leave.
     * Places that never attach a snapshot never ask. */
    private val eligibleNow: () -> Boolean = { true },
    private val timeoutMs: Long = OnlineTranscriptionClient.TIMEOUT_MS,
) : Recognizer {
    constructor(
        app: Context,
        eligibleNow: () -> Boolean = { true },
        timeoutMs: Long = OnlineTranscriptionClient.TIMEOUT_MS,
    ) : this(LocalSpeech(app), HttpOnlineTransport, OnlineDictationSettings(app), eligibleNow, timeoutMs)

    private val flightLock = Any()
    @Volatile private var inFlight: CleanupCall? = null
    @Volatile private var inFlightJob = Long.MIN_VALUE
    @Volatile private var abandonedJob = Long.MIN_VALUE
    @Volatile private var lastSpent: SpeechModel.Spent? = null

    /** Publishes the in-flight call and its job together, under the one lock [abort]/[cancelInFlight] read
     * them under, so a discard or settings change landing at any point — before the reload, during it, or
     * while connecting — always finds (or, via stillValid's abandoned/revision checks, fences off) this call. */
    private fun publishFlight(call: CleanupCall, job: Long) = synchronized(flightLock) {
        inFlight = call
        inFlightJob = job
    }

    private fun clearFlight(job: Long) = synchronized(flightLock) {
        if (inFlightJob == job) { inFlight = null; inFlightJob = Long.MIN_VALUE }
    }

    /** Whether [options] would go online now: a snapshot from an eligible field, not a translation, and
     * settings that could send at this moment (no decryption). [prepare] asks this so the local model is not
     * loaded while a person speaks only to be skipped; [decode] rechecks every part again. */
    private fun intended(options: SpeechOptions): Boolean {
        val snapshot = options.onlineDictation ?: return false
        val startBinding = options.recordingStartBinding ?: return false
        return snapshot.fieldEligible && !options.translate &&
            CleanupUrls.bindingStillHolds(startBinding, settings.currentBinding()) &&
            settings.settingsUsableForSendGate()
    }

    override fun prepare(options: SpeechOptions): Boolean =
        if (intended(options)) false else local.prepare(options)

    override fun decode(pcm: ShortArray, count: Int, options: SpeechOptions, job: Long): Heard {
        val snapshot = options.onlineDictation ?: return local.decode(pcm, count, options, job)
        val startBinding = options.recordingStartBinding
        // Paste in English (translate), a field that never allowed sending, and a recording the
        // listening panel did not name as online (no start binding) stay local, silently.
        if (options.translate || !snapshot.fieldEligible || startBinding == null) {
            return local.decode(pcm, count, options, job)
        }
        if (!runCatching { eligibleNow() }.getOrDefault(false)) return local.decode(pcm, count, options, job)
        val started = System.nanoTime()
        val call = CleanupCall()
        // Asked before connect and before every write: not discarded, settings unmoved, the exact
        // host-and-port binding named at recording start unchanged, and the field still allows
        // sending right now (rechecked here as well as below, since the reload can take time).
        call.stillValid = {
            abandonedJob != job && settings.revision() == snapshot.revision &&
                CleanupUrls.bindingStillHolds(startBinding, settings.currentBinding()) &&
                runCatching { eligibleNow() }.getOrDefault(false)
        }
        // Published before the reload, so an abort or settings change during it disconnects this call;
        // one landing just before the publish is still fenced off by the abandoned check in stillValid.
        publishFlight(call, job)
        try {
            val config = if (snapshot.revision == runCatching { settings.revision() }.getOrDefault(Long.MIN_VALUE)) {
                runCatching { settings.reloadForSend(startBinding) }.getOrNull()
            } else null
            // Discarded while reloading: never sent, never retried locally.
            if (abandonedJob == job) return Heard(null)
            // Settings changed since this dictation started (off, key cleared, host/model/binding edited)
            // or no longer usable: nothing is sent; the same audio goes to the local model with the note.
            if (config == null) return fallback(pcm, count, options, job, started)
            // The field stopped allowing sending during the reload: stay local, silently, as at the start.
            if (!runCatching { eligibleNow() }.getOrDefault(false)) return local.decode(pcm, count, options, job)
            val outcome = try {
                OnlineTranscriptionClient.transcribe(config, pcm, count,
                    options.languages.map { it.code }, transport, call, timeoutMs)
            } catch (_: Exception) {
                ly.anoma.hex.onlinedictation.OnlineOutcome.Failure(ly.anoma.hex.cleanup.CleanupFailure.Network)
            }
            return finishOutcome(outcome, pcm, count, options, job, started)
        } finally {
            clearFlight(job)
        }
    }

    private fun finishOutcome(outcome: OnlineOutcome, pcm: ShortArray, count: Int, options: SpeechOptions,
                              job: Long, started: Long): Heard {
        // Discarded while it waited: never retried locally, and the late reply is dropped.
        if (abandonedJob == job) return Heard(null)
        return when (outcome) {
            // A blank or whitespace reply is a failure, not "no speech": the same audio goes local (D2).
            // (Silence still never reaches here — MicCapture's speech gates run before decode.)
            is OnlineOutcome.Success -> if (outcome.text.isBlank()) {
                fallback(pcm, count, options, job, started)
            } else {
                lastSpent = SpeechModel.Spent(job, started, System.nanoTime(), -1L, null, false,
                    RanOn.Online, 0, languageChoice(options))
                Heard(outcome.text, null, languageChoice(options)?.language)
            }
            is OnlineOutcome.Failure -> fallback(pcm, count, options, job, started)
        }
    }

    /** The same audio through the selected local model, with [ONLINE_FAILED_NOTE] riding its text. */
    private fun fallback(pcm: ShortArray, count: Int, options: SpeechOptions, job: Long, started: Long): Heard {
        val heard = local.decode(pcm, count, options, job)
        val localSpent = runCatching { local.spent(job) }.getOrNull()
        lastSpent = if (localSpent != null) {
            SpeechModel.Spent(job, started, localSpent.endedAt, localSpent.cpuMs, localSpent.timings,
                localSpent.loaded, RanOn.OnlineFallback, localSpent.threads, localSpent.choice, localSpent.usedModel)
        } else {
            SpeechModel.Spent(job, started, System.nanoTime(), -1L, null, false,
                RanOn.OnlineFallback, 0, languageChoice(options))
        }
        val note = when {
            heard.note == null -> ONLINE_FAILED_NOTE
            heard.note == ONLINE_FAILED_NOTE -> heard.note
            else -> heard.note
        }
        return Heard(heard.text, note, heard.spoken)
    }

    /** One candidate is no choice, as local decode reports it; several candidates have no provider choice. */
    private fun languageChoice(options: SpeechOptions): LanguageChoice? =
        if (options.candidates.size <= 1) options.candidates.firstOrNull()
            ?.let { LanguageChoice(options.candidates.ifEmpty { listOf(options.spoken) }, 0, null) }
        else null

    override fun abort(job: Long) {
        // Recorded first: stillValid fences the send even if this discard lands before the flight is
        // published; the lock then finds and disconnects the call if it already is.
        abandonedJob = job
        val call = synchronized(flightLock) { inFlight?.takeIf { inFlightJob == job } }
        call?.cancel()
        local.abort(job)
    }

    /** Settings changed under an in-flight request: disconnect it, so nothing more is sent. Its decode then
     * falls back to the local model with the same audio (a discarded dictation is the only non-retry). A
     * change landing just before the flight publishes is fenced off by stillValid's revision check. */
    fun cancelInFlight() {
        val call = synchronized(flightLock) { inFlight }
        call?.cancel()
    }

    override fun spent(job: Long): SpeechModel.Spent? =
        lastSpent?.takeIf { it.job == job } ?: local.spent(job)

    override fun timed(times: DictationTimes, options: SpeechOptions) = local.timed(times, options)
}
