package ly.anoma.hex

import android.content.Context
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ly.anoma.hex.language.LanguagePackInfo
import ly.anoma.hex.language.LanguagePackOffer
import ly.anoma.hex.language.LanguagePackStore
import ly.anoma.hex.language.LanguagePacks
import ly.anoma.hex.language.PackCapabilities
import ly.anoma.hex.language.PackDebug
import ly.anoma.hex.language.PackError
import ly.anoma.hex.language.PackResult
import ly.anoma.hex.language.PackState
import ly.anoma.hex.language.matches
import ly.anoma.hex.language.removePack
import ly.anoma.hex.speech.DictationLanguage as SpeechDictationLanguage
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.speech.localizedLanguageName

/** What one pack row's controls should show. With no valid address `downloadable` is false, so there is
 * never a dead Download button: the row says "Not available yet" instead. */
internal data class LanguagePackControls(
    val showProgress: Boolean,
    val showDownload: Boolean,
    val showCancel: Boolean,
    val showRemove: Boolean,
    val showNotAvailable: Boolean,
    val showUseMobileData: Boolean = false,
)

internal fun languagePackControls(state: PackState, downloadable: Boolean, installed: Boolean): LanguagePackControls =
    when (state) {
        is PackState.Downloading -> LanguagePackControls(showProgress = true, showDownload = false,
            showCancel = true, showRemove = false, showNotAvailable = false)
        PackState.Installing -> LanguagePackControls(showProgress = true, showDownload = false,
            showCancel = true, showRemove = false, showNotAvailable = false)
        PackState.WaitingForWifi -> LanguagePackControls(showProgress = false, showDownload = false,
            showCancel = true, showRemove = false, showNotAvailable = false, showUseMobileData = true)
        PackState.Installed -> LanguagePackControls(showProgress = false, showDownload = false,
            showCancel = false, showRemove = true, showNotAvailable = false)
        is PackState.Failed -> LanguagePackControls(showProgress = false, showDownload = downloadable,
            showCancel = false, showRemove = installed, showNotAvailable = false)
        PackState.Available -> LanguagePackControls(showProgress = false, showDownload = downloadable,
            showCancel = false, showRemove = false, showNotAvailable = !downloadable)
    }

/** The row's right-hand state or action: a quiet "Not available yet", Download, Use mobile data, a download
 * or install state, or nothing for an error with no other state. */
internal sealed interface LanguagePackTrailing {
    data class State(val res: Int, val arg: Int? = null, val quiet: Boolean = false) : LanguagePackTrailing
    data object Download : LanguagePackTrailing
    data object UseMobileData : LanguagePackTrailing
    data object None : LanguagePackTrailing
}

internal fun languagePackTrailing(state: PackState, downloadable: Boolean, installed: Boolean): LanguagePackTrailing =
    when (state) {
        PackState.Available -> if (downloadable) LanguagePackTrailing.Download
            else LanguagePackTrailing.State(R.string.language_packs_not_available, quiet = true)
        is PackState.Downloading -> LanguagePackTrailing.State(R.string.model_loading, state.percent)
        PackState.WaitingForWifi -> LanguagePackTrailing.UseMobileData
        PackState.Installing -> LanguagePackTrailing.State(R.string.language_packs_installing)
        PackState.Installed -> LanguagePackTrailing.State(R.string.language_packs_installed)
        is PackState.Failed -> when {
            downloadable -> LanguagePackTrailing.Download
            installed -> LanguagePackTrailing.State(R.string.language_packs_installed)
            else -> LanguagePackTrailing.None
        }
    }

/** True for a language that already has a built-in keyboard layout/model; those are never listed as
 * downloadable packs. Polish has built-in dictation but no built-in typing layout, so its pack is listed. */
internal fun isBuiltInLanguage(languageTag: String): Boolean =
    Spoken.matching(languageTag) != null ||
        SpeechDictationLanguage.matching(languageTag)?.layout != null

/** Packs the page may show: never built-in languages, and matched against [query] using the localized,
 * English and native names ignoring case and accents. */
internal fun languagePacksForPage(infos: List<LanguagePackInfo>, query: String,
                                  localizedNames: Map<String, String> = emptyMap()): List<LanguagePackInfo> =
    infos.filter { !isBuiltInLanguage(it.languageTag) && it.matches(query, localizedNames[it.id].orEmpty()) }

internal fun languagePackMegabytes(sizeBytes: Long): Int = ((sizeBytes + 500_000L) / 1_000_000L).toInt()

/** The size label uses a non-breaking space so "3 MB" never splits between number and unit in any locale. */
internal fun languagePackSizeLabel(sizeBytes: Long): String = "${languagePackMegabytes(sizeBytes)}\u00A0MB"

/** Offers shown for a pack: only what the download adds. Dictation already works for built-in languages and
 * is never a pack offer. */
internal fun packOffers(capabilities: PackCapabilities): List<LanguagePackOffer> = buildList {
    if (capabilities.layout || capabilities.longPress || capabilities.suggestions ||
        capabilities.correction || capabilities.capitals) add(LanguagePackOffer.Typing)
    if (capabilities.suggestions) add(LanguagePackOffer.Suggestions)
}

internal fun languagePackOfferRes(offer: LanguagePackOffer): Int = when (offer) {
    LanguagePackOffer.Typing -> R.string.language_packs_offer_typing
    LanguagePackOffer.Suggestions -> R.string.language_packs_offer_suggestions
}

internal fun languagePackErrorRes(error: PackError): Int = when (error) {
    PackError.Network -> R.string.model_no_connection
    PackError.Space -> R.string.model_no_space
    PackError.Server -> R.string.model_stopped
    PackError.Unavailable -> R.string.language_packs_try_later
    PackError.AppTooOld -> R.string.language_packs_needs_newer
    PackError.Storage -> R.string.language_packs_couldnt_save
    PackError.Checksum, PackError.Archive, PackError.Manifest, PackError.Layout, PackError.Model ->
        R.string.language_packs_damaged
    PackError.NoDownloadAddress, PackError.UnsupportedHost, PackError.Disabled, PackError.NotInstalled,
    PackError.Unknown -> R.string.language_packs_not_available
}

@Composable
internal fun LanguagePacksPage(revision: Int = 0, onOpenCredits: (LanguagePackInfo) -> Unit = {}) {
    val context = LocalContext.current
    val store = remember(context) { LanguagePacks.of(context) }
    var query by rememberSaveable { mutableStateOf("") }
    var removalError by remember { mutableStateOf<Int?>(null) }
    val ink = colorResource(R.color.ink)
    val searchLabel = stringResource(R.string.language_packs_search)

    // Debug builds only: pick up a zip the tester placed in the app-private inbox. Release's PackDebug is
    // a no-op; nothing here starts a network download or installs on its own.
    LaunchedEffect(Unit) { PackDebug.installInbox(context) }

    val localizedNames = remember(context, revision) {
        store.list().associate { it.id to localizedLanguageName(context, it.languageTag).ifBlank { it.name } }
    }
    val packs = remember(revision, query, localizedNames) {
        languagePacksForPage(store.list(), query, localizedNames)
    }

    Column(Modifier.fillMaxSize()) {
        // The search field is visibly editable, outlined like the Instructions box, and stays above the list.
        Box(Modifier.fillMaxWidth().padding(top = UiSpacing.rowTop)
            .border(1.dp, colorResource(R.color.rule), RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 12.dp)) {
            BasicTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp)
                    .semantics { contentDescription = searchLabel },
                singleLine = true,
                textStyle = TextStyle(color = ink, fontFamily = inter, fontSize = 16.sp),
                cursorBrush = SolidColor(ink),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                decorationBox = { field ->
                    Box {
                        if (query.isEmpty()) Label(searchLabel, muted = true)
                        field()
                    }
                },
            )
        }
        Spacer(Modifier.height(UiSpacing.rowVertical))
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (packs.isEmpty()) {
                Label(stringResource(R.string.language_packs_no_match), muted = true, size = 13, lines = Int.MAX_VALUE,
                    mod = Modifier.padding(top = UiSpacing.rowTop))
            } else {
                Card {
                    LazyColumn(Modifier.fillMaxWidth().fillMaxHeight()) {
                        itemsIndexed(packs, key = { _, info -> info.id }) { index, info ->
                            if (index != 0) Rule()
                            LanguagePackRowWithState(info, store, onOpenCredits) { removalError = it }
                        }
                        if (query.isEmpty()) {
                            item(key = "language_packs_more") {
                                Label(stringResource(R.string.language_packs_more), muted = true, size = 13,
                                    lines = Int.MAX_VALUE,
                                    mod = Modifier.fillMaxWidth()
                                        .padding(top = UiSpacing.rowTop, bottom = UiSpacing.rowVertical))
                            }
                        }
                    }
                }
            }
        }
        removalError?.let { res ->
            Label(stringResource(res), muted = true, size = 13, lines = Int.MAX_VALUE,
                mod = Modifier.padding(top = UiSpacing.rowTop)
                    .semantics { liveRegion = LiveRegionMode.Assertive })
        }
        Label(stringResource(R.string.language_packs_privacy), muted = true, size = 13, lines = Int.MAX_VALUE,
            mod = Modifier.padding(top = UiSpacing.groupGap, bottom = UiSpacing.rowVertical))
    }
}

/** Collects only this row's state so a progress update never rebuilds the other rows. The stable language
 * ID key preserves row-local UI state across list updates. */
@Composable
private fun LanguagePackRowWithState(info: LanguagePackInfo, store: LanguagePackStore,
                                     onOpenCredits: (LanguagePackInfo) -> Unit,
                                     onRemovalFailure: (Int?) -> Unit) {
    val state by remember(info.id) { store.stateFlow(info.id) }.collectAsState()
    val row = remember(info, state) { info.copy(state = state) }
    LanguagePackRow(row, store, onOpenCredits, onRemovalFailure)
}

@Composable
private fun LanguagePackRow(info: LanguagePackInfo, store: LanguagePackStore,
                            onOpenCredits: (LanguagePackInfo) -> Unit,
                            onRemovalFailure: (Int?) -> Unit) {
    val context = LocalContext.current
    val controls = languagePackControls(info.state, info.downloadable, info.installed)
    val installedNow = info.installed || info.state == PackState.Installed
    val offers = packOffers(info.capabilities)
    val parts = ArrayList<String>(offers.size + 1)
    for (offer in offers) parts.add(stringResource(languagePackOfferRes(offer)))
    parts.add(languagePackSizeLabel(info.sizeBytes))
    val detailsLine = parts.joinToString(" · ")
    val trailing = languagePackTrailing(info.state, info.downloadable, info.installed)
    val trailingText = when (trailing) {
        is LanguagePackTrailing.State -> trailing.arg?.let { stringResource(trailing.res, it) }
            ?: stringResource(trailing.res)
        LanguagePackTrailing.Download -> stringResource(R.string.model_download)
        LanguagePackTrailing.UseMobileData -> stringResource(R.string.model_use_mobile_data)
        LanguagePackTrailing.None -> null
    }
    val local = localizedLanguageName(context, info.languageTag).ifBlank { info.name }
    val downloadDescription = stringResource(R.string.language_packs_download_for, local)
    val mobileDataDescription = stringResource(R.string.language_packs_mobile_data_for, local)
    val cancelDescription = stringResource(R.string.language_packs_cancel_for, local)
    val removeDescription = stringResource(R.string.language_packs_remove_for, local)
    val installingDescription = stringResource(R.string.language_packs_installing_for, local)
    val progressDescription = stringResource(R.string.language_packs_progress_for, local,
        (info.state as? PackState.Downloading)?.percent ?: 0)
    val quietActions = ArrayList<QuietPackAction>()
    if (installedNow) {
        quietActions += QuietPackAction(stringResource(R.string.language_packs_credits),
            stringResource(R.string.language_packs_credits_for, local)) { onOpenCredits(info) }
    }
    if (controls.showCancel) {
        quietActions += QuietPackAction(stringResource(R.string.home_cancel), cancelDescription) {
            store.cancel(info.id); Unit
        }
    }
    if (controls.showRemove) {
        quietActions += QuietPackAction(stringResource(R.string.language_packs_remove), removeDescription) {
            val result = removePack(store, info.id)
            onRemovalFailure(if (result is PackResult.Refused) R.string.language_packs_couldnt_remove else null)
        }
    }
    val quietAction = quietActions.isNotEmpty()
    val trailingAction: (() -> Unit)? = when (trailing) {
        LanguagePackTrailing.Download -> if (controls.showDownload) ({ store.install(info.id); Unit }) else null
        LanguagePackTrailing.UseMobileData -> if (controls.showUseMobileData) ({ store.useMobileData(info.id); Unit }) else null
        else -> null
    }
    val actionDescription = if (trailing == LanguagePackTrailing.UseMobileData) mobileDataDescription else downloadDescription

    Column(Modifier.fillMaxWidth().padding(top = UiSpacing.rowTop,
        bottom = if (quietAction) 6.dp else UiSpacing.rowVertical)) {
        AdaptivePackHeader(
            local = local,
            native = info.nativeName,
            details = detailsLine,
            trailingText = trailingText,
            trailingQuiet = (trailing as? LanguagePackTrailing.State)?.quiet == true,
            trailingAction = trailingAction,
            actionDescription = actionDescription,
        )
        when (val state = info.state) {
            is PackState.Downloading -> LinearProgressIndicator(
                progress = { state.percent / 100f },
                modifier = Modifier.fillMaxWidth().padding(top = UiSpacing.titleToDescription)
                    .semantics {
                        contentDescription = progressDescription
                        liveRegion = LiveRegionMode.Polite
                    })
            PackState.Installing -> LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().padding(top = UiSpacing.titleToDescription)
                    .semantics {
                        contentDescription = installingDescription
                        liveRegion = LiveRegionMode.Polite
                    })
            PackState.WaitingForWifi -> Label(stringResource(R.string.model_waiting_wifi), size = 13,
                lines = Int.MAX_VALUE,
                mod = Modifier.padding(top = UiSpacing.titleToDescription)
                    .semantics { liveRegion = LiveRegionMode.Polite })
            is PackState.Failed -> Label(stringResource(languagePackErrorRes(state.reason)), muted = true,
                size = 13, lines = Int.MAX_VALUE,
                mod = Modifier.padding(top = UiSpacing.titleToDescription)
                    .semantics { liveRegion = LiveRegionMode.Assertive })
            PackState.Installed, PackState.Available -> Unit
        }
        if (quietActions.size == 1) {
            val action = quietActions[0]
            PackQuietAction(action.text, action.description, onClick = action.onClick)
        } else if (quietActions.size > 1) {
            PackQuietActions(quietActions)
        }
    }
}

/** Language name and details on the left, state/action on the right when both really fit; at large fonts
 * the right part moves below instead of squeezing the name. */
@Composable
private fun AdaptivePackHeader(
    local: String,
    native: String,
    details: String,
    trailingText: String?,
    trailingQuiet: Boolean,
    trailingAction: (() -> Unit)?,
    actionDescription: String,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val gapPx = with(density) { 10.dp.toPx() }
    val titleStyle = labelStyle(16, FontWeight.Medium)
    val stateStyle = labelStyle(14, if (trailingQuiet) FontWeight.Normal else FontWeight.SemiBold)
    val actionStyle = labelStyle(15, FontWeight.Medium)
    val inline = if (!local.equals(native, ignoreCase = true)) "$local ($native)" else local
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val available = constraints.maxWidth.toFloat()
        val trailingStyle = if (trailingAction != null) actionStyle else stateStyle
        val trailingWidth = trailingText?.let {
            measurer.measure(it, trailingStyle, softWrap = false, maxLines = 1).size.width.toFloat()
        } ?: 0f
        val inlineWidth = measurer.measure(inline, titleStyle, softWrap = false, maxLines = 1).size.width.toFloat()
        val candidateSideBySide = trailingText != null &&
            fitsOnOneLine(available, gapPx, inlineWidth, trailingWidth)
        // At large fonts, move the action below when keeping it beside the offer line would make the
        // offer line need three lines.
        val detailsLines = if (candidateSideBySide) {
            val sideWidth = (available - trailingWidth - gapPx).toInt().coerceAtLeast(1)
            measurer.measure(details, labelStyle(13, FontWeight.Normal), softWrap = true,
                maxLines = Int.MAX_VALUE, constraints = Constraints(maxWidth = sideWidth)).lineCount
        } else 0
        val sideBySide = candidateSideBySide && detailsLines <= 2
        val titleAvailable = if (sideBySide) available - trailingWidth - gapPx else available
        val names = languageNameLines(local, native, fitsOnOneLine(titleAvailable, 0f, inlineWidth))
        val body: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.titleToDescription)) {
                names.forEachIndexed { index, name ->
                    if (index == 0) Label(name, weight = FontWeight.Medium, lines = Int.MAX_VALUE)
                    else Label(name, muted = true, size = 14, lines = Int.MAX_VALUE)
                }
                Label(details, muted = true, size = 13, lines = Int.MAX_VALUE)
            }
        }
        if (sideBySide) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) { body() }
                TrailingView(trailingText!!, trailingQuiet, trailingAction, actionDescription)
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.titleToDescription)) {
                body()
                if (trailingText != null) TrailingView(trailingText, trailingQuiet, trailingAction, actionDescription)
            }
        }
    }
}

@Composable
private fun TrailingView(text: String, quiet: Boolean, action: (() -> Unit)?, description: String) {
    if (action != null) {
        Box(Modifier.heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = action)
            .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
            Label(text, weight = FontWeight.Medium, size = 15, lines = Int.MAX_VALUE)
        }
    } else {
        Label(text, weight = if (quiet) FontWeight.Normal else FontWeight.SemiBold, size = 14,
            muted = quiet, lines = Int.MAX_VALUE)
    }
}

private data class QuietPackAction(val text: String, val description: String, val onClick: () -> Unit)

@Composable
private fun PackQuietAction(text: String, description: String, fillWidth: Boolean = true, onClick: () -> Unit) {
    Box((if (fillWidth) Modifier.fillMaxWidth() else Modifier.widthIn(min = 48.dp))
        .heightIn(min = 48.dp)
        .clickable(role = Role.Button, onClick = onClick)
        .padding(vertical = 4.dp)
        .semantics { contentDescription = description }, contentAlignment = Alignment.CenterStart) {
        Label(text, muted = true, size = 13, lines = Int.MAX_VALUE)
    }
}

/** Quiet row actions share one line with even spacing and 48 dp touch targets; they wrap onto separate
 * lines only when the measured labels do not fit the available width. */
@Composable
private fun PackQuietActions(actions: List<QuietPackAction>) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = labelStyle(13, FontWeight.Normal)
    val minTarget = with(density) { 48.dp.toPx() }
    val gapPx = with(density) { 24.dp.toPx() }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val available = constraints.maxWidth.toFloat()
        val widths = actions.map {
            measurer.measure(it.text, style, softWrap = false, maxLines = 1).size.width.toFloat()
                .coerceAtLeast(minTarget)
        }
        val fits = widths.sum() + gapPx * (actions.size - 1) <= available
        if (fits) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                for (action in actions)
                    PackQuietAction(action.text, action.description, fillWidth = false, onClick = action.onClick)
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (action in actions)
                    PackQuietAction(action.text, action.description, fillWidth = false, onClick = action.onClick)
            }
        }
    }
}
