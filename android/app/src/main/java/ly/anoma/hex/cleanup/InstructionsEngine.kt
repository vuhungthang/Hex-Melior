package ly.anoma.hex.cleanup

/** The small seam between the keyboard and whatever edits dictated text by the person's
 * instructions: instructions and text in, edited text or a failure out, cancellable through the
 * [CleanupCall] (cancelling it disconnects any request in flight). Today the only implementation
 * is the HTTPS provider ([HttpInstructionsEngine] over [CleanupClient]); an on-device model can
 * be added behind this interface later without touching the keyboard or the coordinator. */
internal interface InstructionsEngine {
    fun edit(instructions: String, text: String, config: CleanupConfig, call: CleanupCall,
             timeoutMs: Long = CleanupClient.TIMEOUT_MS): CleanupOutcome

    /** Stops work on [call] at once; a late reply is discarded by the caller. */
    fun cancel(call: CleanupCall) = call.cancel()
}

/** The provider implementation: the one HTTPS attempt of [CleanupClient], with the snapshot's
 * instructions threaded into its config. Keeping it here leaves the transport injectable for tests. */
internal class HttpInstructionsEngine(
    private val transport: CleanupTransport = HttpCleanupTransport,
) : InstructionsEngine {
    override fun edit(instructions: String, text: String, config: CleanupConfig, call: CleanupCall,
                      timeoutMs: Long): CleanupOutcome =
        CleanupClient.clean(config.copy(instructions = instructions), text, transport, call, timeoutMs)
}
