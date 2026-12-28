package ly.anoma.hex.cleanup

/** Associates a provider Test with the configuration snapshot it started for: each edit or page leave
 * bumps the generation and cancels the outstanding call, so a late result is ignored. A result is
 * accepted only while its generation and the whole snapshot (address, model, key draft, Instructions
 * and saved-key revision) still match. Pure except the CleanupCall it owns, for the tests. */
internal class ProviderTestRuns {
    data class Snapshot(val baseUrl: String, val model: String, val keyDraft: String,
                        val instructions: String = "", val savedKeyRevision: Long = 0L)

    private var generation = 0L
    private var call: CleanupCall? = null

    fun begin(snapshot: Snapshot): Pair<Long, CleanupCall> {
        generation++
        call?.cancel()
        val fresh = CleanupCall()
        call = fresh
        return generation to fresh
    }

    fun cancel() {
        generation++
        call?.cancel()
        call = null
    }

    fun accept(generation: Long, started: Snapshot, current: Snapshot): Boolean =
        generation == this.generation && started == current

    /** Whether [generation] is still the current Test but its settings changed since it started, so
     * the result must say "Settings changed. Test again." instead of showing a reply. Pure. */
    fun changed(generation: Long, started: Snapshot, current: Snapshot): Boolean =
        generation == this.generation && started != current

    fun finish(generation: Long) {
        if (generation == this.generation) call = null
    }

    fun active(): CleanupCall? = call
}
