package ly.anoma.hex

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ly.anoma.hex.cleanup.AiCleanupPageState
import ly.anoma.hex.cleanup.AiCleanupSettings
import ly.anoma.hex.cleanup.CleanupClient
import ly.anoma.hex.cleanup.ProviderConsent
import ly.anoma.hex.cleanup.ProviderStateCache

/** The Instructions field's local draft. It stays independent of stored settings while focused, and
 * a blank draft is decided as the localized default when focus leaves. Pure, for the tests. */
internal data class InstructionsDraft(val text: String, val focused: Boolean = false) {
    fun typed(value: String, max: Int = AiCleanupSettings.MAX_INSTRUCTIONS): InstructionsDraft =
        copy(text = value.take(max))
    fun focus(nowFocused: Boolean, defaultText: String): InstructionsDraft =
        if (!nowFocused && text.isBlank()) copy(text = defaultText, focused = false)
        else copy(focused = nowFocused)
    fun stored(defaultText: String): String =
        if (text.isBlank() || text == defaultText) "" else text
}

internal fun instructionsDraft(stored: String, defaultText: String): InstructionsDraft =
    InstructionsDraft(if (CleanupClient.isDefaultInstructions(stored)) defaultText else stored)

/** Settings › Instructions: the switch, the person's instructions in their own box, and the
 * Provider row that opens its setup page. Tapping the switch on while the provider is incomplete
 * opens that page and stays off; complete asks for the confirmation first when the host is new.
 * The text itself is edited only here and stored only on this phone. */
@Composable
internal fun AiCleanupPage(revision: Int, openProvider: () -> Unit = {}) {
    val context = LocalContext.current
    val settings = remember(context) { AiCleanupSettings(context) }
    val defaultText = stringResource(R.string.instructions_default)
    val providerCacheVersion by ProviderStateCache.changes.collectAsState()
    val state = remember(revision, providerCacheVersion) { settings.effectiveState() }
    var enabled by remember(revision, providerCacheVersion) { mutableStateOf(state.on || state.paused) }
    var confirmTarget by remember { mutableStateOf<ProviderConsent.ConsentTarget?>(null) }
    var draft by remember { mutableStateOf(instructionsDraft(settings.instructions, defaultText)) }
    fun store(next: InstructionsDraft) {
        val stored = next.stored(defaultText)
        val current = if (CleanupClient.isDefaultInstructions(settings.instructions)) "" else settings.instructions
        if (stored != current) settings.instructions = stored
    }
    // Keep the draft independent while focused; settings changes while away update it from storage.
    LaunchedEffect(revision, defaultText) {
        if (!draft.focused) draft = instructionsDraft(settings.instructions, defaultText)
    }
    val complete = remember(revision, providerCacheVersion) { settings.canEnable() }
    val host = if (complete || state.paused) state.destination else null
    val toggleNote = if (state.paused) stringResource(R.string.provider_paused_key_unavailable) + "\n" +
        stringResource(R.string.provider_key_will_retry)
    else stringResource(ProviderConsent.goingNote(false, enabled, host), host ?: "")
    val ink = colorResource(R.color.ink)
    val fieldStyle = TextStyle(color = ink, fontFamily = inter, fontSize = 16.sp)
    // This page's own field never sends while it is actually in the foreground: the flag follows
    // window focus (and MainActivity clears it on pause/focus loss), so leaving by Home, Recents
    // or Back cannot strand it true and block clean-up in other apps.
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused) { AiCleanupPageState.showing = windowFocused }
    DisposableEffect(Unit) { onDispose { AiCleanupPageState.showing = false } }

    Column {
        Card {
            Toggle(stringResource(R.string.provider_use_instructions), toggleNote,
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
            Column(Modifier.fillMaxWidth().padding(top = UiSpacing.rowTop, bottom = UiSpacing.rowVertical)) {
                // The instructions in a clearly editable box; their name stays for screen readers
                // (the field's content description) with no heading shown.
                Box(Modifier.fillMaxWidth()
                    .border(1.dp, colorResource(R.color.rule), RoundedCornerShape(8.dp))
                    .padding(12.dp)) {
                    BasicTextField(value = draft.text, onValueChange = { value ->
                        val next = draft.typed(value)
                        store(next)
                        draft = next
                    }, modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp)
                        .onFocusChanged { focus ->
                            val next = draft.focus(focus.isFocused, defaultText)
                            store(next)
                            draft = next
                        }
                        .semantics { contentDescription = context.getString(R.string.instructions_label) },
                        textStyle = fieldStyle.copy(lineHeight = 24.sp), cursorBrush = SolidColor(ink),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.None),
                        decorationBox = { field ->
                            Box { if (draft.text.isEmpty()) Label(defaultText, muted = true); field() }
                        })
                }
                // The counter only near the limit; Restore default whenever the text differs from
                // it (and is not blank), so the way back is always reachable.
                val customised = draft.text.isNotBlank() && draft.text != defaultText
                if (draft.text.length >= 900 || customised) {
                    Row(Modifier.fillMaxWidth().padding(top = UiSpacing.titleToDescription),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (draft.text.length >= 900) {
                            Label("${draft.text.length} / ${AiCleanupSettings.MAX_INSTRUCTIONS}", muted = true, size = 13,
                                mod = Modifier.weight(1f))
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                        if (customised) {
                            Action(stringResource(R.string.instructions_reset)) {
                                draft = draft.copy(text = defaultText)
                                store(draft)
                            }
                        }
                    }
                }
            }
            Rule()
            Entry(stringResource(R.string.provider_title),
                note = host ?: stringResource(R.string.provider_not_set_up),
                noteLines = Int.MAX_VALUE, action = openProvider)
        }
        val target = confirmTarget
        if (target != null) ProviderConfirmDialog(
            title = stringResource(R.string.provider_confirm_instructions_title),
            text = stringResource(R.string.provider_confirm_instructions_text,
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
