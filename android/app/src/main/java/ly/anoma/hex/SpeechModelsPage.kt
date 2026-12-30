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
    val tinyAsrInstalls = TinyAsrModels.installTicks.collectAsState().value
    return remember(revision, nanoState, smallState, englishState,
        nanoInstalls, smallInstalls, englishInstalls, tinyAsrInstalls) { speech.selectedModel }
}

/** What each model is good for, in a few words; the facts line below adds size and language count. */
internal fun modelSummaryRes(model: SpeechId): Int = when (model) {
    SpeechId.Nano -> R.string.models_summary_nano
    SpeechId.Small -> R.string.models_summary_small
    SpeechId.English -> R.string.models_summary_english
    SpeechId.TinyAsr -> R.string.models_summary_tinyasr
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

/** Verified readiness of every speech model, observed for Settings and the shared model plan.
 * TinyASR's verified means the packs its chosen languages need (and the shared VAD) are
 * downloaded, gunzipped and hash-verified; until then the plan falls back to Whisper. */
@Composable internal fun speechModelReadiness(): (SpeechId) -> Boolean {
    val context = LocalContext.current
    val nanoState = ModelStore.nano.state.collectAsState().value
    val smallState = ModelStore.small.state.collectAsState().value
    val englishState = ModelStore.english.state.collectAsState().value
    val nanoVerified = rememberVerified(SpeechId.Nano, nanoState)
    val smallVerified = rememberVerified(SpeechId.Small, smallState)
    val englishVerified = rememberVerified(SpeechId.English, englishState)
    val chosen = SpeechPreferences(context).chosenLanguages
    val tinyAsrTicks = TinyAsrModels.installTicks.collectAsState().value
    var tinyAsrVerified by remember(chosen, tinyAsrTicks) { mutableStateOf(false) }
    LaunchedEffect(chosen, tinyAsrTicks) {
        tinyAsrVerified = withContext(Dispatchers.IO) { TinyAsrModels.readyFor(context, chosen) }
    }
    return remember(nanoState, smallState, englishState, nanoVerified, smallVerified, englishVerified, tinyAsrVerified) {
        { model -> when (model) {
            SpeechId.Nano -> modelReady(model, nanoState, nanoVerified)
            SpeechId.Small -> modelReady(model, smallState, smallVerified)
            SpeechId.English -> modelReady(model, englishState, englishVerified)
            SpeechId.TinyAsr -> modelReady(model, ModelStore.State.Ready, tinyAsrVerified)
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
    val chosenEarly = speech.chosenLanguages
    val tinyAsrTicks = TinyAsrModels.installTicks.collectAsState().value
    var tinyAsrVerified by remember(chosenEarly, tinyAsrTicks) { mutableStateOf(false) }
    LaunchedEffect(chosenEarly, tinyAsrTicks) {
        tinyAsrVerified = withContext(Dispatchers.IO) { TinyAsrModels.readyFor(context, chosenEarly) }
    }
    fun stateOf(model: SpeechId): ModelStore.State = when (model) {
        SpeechId.Nano -> nanoState
        SpeechId.Small -> smallState
        SpeechId.English -> englishState
        SpeechId.TinyAsr -> ModelStore.State.Ready
        SpeechId.Tiny -> ModelStore.State.Ready
    }
    fun verifiedOf(model: SpeechId): Boolean = when (model) {
        SpeechId.Nano -> nanoVerified
        SpeechId.Small -> smallVerified
        SpeechId.English -> englishVerified
        SpeechId.TinyAsr -> tinyAsrVerified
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
    TinyAsrSection(speech, selected, inUse, chosen, translate)
    Rule()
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

/** A TinyASR pack's name: the languages Hex offers in it, in the phone's own names for them. */
private fun tinyAsrPackTitle(context: android.content.Context, pack: TinyAsrPack): String =
    DictationLanguage.available.filter(pack::serves).joinToString(" \u00b7 ") { localizedLanguageName(context, it) }

/** Telegram TinyASR on the Speech model page: the default engine (selected until hand-picked
 * otherwise), its shared components, then one row per pack — the packs the chosen languages
 * need first. Downloads are the person's tap, pinned and verified like every other model here;
 * until a pack lands, dictation falls back to Whisper, as the Settings note says. */
@Composable
private fun TinyAsrSection(speech: SpeechPreferences, selected: SpeechId, inUse: SpeechId,
                           chosen: List<DictationLanguage>, translate: Boolean) {
    val context = LocalContext.current
    var deletingPack by remember { mutableStateOf<TinyAsrPack?>(null) }
    var deletingComponents by remember { mutableStateOf(false) }
    val trailing = when {
        inUse == SpeechId.TinyAsr -> "\u2713 " + stringResource(R.string.models_active)
        selected == SpeechId.TinyAsr -> stringResource(R.string.models_selected)
        !translate && TinyAsrPack.coversAll(chosen) -> stringResource(R.string.models_recommended)
        else -> null
    }
    Column(Modifier.fillMaxWidth().padding(top = UiSpacing.rowTop, bottom = UiSpacing.rowVertical)) {
        AdaptiveModelHeader(SpeechId.TinyAsr.title, stringResource(R.string.models_summary_tinyasr),
            null, trailing, chevron = false)
    }
    // The shared components every pack needs: Silero VAD and tinylid.
    val vadState = TinyAsrComponents.vad.state.collectAsState().value
    val lidState = TinyAsrComponents.lid.state.collectAsState().value
    val tinyAsrTicks = TinyAsrModels.installTicks.collectAsState().value
    var componentsReady by remember(tinyAsrTicks) { mutableStateOf(false) }
    LaunchedEffect(tinyAsrTicks) {
        componentsReady = withContext(Dispatchers.IO) {
            TinyAsrModels.ensureVad(context) != null && TinyAsrModels.ensureLid(context) != null
        }
    }
    val componentsFacts = "${TinyAsrComponents.vad.megabytes + TinyAsrComponents.lid.megabytes} MB"
    Column(Modifier.fillMaxWidth().padding(top = UiSpacing.rowTop, bottom = UiSpacing.rowVertical)) {
        AdaptiveModelHeader(stringResource(R.string.models_tinyasr_components),
            stringResource(R.string.models_tinyasr_components_detail), componentsFacts, null, chevron = false)
        val loading = listOfNotNull(vadState as? ModelStore.State.Loading, lidState as? ModelStore.State.Loading)
            .maxOfOrNull { it.percent }
        val statusLine = when {
            loading != null -> stringResource(R.string.model_loading, loading)
            vadState is ModelStore.State.Retry -> modelStatus(vadState)
            lidState is ModelStore.State.Retry -> modelStatus(lidState)
            vadState == ModelStore.State.WaitingForWifi || lidState == ModelStore.State.WaitingForWifi ->
                stringResource(R.string.model_use_mobile_data)
            !componentsReady && (vadState == ModelStore.State.Ready || lidState == ModelStore.State.Ready) ->
                stringResource(R.string.models_check)
            else -> null
        }
        if (statusLine != null) {
            Label(statusLine, size = 13, lines = Int.MAX_VALUE, mod = Modifier.padding(top = UiSpacing.titleToDescription))
        }
        if (loading != null) {
            LinearProgressIndicator(progress = { loading / 100f },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        }
        if (componentsReady) {
            SmallMutedAction(stringResource(R.string.fast_english_delete)) { deletingComponents = true }
        } else if (loading == null) {
            val actionState = when {
                vadState is ModelStore.State.Retry -> vadState
                lidState is ModelStore.State.Retry -> lidState
                vadState == ModelStore.State.WaitingForWifi || lidState == ModelStore.State.WaitingForWifi ->
                    ModelStore.State.WaitingForWifi
                else -> ModelStore.State.Available
            }
            modelAction(actionState)?.let { label ->
                Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                    Action(stringResource(label)) {
                        speech.downloadAsked(SpeechId.TinyAsr)
                        for (store in listOf(TinyAsrComponents.vad, TinyAsrComponents.lid)) {
                            if (store.installed(context) == null) {
                                if (store.state.value == ModelStore.State.WaitingForWifi) store.useMobileData(context)
                                else store.download(context)
                            }
                        }
                    }
                }
            }
        }
    }
    Rule()
    val needed = TinyAsrPack.packsFor(chosen)
    val packs = needed + TinyAsrPack.offered.filter { it !in needed }
    packs.forEachIndexed { index, pack ->
        TinyAsrPackRow(pack, speech, selected,
            inUsePack = inUse == SpeechId.TinyAsr && TinyAsrPack.packFor(speech.spoken) == pack,
            recommended = !translate && pack == TinyAsrPack.packFor(speech.spoken),
            onDelete = { deletingPack = pack })
        if (index < packs.lastIndex) Rule()
    }
    deletingPack?.let { pack ->
        val name = tinyAsrPackTitle(context, pack)
        val active = selected == SpeechId.TinyAsr && TinyAsrPack.packFor(speech.spoken) == pack
        HexDialog(name,
            stringResource(if (active) R.string.models_delete_active else R.string.models_delete_inactive, name),
            stringResource(R.string.models_delete_confirm), stringResource(R.string.home_cancel),
            onConfirm = {
                TinyAsrModels.deletePack(context, pack)
                if (selected == SpeechId.TinyAsr) SpeechModel.releaseSoon()
                deletingPack = null
            }, onDismiss = { deletingPack = null })
    }
    if (deletingComponents) {
        val name = stringResource(R.string.models_tinyasr_components)
        HexDialog(name,
            stringResource(R.string.models_delete_inactive, name),
            stringResource(R.string.models_delete_confirm), stringResource(R.string.home_cancel),
            onConfirm = {
                TinyAsrModels.deleteComponents(context)
                if (selected == SpeechId.TinyAsr) SpeechModel.releaseSoon()
                deletingComponents = false
            }, onDismiss = { deletingComponents = false })
    }
}

/** One TinyASR pack's row, shaped like the download rows below: download state, progress and
 * the small actions, with a tap selecting TinyASR once the pack is unpacked and verified. */
@Composable
private fun TinyAsrPackRow(pack: TinyAsrPack, speech: SpeechPreferences, selected: SpeechId,
                           inUsePack: Boolean, recommended: Boolean, onDelete: () -> Unit) {
    val context = LocalContext.current
    val state = pack.store.state.collectAsState().value
    val tinyAsrTicks = TinyAsrModels.installTicks.collectAsState().value
    var unpacked by remember(pack, state, tinyAsrTicks) { mutableStateOf(false) }
    LaunchedEffect(pack, state, tinyAsrTicks) {
        unpacked = state == ModelStore.State.Ready &&
            withContext(Dispatchers.IO) { TinyAsrModels.ensurePack(context, pack) != null }
    }
    val selectable = unpacked && selected != SpeechId.TinyAsr
    val trailing = when {
        inUsePack && unpacked -> "\u2713 " + stringResource(R.string.models_active)
        selected == SpeechId.TinyAsr && unpacked -> stringResource(R.string.models_selected)
        recommended && selected == SpeechId.TinyAsr -> stringResource(R.string.models_recommended)
        else -> null
    }
    val facts = "${pack.store.megabytes} MB \u00b7 " + stringResource(R.string.models_languages_count,
        DictationLanguage.available.count(pack::serves))
    val actionLast = modelAction(state) != null || state == ModelStore.State.Ready ||
        state is ModelStore.State.Loading || state == ModelStore.State.WaitingForWifi
    Column(Modifier.fillMaxWidth().clickable(enabled = selectable, role = Role.Button) {
        speech.selectModel(SpeechId.TinyAsr)
        SpeechModel.releaseSoon()
    }.padding(top = UiSpacing.rowTop, bottom = if (actionLast) 6.dp else UiSpacing.rowVertical)) {
        AdaptiveModelHeader(tinyAsrPackTitle(context, pack), stringResource(R.string.models_summary_tinyasr),
            facts, trailing, chevron = trailing == null && selectable)
        val statusLine = when {
            state == ModelStore.State.Ready && !unpacked -> stringResource(R.string.models_check)
            state is ModelStore.State.Loading -> stringResource(R.string.model_loading, state.percent)
            state is ModelStore.State.Retry -> modelStatus(state)
            state == ModelStore.State.WaitingForWifi -> modelStatus(state)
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
                    speech.downloadAsked(SpeechId.TinyAsr)
                    if (state == ModelStore.State.WaitingForWifi) pack.store.useMobileData(context)
                    else pack.store.download(context)
                }
            }
        }
        if (state == ModelStore.State.Ready) {
            SmallMutedAction(stringResource(R.string.fast_english_delete), onDelete)
        } else if (state != ModelStore.State.Available) {
            SmallMutedAction(stringResource(R.string.models_cancel_download)) { pack.store.cancel(context) }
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
