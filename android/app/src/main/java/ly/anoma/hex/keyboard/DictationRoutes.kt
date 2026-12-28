package ly.anoma.hex.keyboard

import ly.anoma.hex.cleanup.AiCleanupSnapshot
import ly.anoma.hex.cleanup.CleanupUrls
import ly.anoma.hex.cleanup.ProviderEffective
import ly.anoma.hex.onlinedictation.OnlineSnapshot
import ly.anoma.hex.speech.SpeechOptions

/** One route named in the listening panel at recording start: the shown host and the exact host-and-port
 * binding that provider's destination applies to. */
internal data class RouteGrant(val host: String, val binding: String)

/** Where a dictation's audio and dictated text go, captured from the exact field and effective
 * provider states at recording start. A route that would not really send is null; an unnamed route
 * has no host and no binding, so nothing may leave through it later. */
internal data class DictationRoute(
    val recordingHost: String?,
    val textHost: String?,
    val recordingBinding: String? = null,
    val textBinding: String? = null)

/** The listening panel's disclosure shape. Phone names no destination. */
internal sealed interface DictationRouteDisclosure {
    data object Phone : DictationRouteDisclosure
    data class Recording(val host: String) : DictationRouteDisclosure
    data class Text(val host: String) : DictationRouteDisclosure
    data class Both(val recordingHost: String, val textHost: String,
                    val sameService: Boolean = false) : DictationRouteDisclosure
}

/** Same provider service means the same normalized host and effective port binding. Pure. */
internal fun sameService(recordingBinding: String?, textBinding: String?): Boolean =
    !recordingBinding.isNullOrBlank() && !textBinding.isNullOrBlank() &&
        recordingBinding.equals(textBinding, ignoreCase = true)

private fun bindingHost(binding: String): String = binding.substringBeforeLast(':', binding)

/** What one recording start captured from the cached provider states, and whether a Paused state
 * should be refreshed asynchronously for later recordings in the same field. */
internal data class ProviderStartCapture(
    val onlineSnapshot: OnlineSnapshot?,
    val cleanupSnapshot: AiCleanupSnapshot?,
    val route: DictationRoute,
    val refreshOnline: Boolean,
    val refreshCleanup: Boolean)

/** Captures snapshots and the route for one recording start from the cached effective states; a
 * Paused provider is not sending for this recording but requests a refresh for later ones. Pure. */
internal fun captureProviderStart(
    options: SpeechOptions,
    onlineState: ProviderEffective,
    cleanupState: ProviderEffective,
    onlineEligible: Boolean,
    cleanupEligible: Boolean,
    onlineRevision: Long,
    cleanupRevision: Long,
): ProviderStartCapture {
    val onlineSnapshot = if (onlineState.on) OnlineSnapshot(onlineRevision, onlineEligible) else null
    val cleanupSnapshot = if (cleanupState.on) {
        AiCleanupSnapshot(cleanupRevision, cleanupEligible, options.spoken.code)
    } else null
    val probe = options.copy(aiCleanup = cleanupSnapshot, onlineDictation = onlineSnapshot)
    val route = dictationRoute(probe, onlineState, cleanupState)
    return ProviderStartCapture(
        onlineSnapshot = onlineSnapshot,
        cleanupSnapshot = cleanupSnapshot,
        route = route,
        refreshOnline = onlineState.paused,
        refreshCleanup = cleanupState.paused)
}

/** The route grant for [state] at recording start: only a resolved, sending provider state for an
 * eligible field names its destination; translating audio stays local silently. Pure. */
internal fun routeGrant(state: ProviderEffective, fieldEligible: Boolean, translate: Boolean = false): RouteGrant? {
    if (!state.on || !fieldEligible || state.destination == null || state.binding == null || translate) return null
    return RouteGrant(state.destination, state.binding)
}

/** The disclosure for [options]' captured snapshots and the effective provider states at its start:
 * audio counts as online only when online dictation is on, the field was eligible and this dictation
 * is not a translation (which always stays local silently); text counts as online only when
 * Instructions is on and the field was eligible. Pure, for the tests. */
internal fun dictationRoute(options: SpeechOptions, online: ProviderEffective,
                            instructions: ProviderEffective): DictationRoute {
    val recording = routeGrant(online, options.onlineDictation?.fieldEligible == true, options.translate)
    val text = routeGrant(instructions, options.aiCleanup?.fieldEligible == true)
    return DictationRoute(recording?.host, text?.host, recording?.binding, text?.binding)
}

/** Whether the audio route named at start may still send with the provider's [currentBinding]: named
 * at start and the same valid host and port now; otherwise audio stays local. Pure. */
internal fun DictationRoute.recordingStillAllowed(currentBinding: String?): Boolean =
    recordingHost != null && CleanupUrls.bindingStillHolds(recordingBinding, currentBinding)

/** Whether the text route named at start may still send with the provider's [currentBinding]: named
 * at start and the same valid host and port now; otherwise text stays local. Pure. */
internal fun DictationRoute.textStillAllowed(currentBinding: String?): Boolean =
    textHost != null && CleanupUrls.bindingStillHolds(textBinding, currentBinding)

internal fun DictationRoute.disclosure(): DictationRouteDisclosure = when {
    recordingHost != null && textHost != null -> {
        val same = sameService(recordingBinding, textBinding)
        val onlyPortDiffers = !same && recordingBinding != null && textBinding != null &&
            bindingHost(recordingBinding).equals(bindingHost(textBinding), ignoreCase = true)
        DictationRouteDisclosure.Both(
            if (onlyPortDiffers) recordingBinding!! else recordingHost,
            if (onlyPortDiffers) textBinding!! else textHost,
            sameService = same)
    }
    recordingHost != null -> DictationRouteDisclosure.Recording(recordingHost)
    textHost != null -> DictationRouteDisclosure.Text(textHost)
    else -> DictationRouteDisclosure.Phone
}
