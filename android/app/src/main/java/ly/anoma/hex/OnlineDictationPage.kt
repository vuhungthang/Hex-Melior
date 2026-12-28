package ly.anoma.hex

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import ly.anoma.hex.cleanup.ProviderConsent
import ly.anoma.hex.cleanup.ProviderStateCache
import ly.anoma.hex.onlinedictation.OnlineDictationPageState
import ly.anoma.hex.onlinedictation.OnlineDictationSettings

/** Settings › Online dictation: the switch and the Provider row that opens its setup page (web
 * address, model, key, copying Instructions' service and Test live there). Tapping the switch on
 * while the provider is incomplete opens that page and stays off; complete asks for the
 * confirmation first when the host is new. Its settings are its own, stored only on this phone. */
@Composable
internal fun OnlineDictationPage(revision: Int, openProvider: () -> Unit = {}) {
    val context = LocalContext.current
    val settings = remember(context) { OnlineDictationSettings(context) }
    val providerCacheVersion by ProviderStateCache.changes.collectAsState()
    val state = remember(revision, providerCacheVersion) { settings.effectiveState() }
    var enabled by remember(revision, providerCacheVersion) { mutableStateOf(state.on || state.paused) }
    var confirmTarget by remember { mutableStateOf<ProviderConsent.ConsentTarget?>(null) }
    val complete = remember(revision, providerCacheVersion) { settings.canEnable() }
    val host = if (complete || state.paused) state.destination else null
    val toggleNote = if (state.paused) stringResource(R.string.provider_paused_key_unavailable) + "\n" +
        stringResource(R.string.provider_key_will_retry)
    else stringResource(ProviderConsent.goingNote(true, enabled, host), host ?: "")
    // This page never sends while it is actually in the foreground: the flag follows window focus
    // (and MainActivity clears it on pause/focus loss), so leaving by Home, Recents or Back cannot
    // strand it true and block dictation elsewhere.
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused) { OnlineDictationPageState.showing = windowFocused }
    DisposableEffect(Unit) { onDispose { OnlineDictationPageState.showing = false } }

    Column {
        Card {
            Toggle(stringResource(R.string.provider_use_online), toggleNote,
                enabled, noteLines = Int.MAX_VALUE) { on ->
                when (ProviderConsent.toggleAction(on, complete,
                    ProviderConsent.needsConfirm(settings.privacyAckHost, state.binding))) {
                    ProviderConsent.ToggleAction.TurnOff -> { enabled = false; settings.enabled = false }
                    ProviderConsent.ToggleAction.OpenProvider -> openProvider()
                    ProviderConsent.ToggleAction.Confirm -> confirmTarget =
                        ProviderConsent.ConsentTarget(state.binding.orEmpty(), host.orEmpty())
                    ProviderConsent.ToggleAction.TurnOn -> { enabled = true; settings.enabled = true }
                }
            }
            Rule()
            Entry(stringResource(R.string.provider_title),
                note = host ?: stringResource(R.string.provider_not_set_up),
                noteLines = Int.MAX_VALUE, action = openProvider)
        }
        val target = confirmTarget
        if (target != null) ProviderConfirmDialog(
            title = stringResource(R.string.provider_confirm_online_title),
            text = stringResource(R.string.provider_confirm_online_text,
                ProviderConsent.confirmHost(target.destination)),
            onDismiss = { confirmTarget = null },
            onConfirm = {
                val current = settings.effectiveState()
                if (ProviderConsent.confirmAllowed(target.binding, current.binding,
                        current.keyUsable && current.destination != null && settings.canEnable())) {
                    settings.privacyAckHost = target.binding
                    enabled = true; settings.enabled = true
                }
                confirmTarget = null
            })
    }
}
