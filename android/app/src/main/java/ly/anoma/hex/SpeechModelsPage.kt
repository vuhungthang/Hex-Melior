package ly.anoma.hex

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ly.anoma.hex.speech.*

/** The saved speech model, recomputed whenever a download installs, verifies or is deleted, or the
 * preference revision moves, so Settings and Home never keep a stale resolved choice. */
@Composable
internal fun selectedSpeechModel(speech: SpeechPreferences, revision: Int = 0): SpeechId {
    val nanoState = ModelStore.nano.state.collectAsState().value
    val smallState = ModelStore.small.state.collectAsState().value
    val englishState = ModelStore.english.state.collectAsState().value
    val nanoInstalls = ModelStore.nano.installTicks.collectAsState().value
    val smallInstalls = ModelStore.small.installTicks.collectAsState().value
    val englishInstalls = ModelStore.english.installTicks.collectAsState().value
    return remember(revision, nanoState, smallState, englishState,
        nanoInstalls, smallInstalls, englishInstalls) { speech.selectedModel }
}

/** What each model is good for, in a few words; the facts line below adds size and language count. */
internal fun modelSummaryRes(model: SpeechId): Int = when (model) {
    SpeechId.Nano -> R.string.models_summary_nano
    SpeechId.Small -> R.string.models_summary_small
    SpeechId.English -> R.string.models_summary_english
    SpeechId.Tiny -> R.string.models_summary_tiny
}

@Composable
private fun rememberVerified(model: SpeechId, state: ModelStore.State): Boolean {
    val context = LocalContext.current
    val store = requireNotNull(model.store)
    var verified by remember(model, state) { mutableStateOf(false) }
    LaunchedEffect(model, state) {
        verified = if (state == ModelStore.State.Ready) {
            withContext(Dispatchers.IO) { store.verified(context) != null }
        } else false
        if (state == ModelStore.State.Ready && !verified && store.installed(context) == null) store.refresh(context)
    }
    return verified
}

/** Verified readiness of every speech model, observed for Settings and the shared model plan. */
@Composable internal fun speechModelReadiness(): (SpeechId) -> Boolean {
    val nanoState = ModelStore.nano.state.collectAsState().value
    val smallState = ModelStore.small.state.collectAsState().value
    val englishState = ModelStore.english.state.collectAsState().value
    val nanoVerified = rememberVerified(SpeechId.Nano, nanoState)
    val smallVerified = rememberVerified(SpeechId.Small, smallState)
    val englishVerified = rememberVerified(SpeechId.English, englishState)
    return remember(nanoState, smallState, englishState, nanoVerified, smallVerified, englishVerified) {
        { model -> when (model) {
            SpeechId.Nano -> modelReady(model, nanoState, nanoVerified)
            SpeechId.Small -> modelReady(model, smallState, smallVerified)
            SpeechId.English -> modelReady(model, englishState, englishVerified)
            SpeechId.Tiny -> true
        } }
    }
}

/** The speech models as plain rows: a short summary of what each is good for, its size and
 * languages, the model that will really handle the next dictation marked, and tapping a
 * downloaded model's row selects it. Delete download is a small secondary action. */
@Composable
internal fun SpeechModelsPage(speech: SpeechPreferences, selected: SpeechId) {
    val context = LocalContext.current
    var deleting by remember { mutableStateOf<SpeechId?>(null) }
    val nanoState = ModelStore.nano.state.collectAsState().value
    val smallState = ModelStore.small.state.collectAsState().value
    val englishState = ModelStore.english.state.collectAsState().value
    val nanoVerified = rememberVerified(SpeechId.Nano, nanoState)
    val smallVerified = rememberVerified(SpeechId.Small, smallState)
    val englishVerified = rememberVerified(SpeechId.English, englishState)
    fun stateOf(model: SpeechId): ModelStore.State = when (model) {
        SpeechId.Nano -> nanoState
        SpeechId.Small -> smallState
        SpeechId.English -> englishState
        SpeechId.Tiny -> ModelStore.State.Ready
    }
    fun verifiedOf(model: SpeechId): Boolean = when (model) {
        SpeechId.Nano -> nanoVerified
        SpeechId.Small -> smallVerified
        SpeechId.English -> englishVerified
        SpeechId.Tiny -> true
    }
    val ready: (SpeechId) -> Boolean = { model -> modelReady(model, stateOf(model), verifiedOf(model)) }
    val chosen = speech.chosenLanguages
    val translate = speech.translation && speech.translatable
    val inUse = speechModelPlan(selected, chosen, translate, ready).inUse
    val recommendNano = nanoRecommended(chosen, translate)
    if (inUse == SpeechId.Tiny) {
        ModelRowLine("Whisper Tiny", stringResource(R.string.models_summary_tiny))
    }
    SpeechId.downloads.forEachIndexed { index, model ->
        val store = requireNotNull(model.store)
        val state = stateOf(model)
        val verified = verifiedOf(model)
        val kind = modelRowKind(model, state, verified, selected, inUse = inUse, recommendNano = recommendNano)
        val selectable = state == ModelStore.State.Ready && verified && model != selected
        val summary = stringResource(modelSummaryRes(model))
        val facts = when (model) {
            SpeechId.Nano -> "${store.megabytes} MB \u00b7 " +
                stringResource(R.string.models_languages_count, model.dictationLanguages().size)
            else -> "${store.megabytes} MB"
        }
        val trailing = when (kind) {
            ModelRowKind.InUse -> "\u2713 " + stringResource(R.string.models_active)
            ModelRowKind.Selected -> stringResource(R.string.models_selected)
            ModelRowKind.Recommended -> stringResource(R.string.models_recommended)
            else -> null
        }
        val chevron = trailing == null && selectable
        // With a 48 dp action last (Download, Retry, Delete, Cancel), its centring spare counts toward
        // the space below, so the section bottom is 6 dp; the touch target stays 48 dp.
        val actionLast = modelAction(state) != null || state == ModelStore.State.Ready ||
            state is ModelStore.State.Loading || state == ModelStore.State.WaitingForWifi
        Column(Modifier.fillMaxWidth().clickable(enabled = selectable, role = Role.Button) {
            if (store.installed(context) != null) {
                speech.selectModel(model)
                SpeechModel.releaseSoon()
            } else store.refresh(context)
        }.padding(top = UiSpacing.rowTop, bottom = if (actionLast) 6.dp else UiSpacing.rowVertical)) {
            AdaptiveModelHeader(model.title, summary, facts, trailing, chevron)
            val currentState = state
            val statusLine = when {
                currentState == ModelStore.State.Ready && !verified -> stringResource(R.string.models_check)
                currentState is ModelStore.State.Loading -> stringResource(R.string.model_loading, currentState.percent)
                currentState is ModelStore.State.Retry -> modelStatus(currentState)
                currentState == ModelStore.State.WaitingForWifi -> modelStatus(currentState)
                else -> null
            }
            if (statusLine != null) {
                Label(statusLine, size = 13, lines = Int.MAX_VALUE, mod = Modifier.padding(top = UiSpacing.titleToDescription))
            }
            (state as? ModelStore.State.Loading)?.let {
                LinearProgressIndicator(progress = { it.percent / 100f },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            }
            modelAction(state)?.let { label ->
                Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                    Action(stringResource(label)) {
                        speech.downloadAsked(model)
                        if (state == ModelStore.State.WaitingForWifi) store.useMobileData(context) else store.download(context)
                    }
                }
            }
            if (state == ModelStore.State.Ready) {
                SmallMutedAction(stringResource(R.string.fast_english_delete)) { deleting = model }
            } else if (state != ModelStore.State.Available) {
                SmallMutedAction(stringResource(R.string.models_cancel_download)) { store.cancel(context) }
            }
        }
        if (index < SpeechId.downloads.lastIndex) Rule()
    }
    deleting?.let { model ->
        val dismiss = { deleting = null }
        val activeModel = speech.selectedModel == model
        HexDialog(model.title,
            stringResource(if (activeModel) R.string.models_delete_active else R.string.models_delete_inactive, model.title),
            stringResource(R.string.models_delete_confirm), stringResource(R.string.home_cancel),
            onConfirm = {
                val active = speech.selectedModel == model
                model.store?.delete(context)
                if (active) {
                    speech.selectModel(speech.selectedModel)
                    SpeechModel.releaseSoon()
                }
                dismiss()
            }, onDismiss = dismiss)
    }
}

/** The model's name, what it is good for and its facts, with the trailing state ("In use", "Selected",
 * "Recommended") or chevron beside the name only when the available width really fits both; otherwise
 * the state moves beneath the name so it never squeezes or cuts it off. */
@Composable
private fun AdaptiveModelHeader(title: String, summary: String, facts: String?, trailing: String?, chevron: Boolean) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val gapPx = with(density) { 10.dp.toPx() }
    val titleStyle = labelStyle(16, FontWeight.SemiBold)
    val trailingStyle = labelStyle(14, FontWeight.SemiBold)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val available = constraints.maxWidth.toFloat()
        val titlePx = measurer.measure(title, titleStyle, softWrap = false, maxLines = 1).size.width.toFloat()
        val trailingPx = trailing?.let {
            measurer.measure(it, trailingStyle, softWrap = false, maxLines = 1).size.width.toFloat()
        } ?: 0f
        val sideBySide = trailing != null && fitsOnOneLine(available, gapPx, titlePx, trailingPx)
        val details: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.titleToDescription)) {
                Label(summary, size = 13, muted = true, lines = Int.MAX_VALUE)
                if (facts != null) Label(facts, size = 13, muted = true, lines = Int.MAX_VALUE)
            }
        }
        when {
            sideBySide -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiSpacing.titleToDescription)) {
                    Label(title, weight = FontWeight.SemiBold, lines = Int.MAX_VALUE)
                    details()
                }
                Label(trailing!!, weight = FontWeight.SemiBold, size = 14, lines = Int.MAX_VALUE)
            }
            trailing != null -> Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.titleToDescription)) {
                Label(title, weight = FontWeight.SemiBold, lines = Int.MAX_VALUE)
                Label(trailing, weight = FontWeight.SemiBold, size = 14, lines = Int.MAX_VALUE)
                details()
            }
            chevron -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiSpacing.titleToDescription)) {
                    Label(title, weight = FontWeight.SemiBold, lines = Int.MAX_VALUE)
                    details()
                }
                Label("\u203a", muted = true, size = 22)
            }
            else -> Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.titleToDescription)) {
                Label(title, weight = FontWeight.SemiBold, lines = Int.MAX_VALUE)
                details()
            }
        }
    }
}

@Composable private fun ModelRowLine(title: String, summary: String) {
    Column(Modifier.fillMaxWidth().padding(top = UiSpacing.rowTop, bottom = UiSpacing.rowVertical)) {
        AdaptiveModelHeader(title, summary, facts = null,
            trailing = "\u2713 " + stringResource(R.string.models_active), chevron = false)
    }
}

/** A small secondary action (Delete download, Cancel): quiet small type, still a 48dp touch target. */
@Composable private fun SmallMutedAction(text: String, action: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .clickable(role = Role.Button, onClick = action)
        .padding(vertical = 4.dp), contentAlignment = Alignment.CenterStart) {
        Text(text, color = colorResource(R.color.quiet), fontSize = 13.sp)
    }
}
