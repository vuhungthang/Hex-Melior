package ly.anoma.hex

import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.ComposeUiFlags
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ly.anoma.hex.cleanup.AiCleanupSettings
import ly.anoma.hex.cleanup.ProviderEffective
import ly.anoma.hex.cleanup.ProviderRun
import ly.anoma.hex.cleanup.ProviderStateCache
import ly.anoma.hex.language.LanguagePacks
import ly.anoma.hex.onlinedictation.OnlineDictationSettings
import ly.anoma.hex.keyboard.HoldDelay
import ly.anoma.hex.keyboard.HoldSpace
import ly.anoma.hex.speech.*
import ly.anoma.hex.typing.TypingPreferences
import ly.anoma.hex.words.WordReplacementsPage
import ly.anoma.hex.words.WordsFilePage
import ly.anoma.hex.words.WordsRows
import ly.anoma.hex.words.WordsStore

/** Page titles wrap as tall as their text needs and are never cut off. */
internal const val PAGE_TITLE_MAX_LINES = Int.MAX_VALUE

internal enum class Page(val title: Int) {
    SettingsHome(R.string.setup_settings), Models(R.string.model_title),
    OnlineDictation(R.string.online_dictation), AiCleanup(R.string.ai_cleanup),
    ProviderInstructions(R.string.provider_title), ProviderOnline(R.string.provider_title),
    Privacy(R.string.privacy_licences_title), Policy(R.string.settings_privacy_policy),
    Licences(R.string.settings_licences), Licence(R.string.settings_licences),
    Languages(R.string.languages_title), AddLanguage(R.string.languages_add),
    PackCredits(R.string.language_packs_credits),
    SavedWords(R.string.saved_words), Replacements(R.string.words_replacements),
    WordsFile(R.string.words_file),
    // Keyboard settings: the hub and its pages (v3).
    Keyboard(R.string.settings_keyboard),
    Typing(R.string.settings_typing), Correction(R.string.settings_correction),
    PunctuationSpacing(R.string.settings_punctuation_spacing), DeleteWords(R.string.settings_delete_words),
    Feedback(R.string.settings_feedback), SoundVibration(R.string.settings_sound_vibration),
    SwipeTyping(R.string.settings_swipe), Prediction(R.string.settings_prediction_dictionaries),
    Voice(R.string.settings_voice), Appearance(R.string.settings_appearance),
    KeyboardHeight(R.string.settings_keyboard_height_title), FontSize(R.string.settings_font_size),
    ToolbarActions(R.string.settings_toolbar_actions), Emoji(R.string.settings_emoji),
    Clipboard(R.string.settings_clipboard), Advanced(R.string.settings_advanced),
    TouchAccuracy(R.string.settings_touch_accuracy), KeysHold(R.string.settings_keys_hold),
    Layouts(R.string.settings_layouts), LayoutVariants(R.string.settings_layout_variants),
    HardwareKeyboard(R.string.hardware_keyboard), KeyColors(R.string.key_color),
    HardwareShortcuts(R.string.hardware_shortcut), Layout(R.string.settings_keyboard_layout);
    val parent get() = when (this) {
        Licence -> Licences
        ProviderInstructions -> AiCleanup
        ProviderOnline -> OnlineDictation
        Policy, Licences -> Privacy
        Replacements, WordsFile -> SavedWords
        AddLanguage -> Languages
        PackCredits -> AddLanguage
        Correction, PunctuationSpacing, DeleteWords -> Typing
        Typing, Feedback, SwipeTyping, Prediction, Voice, Appearance, ToolbarActions, Emoji, Clipboard, Advanced -> Keyboard
        SoundVibration -> Feedback
        KeyboardHeight, FontSize, KeyColors -> Appearance
        TouchAccuracy, KeysHold, Layouts, HardwareKeyboard -> Advanced
        LayoutVariants, Layout -> Layouts
        HardwareShortcuts -> Voice
        else -> SettingsHome
    }
}

/** Back from the privacy document returns to the page it was opened from: a Provider page when it
 * came from there, otherwise the Privacy & licences page. Pure over the saved page names. */
internal fun backPage(page: Page, policyOrigin: Page): Page =
    if (page == Page.Policy) policyOrigin else page.parent

internal fun settingsBackPageName(pageName: String, policyOrigin: String): String =
    backPage(Page.valueOf(pageName), Page.valueOf(policyOrigin)).name

/** A hold delay step's name (Keys & hold). */
internal val HoldDelay.label get() = when (this) {
    HoldDelay.VeryShort -> R.string.hold_delay_very_short
    HoldDelay.Short -> R.string.hold_delay_short
    HoldDelay.Default -> R.string.hold_delay_default
    HoldDelay.Long -> R.string.hold_delay_long
    HoldDelay.Custom -> R.string.hold_delay_custom
}

/** A hold space choice's name. */
internal val HoldSpace.label get() = when (this) {
    HoldSpace.Languages -> R.string.hold_space_languages
    HoldSpace.Cursor -> R.string.hold_space_cursor_choice
    HoldSpace.Dictation -> R.string.hold_space_dictation
}

/** A hold space choice's line under its name. */
internal val HoldSpace.detail get() = when (this) {
    HoldSpace.Languages -> R.string.hold_space_languages_detail
    HoldSpace.Cursor -> R.string.hold_space_cursor_detail_choice
    HoldSpace.Dictation -> R.string.hold_space_dictation_detail
}

/** Licence files the credits name, in the order they appear in assets/licenses. */
private fun licenceFiles(context: Context) =
    context.assets.list("licenses").orEmpty().filter { it != "credits.txt" }.sorted()

/** The one Settings screen (design option 2): On this phone, Providers, Privacy. Sub-pages keep
 * every existing function of the speech model list, both provider forms, keyboard setup (in the
 * app's setup flow) and the saved-words editor. */
@Composable
internal fun HexSettings(setup: Setup, speech: SpeechPreferences, typing: TypingPreferences,
                         openSetup: () -> Unit, backToPad: () -> Unit, openChat: () -> Unit) {
    var pageName by rememberSaveable { mutableStateOf(Page.SettingsHome.name) }
    var policyOrigin by rememberSaveable { mutableStateOf(Page.Privacy.name) }
    var licence by rememberSaveable { mutableStateOf("") }
    var packCreditsId by rememberSaveable { mutableStateOf("") }
    var packCreditsLanguage by rememberSaveable { mutableStateOf("") }
    var packCreditsFallback by rememberSaveable { mutableStateOf("") }
    val page = Page.valueOf(pageName)
    if (page == Page.ProviderOnline || page == Page.ProviderInstructions || page == Page.AiCleanup) {
        ExcludeProviderAutofill()
    }
    val providerForms = remember { mutableMapOf<ProviderKind, ProviderForm>() }
    val context = LocalContext.current
    val providerCacheVersion by ProviderStateCache.changes.collectAsState()
    // The activity and the IME write the same preferences.
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(revision) { requestProviderStateRefresh(context) }
    DisposableEffect(context) {
        val stores = listOf("speech", "typing", AiCleanupSettings.FILE,
            OnlineDictationSettings.FILE, LanguagePacks.PACK_PREFS)
            .map { context.getSharedPreferences(it, Context.MODE_PRIVATE) }
        val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
        stores.forEach { it.registerOnSharedPreferenceChangeListener(changed) }
        onDispose { stores.forEach { it.unregisterOnSharedPreferenceChangeListener(changed) } }
    }
    val selectedModel = selectedSpeechModel(speech, revision)
    val onlineState = remember(revision, providerCacheVersion) { OnlineDictationSettings(context).cachedState() }
    val cleanupState = remember(revision, providerCacheVersion) { AiCleanupSettings(context).cachedState() }
    val onlineSwitchOn = remember(revision) { OnlineDictationSettings(context).enabled }
    val cleanupSwitchOn = remember(revision) { AiCleanupSettings(context).enabled }
    val fixStore = remember(context) { DictationFixStore(context) }
    val hasSaved = remember(revision) {
        MinimalUpgrade.hasSavedWords(context.getSharedPreferences("speech", Context.MODE_PRIVATE),
            fixStore.hasRecords(), ly.anoma.hex.typing.ImportedWords.count(context) > 0)
    }
    val selectedLayout = remember(revision) { typing.pinnedLayout }
    // Layouts kept in the picker below while their variant switches (on Layout variants) are off.
    val arabicLayout = remember(revision) { typing.arabicLayout }
    val koreanLayout = remember(revision) { typing.koreanLayout }
    val words = remember(context) { WordsStore(context) }
    val imports = remember(revision) { words.imports }
    var vocabularyDraft by remember(imports) { mutableStateOf(speech.vocabularyTerms.joinToString("\n")) }
    fun open(next: Page) {
        if (next == Page.Policy) policyOrigin = page.name
        pageName = next.name
    }
    fun back() { pageName = settingsBackPageName(pageName, policyOrigin) }
    BackHandler(page != Page.SettingsHome) { back() }

    Box(Modifier.fillMaxSize().background(colorResource(R.color.page)).safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter) {
        key(page) {
            Column(Modifier.widthIn(max = 520.dp).fillMaxWidth()
                .then(if (page == Page.AddLanguage) Modifier.fillMaxHeight()
                else Modifier.verticalScroll(rememberScrollState()))
                .padding(horizontal = 24.dp).padding(top = 12.dp, bottom = 24.dp)) {
                Column {
                    Row(Modifier.heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (page == Page.SettingsHome) {
                            Box(Modifier.size(48.dp).clickable(role = Role.Button) { backToPad() },
                                contentAlignment = Alignment.CenterStart) {
                                Image(painterResource(R.drawable.ic_back), stringResource(R.string.back), Modifier.size(24.dp),
                                    colorFilter = ColorFilter.tint(colorResource(R.color.ink)))
                            }
                        } else {
                            Box(Modifier.size(48.dp).clickable(role = Role.Button) { back() },
                                contentAlignment = Alignment.CenterStart) {
                                Image(painterResource(R.drawable.ic_back), stringResource(R.string.back), Modifier.size(24.dp),
                                    colorFilter = ColorFilter.tint(colorResource(R.color.ink)))
                            }
                        }
                        Label(when (page) {
                            Page.Licence -> licence
                            Page.PackCredits -> stringResource(R.string.language_packs_credits_title,
                                localizedLanguageName(context, packCreditsLanguage).ifBlank { packCreditsFallback })
                            else -> stringResource(page.title)
                        }, size = 34, weight = FontWeight.Bold,
                            lines = PAGE_TITLE_MAX_LINES, mod = Modifier.weight(1f).semantics { heading() })
                        if (page == Page.SettingsHome) ThemeButton()
                    }
                }
                // The one gap under every page title; rows carry their own top padding from here on, so
                // no second 16 dp is added between them (that double-count was the uneven 37 dp).
                Spacer(Modifier.height(16.dp))
                when (page) {
                    Page.SettingsHome -> {
                        PracticeSectionLabel("01  /  " + stringResource(R.string.settings_on_phone))
                        val chosenNow = remember(revision) { speech.chosenLanguages }
                        val chosenNames = chosenNow.joinToString(stringResource(R.string.language_list_separator)) {
                            localizedLanguageName(context, it) }
                        val translate = remember(revision) { speech.translation && speech.translatable }
                        val ready = speechModelReadiness()
                        val modelPlan = speechModelPlan(selectedModel, chosenNow, translate, ready)
                        val languagesNote = if (!modelPlan.fallback) chosenNames else chosenNames +
                            "\n" + stringResource(R.string.languages_using_whisper)
                        FlatEntry(stringResource(R.string.languages_title), languagesNote, null) { open(Page.Languages) }
                        FlatEntry(stringResource(R.string.model_title),
                            modelPlan.inUse.title,
                            null) { open(Page.Models) }
                        FlatEntry(stringResource(R.string.settings_keyboard_setup),
                            stringResource(when {
                                setup.chosen -> R.string.setup_keyboard_chosen
                                setup.enabled -> R.string.setup_keyboard_enabled
                                else -> R.string.setup_keyboard_off
                            }), null, action = openSetup)
                        FlatEntry(stringResource(R.string.settings_keyboard), null, null,
                            divider = hasSaved) { open(Page.Keyboard) }
                        if (hasSaved) FlatEntry(stringResource(R.string.saved_words),
                            stringResource(R.string.saved_words_detail), null, divider = false) { open(Page.SavedWords) }
                        PracticeSectionLabel("02  /  " + stringResource(R.string.settings_providers))
                        FlatEntry(stringResource(R.string.online_dictation),
                            when {
                                onlineState.run == ProviderRun.Unresolved && onlineSwitchOn -> RESERVED_CLAIM
                                onlineState.run == ProviderRun.On -> stringResource(R.string.provider_on_sent, onlineState.destination.orEmpty())
                                onlineState.paused -> stringResource(R.string.provider_paused_key_unavailable)
                                onlineState.keyUnavailable || onlineState.reconfirmKey -> stringResource(R.string.provider_off_key_unavailable)
                                else -> stringResource(R.string.online_dictation_off_detail)
                            },
                            null) { open(Page.OnlineDictation) }
                        FlatEntry(stringResource(R.string.ai_cleanup),
                            when {
                                cleanupState.run == ProviderRun.Unresolved && cleanupSwitchOn -> RESERVED_CLAIM
                                cleanupState.run == ProviderRun.On -> stringResource(R.string.provider_on_sent, cleanupState.destination.orEmpty())
                                cleanupState.paused -> stringResource(R.string.provider_paused_key_unavailable)
                                cleanupState.keyUnavailable || cleanupState.reconfirmKey -> stringResource(R.string.provider_off_key_unavailable)
                                else -> stringResource(R.string.ai_cleanup_off_detail)
                            },
                            null, divider = false) { open(Page.AiCleanup) }
                        PracticeSectionLabel("03  /  " + stringResource(R.string.settings_section_privacy))
                        val rootLine = remember(revision, providerCacheVersion) { privacyLineStateOf(context) }
                        Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(top = 12.dp, bottom = 8.dp)) {
                            if (rootLine is PrivacyLine.Unresolved) {
                                // Keep the line's height while the switch-on state resolves; no claim yet.
                                Spacer(Modifier.padding(top = 3.dp).size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Label(RESERVED_CLAIM, size = 14, lines = Int.MAX_VALUE)
                            } else {
                                if (rootLine is PrivacyLine.Paused) {
                                    Spacer(Modifier.padding(top = 3.dp).size(16.dp))
                                } else {
                                    Image(painterResource(if (rootLine.sends()) R.drawable.ic_external else R.drawable.ic_lock), null, Modifier.padding(top = 3.dp).size(16.dp),
                                        colorFilter = ColorFilter.tint(colorResource(R.color.ink)))
                                }
                                Spacer(Modifier.width(8.dp))
                                Label(privacyLine(context), size = 14, lines = Int.MAX_VALUE)
                            }
                        }
                        FlatEntry(stringResource(R.string.privacy_licences_title), null, null, divider = false) { open(Page.Privacy) }
                        TextButton(onClick = openChat, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.setup_try_title) + "  →",
                                color = colorResource(R.color.ink), fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Page.Languages -> {
                        val chosenNow = remember(revision) { speech.chosenLanguages }
                        var notice by remember { mutableStateOf<Pair<DictationLanguage, LanguageTapNotice>?>(null) }
                        fun noticeText(why: LanguageTapNotice) = context.getString(when (why) {
                            LanguageTapNotice.KeepOne -> R.string.languages_keep_one
                            LanguageTapNotice.MaxThree -> R.string.languages_max_three
                        })
                        fun toggleLanguage(language: DictationLanguage, order: Int) {
                            if (order >= 0) {
                                val refused = languageTapNotice(chosenNow.size, removing = true)
                                if (refused != null) { notice = language to refused; return }
                                notice = null
                                // afterUntick moves typing at once when its language is unticked.
                                val (next, newTyping) = DictationLanguage.afterUntick(
                                    chosenNow, speech.typingDictation, language)
                                if (next != chosenNow) {
                                    speech.chosenLanguages = next
                                    if (newTyping != null && newTyping != speech.typingDictation) {
                                        typing.chosenTyping = newTyping
                                        typing.chooseTyping(newTyping.layout ?: Spoken.English)
                                    }
                                }
                            } else {
                                val refused = languageTapNotice(chosenNow.size, removing = false)
                                if (refused != null) { notice = language to refused; return }
                                notice = null
                                speech.chosenLanguages = chosenNow + language
                            }
                        }
                        Label(stringResource(languagesChooseHintRes(chosenNow.size)), muted = true, size = 14, lines = Int.MAX_VALUE,
                            mod = Modifier.padding(top = 14.dp, bottom = 12.dp))
                        PracticeSectionLabel(stringResource(R.string.languages_chosen))
                        Card {
                            chosenNow.forEachIndexed { i, language ->
                                if (i != 0) Rule()
                                LanguageEntry(prefix = "${i + 1}.", language = language, value = "\u2713",
                                    notice = notice?.takeIf { it.first == language }?.let { noticeText(it.second) },
                                    action = { toggleLanguage(language, i) })
                            }
                        }
                        PracticeSectionLabel(stringResource(R.string.languages_all))
                        Card {
                            val others = DictationLanguage.available.filter { it !in chosenNow }
                                .sortedBy { localizedLanguageName(context, it).lowercase() }
                            others.forEachIndexed { i, language ->
                                if (i != 0) Rule()
                                LanguageEntry(prefix = null, language = language, value = "",
                                    notice = notice?.takeIf { it.first == language }?.let { noticeText(it.second) },
                                    action = { toggleLanguage(language, -1) })
                            }
                        }
                        Spacer(Modifier.height(UiSpacing.groupGap))
                        Card {
                            Entry(stringResource(R.string.languages_add), action = { open(Page.AddLanguage) })
                        }
                    }
                    Page.AddLanguage -> Box(Modifier.weight(1f)) {
                        LanguagePacksPage(revision) { info ->
                            packCreditsId = info.id
                            packCreditsLanguage = info.languageTag
                            packCreditsFallback = info.name
                            open(Page.PackCredits)
                        }
                    }
                    Page.Models -> {
                        SpeechModelsPage(speech, selectedModel)
                    }
                    Page.OnlineDictation -> {
                        OnlineDictationPage(revision) { open(Page.ProviderOnline) }
                    }
                    Page.ProviderOnline -> {
                        val form = providerForms.getOrPut(ProviderKind.Online) {
                            val settings = OnlineDictationSettings(context)
                            ProviderForm(settings.baseUrl, settings.model, settings.hasSavedKey(), revision)
                        }
                        ProviderSetupPage(ProviderKind.Online, revision, form) { open(Page.Policy) }
                    }
                    Page.AiCleanup -> {
                        AiCleanupPage(revision) { open(Page.ProviderInstructions) }
                    }
                    Page.ProviderInstructions -> {
                        val form = providerForms.getOrPut(ProviderKind.Instructions) {
                            val settings = AiCleanupSettings(context)
                            ProviderForm(settings.baseUrl, settings.model, settings.hasSavedKey(), revision)
                        }
                        ProviderSetupPage(ProviderKind.Instructions, revision, form) { open(Page.Policy) }
                    }
                    Page.SavedWords -> {
                        val learnedFixes = remember(revision) { fixStore.learned() }
                        val disabledFixes = remember(revision) { fixStore.disabled() }
                        var forgetting by remember { mutableStateOf(false) }
                        Label(stringResource(R.string.saved_words_detail), muted = true, size = 14, lines = Int.MAX_VALUE,
                            mod = Modifier.padding(top = 14.dp))
                        Card {
                            val ink = colorResource(R.color.ink)
                            Column(Modifier.padding(top = 14.dp, bottom = 10.dp)) {
                                Label(stringResource(R.string.dictation_vocabulary), weight = FontWeight.Medium)
                                BasicTextField(value = vocabularyDraft, onValueChange = {
                                    vocabularyDraft = it; speech.vocabularyTerms = it.split('\n'); words.edited()
                                }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                    textStyle = TextStyle(color = ink, fontFamily = inter, fontSize = 16.sp),
                                    cursorBrush = SolidColor(ink), decorationBox = { field ->
                                        Box { if (vocabularyDraft.isEmpty()) Label(stringResource(R.string.dictation_vocabulary_hint), muted = true); field() }
                                    })
                            }
                            WordsRows(speech, words, revision, true, { open(Page.Replacements) }, { open(Page.WordsFile) })
                            ly.anoma.hex.words.ImportedWordsRows(typing, revision)
                        }
                        if (learnedFixes.isNotEmpty()) {
                            Label(stringResource(R.string.learn_fixes), muted = true, size = 14,
                                mod = Modifier.padding(start = 4.dp, top = 8.dp))
                            Card {
                                learnedFixes.forEachIndexed { i, fix ->
                                    if (i != 0) Rule()
                                    Toggle(fix.heard + " → " + fix.meant,
                                        stringResource(R.string.learn_fixes_count, fix.count),
                                        fix.id !in disabledFixes) { on -> fixStore.disable(fix.id, !on) }
                                }
                                Rule()
                                if (forgetting) {
                                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                        .padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Label(stringResource(R.string.learn_fixes_delete_confirm), size = 14,
                                            lines = 2, mod = Modifier.weight(1f))
                                        Action(stringResource(R.string.learn_fixes_cancel)) { forgetting = false }
                                        Action(stringResource(R.string.learn_fixes_delete_action)) {
                                            fixStore.clear(); forgetting = false
                                        }
                                    }
                                } else {
                                    Entry(stringResource(R.string.learn_fixes_delete), action = { forgetting = true })
                                }
                            }
                        }
                    }
                    Page.Replacements -> WordReplacementsPage(speech, words, revision)
                    Page.WordsFile -> WordsFilePage(speech, words, revision)
                    Page.Keyboard -> KeyboardHubPage { open(it) }
                    Page.Typing -> TypingPage(typing, revision) { open(it) }
                    Page.Correction -> CorrectionPage(typing, revision)
                    Page.PunctuationSpacing -> PunctuationSpacingPage(typing, revision)
                    Page.DeleteWords -> DeleteWordsPage(typing, revision)
                    Page.Feedback -> FeedbackPage(typing, revision) { open(it) }
                    Page.SoundVibration -> SoundVibrationPage(typing, revision)
                    Page.SwipeTyping -> SwipeTypingPage(typing, revision)
                    Page.Prediction -> PredictionPage(typing, revision)
                    Page.Voice -> VoicePage(typing, revision) { open(it) }
                    Page.Appearance -> AppearancePage(typing, revision) { open(it) }
                    Page.KeyboardHeight -> KeyboardHeightPage(typing, revision)
                    Page.FontSize -> FontSizePage(typing, revision)
                    Page.ToolbarActions -> ToolbarActionsPage(typing, revision)
                    Page.Emoji -> EmojiPage(typing, revision)
                    Page.Clipboard -> ClipboardPage(typing, revision)
                    Page.Advanced -> AdvancedPage(typing, revision) { open(it) }
                    Page.TouchAccuracy -> TouchAccuracyPage(typing, revision)
                    Page.KeysHold -> KeysHoldPage(typing, revision)
                    Page.Layouts -> LayoutsPage(typing, revision) { open(it) }
                    Page.LayoutVariants -> LayoutVariantsPage(typing, revision)
                    Page.HardwareKeyboard -> HardwareKeyboardPage(typing, revision)
                    Page.KeyColors -> Card {
                        val keyColor = remember(revision) { typing.keyColor }
                        ly.anoma.hex.keyboard.KeyColor.entries.forEachIndexed { i, it ->
                            if (i != 0) Rule()
                            Entry(stringResource(it.label), value = if (it == keyColor) "✓" else "",
                                action = { typing.keyColor = it; open(Page.Appearance) })
                        }
                    }
                    Page.HardwareShortcuts -> HardwareShortcutPage(typing, revision) { open(Page.Voice) }
                    Page.Layout -> Card {
                        // The pinned layout, or Automatic (the chosen typing language's layout).
                        val choices: List<Pair<Spoken?, Boolean>> =
                            (listOf(null) + Spoken.available(arabicLayout, koreanLayout))
                                .map { it to (it == selectedLayout) }
                        choices.forEachIndexed { i, (choice, chosen) ->
                            if (i != 0) Rule()
                            Entry(choice?.label ?: stringResource(R.string.settings_automatic),
                                if (choice == null) stringResource(R.string.settings_layout_automatic_detail) else null,
                                if (chosen) "✓" else "", action = { typing.layout = choice; open(Page.Layouts) })
                        }
                    }
                    Page.Privacy -> {
                        val onlineState = remember(revision, providerCacheVersion) { OnlineDictationSettings(context).cachedState() }
                        val cleanupState = remember(revision, providerCacheVersion) { AiCleanupSettings(context).cachedState() }
                        val onlineOn = remember(revision) { OnlineDictationSettings(context).enabled }
                        val cleanupOn = remember(revision) { AiCleanupSettings(context).enabled }
                        PrivacyStateRow(stringResource(R.string.privacy_row_voice), when {
                            onlineState.run == ProviderRun.Unresolved && onlineOn -> RESERVED_CLAIM
                            onlineState.on -> stringResource(R.string.privacy_sent_to, onlineState.destination.orEmpty())
                            onlineState.paused -> stringResource(R.string.provider_paused_key_unavailable)
                            else -> stringResource(R.string.keyboard_route_phone)
                        })
                        PrivacyStateRow(stringResource(R.string.privacy_row_text), when {
                            cleanupState.run == ProviderRun.Unresolved && cleanupOn -> RESERVED_CLAIM
                            cleanupState.on -> stringResource(R.string.privacy_sent_to, cleanupState.destination.orEmpty())
                            cleanupState.paused -> stringResource(R.string.provider_paused_key_unavailable)
                            else -> stringResource(R.string.keyboard_route_phone)
                        })
                        PrivacyStateRow(stringResource(R.string.privacy_row_typing),
                            stringResource(R.string.keyboard_route_phone))
                        Label(stringResource(R.string.privacy_p_provider), muted = true, size = 14, lines = Int.MAX_VALUE,
                            mod = Modifier.padding(top = 14.dp))
                        Card {
                            Entry(stringResource(R.string.settings_privacy_policy), action = { open(Page.Policy) })
                            Rule(); Entry(stringResource(R.string.settings_licences), action = { open(Page.Licences) })
                        }
                        Label(stringResource(R.string.fork_credit), muted = true, size = 13, lines = Int.MAX_VALUE)
                    }
                    Page.Policy -> {
                        // This fork's own handling: short visible summaries with expandable details.
                        PrivacyPolicyPage()
                    }
                    Page.Licences, Page.Licence -> {
                        val asset = when (page) { Page.Licences -> "licenses/credits.txt"; else -> "licenses/$licence" }
                        val text = remember(asset) { context.assets.open(asset).bufferedReader().use { it.readText() } }
                        LicenceDocument(text)
                        if (page == Page.Licences) Card {
                            licenceFiles(context).forEachIndexed { i, file ->
                                if (i != 0) Rule()
                                Entry(file, action = { licence = file; open(Page.Licence) })
                            }
                        }
                    }
                    Page.PackCredits -> {
                        val text = remember(page, packCreditsId, revision) {
                            runCatching {
                                LanguagePacks.of(context).installed(packCreditsId)?.licensesFile
                                    ?.readText(Charsets.UTF_8)
                            }.getOrNull()
                        }
                        if (text != null) LicenceDocument(text)
                        else Label(stringResource(R.string.language_packs_damaged), muted = true, size = 14,
                            lines = Int.MAX_VALUE, mod = Modifier.padding(top = 14.dp))
                    }
                }
            }
        }
    }
}

/** A complete sentence for a provider Test failure, by HTTP status where the service gave one. */
internal fun providerFailureText(context: Context, failure: ly.anoma.hex.cleanup.CleanupFailure, httpStatus: Int?, editing: Boolean): String =
    context.getString(when (failure) {
        ly.anoma.hex.cleanup.CleanupFailure.Timeout -> R.string.ai_cleanup_reason_timeout
        ly.anoma.hex.cleanup.CleanupFailure.Network -> R.string.ai_cleanup_reason_network
        ly.anoma.hex.cleanup.CleanupFailure.Cancelled -> R.string.ai_cleanup_reason_cancelled
        ly.anoma.hex.cleanup.CleanupFailure.InvalidUrl -> R.string.ai_cleanup_reason_url
        ly.anoma.hex.cleanup.CleanupFailure.Redirect -> R.string.ai_cleanup_reason_redirect
        ly.anoma.hex.cleanup.CleanupFailure.TooLarge -> R.string.ai_cleanup_reason_too_large
        ly.anoma.hex.cleanup.CleanupFailure.InvalidUtf8, ly.anoma.hex.cleanup.CleanupFailure.Sse,
        ly.anoma.hex.cleanup.CleanupFailure.BadReply ->
            if (editing) R.string.ai_cleanup_reason_reply else R.string.online_reason_reply
        ly.anoma.hex.cleanup.CleanupFailure.GuardRejected -> R.string.ai_cleanup_reason_guard
        ly.anoma.hex.cleanup.CleanupFailure.Ineligible -> R.string.ai_cleanup_reason_network
        ly.anoma.hex.cleanup.CleanupFailure.HttpError -> when (httpStatus) {
            401 -> R.string.ai_cleanup_reason_auth
            403 -> R.string.ai_cleanup_reason_forbidden
            404 -> R.string.ai_cleanup_reason_notfound
            429 -> R.string.ai_cleanup_reason_ratelimit
            in 500..599 -> R.string.ai_cleanup_reason_unavailable
            else -> R.string.ai_cleanup_reason_http
        }
    })


/** The confirmation before a provider is first turned on (and again when its host changes):
 * calm wording, "Keep off" and "Turn on"; no dictation is sent before Turn on. */
/** Hex's own dialog surface and rhythm, shared by every dialog: page colour, 24dp around,
 * 16dp title to body, 24dp body to buttons, buttons a full 48dp tall with even space below. */
@Composable internal fun HexDialog(title: String, text: String, confirmText: String, dismissText: String,
                                   onConfirm: () -> Unit, onDismiss: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        androidx.compose.foundation.layout.Column(
            Modifier.clip(RoundedCornerShape(28.dp)).background(colorResource(R.color.page)).padding(24.dp)) {
            Label(title, size = 24, weight = FontWeight.SemiBold, lines = Int.MAX_VALUE)
            Spacer(Modifier.height(16.dp))
            Label(text, size = 16, lines = Int.MAX_VALUE)
            Spacer(Modifier.height(24.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                androidx.compose.material3.TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                    androidx.compose.material3.Text(dismissText)
                }
                androidx.compose.material3.TextButton(onClick = onConfirm, modifier = Modifier.heightIn(min = 48.dp)) {
                    androidx.compose.material3.Text(confirmText)
                }
            }
        }
    }
}

@Composable internal fun ProviderConfirmDialog(title: String, text: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    HexDialog(title, text, stringResource(R.string.provider_turn_on), stringResource(R.string.provider_keep_off), onConfirm, onDismiss)
}

/** One row of the Privacy page's present state: what it is, where it is. Not tappable. */
@Composable private fun PrivacyStateRow(title: String, where: String) {
    Column {
        // At large text sizes the value stacks under the label instead of squeezing beside it.
        if (androidx.compose.ui.platform.LocalConfiguration.current.fontScale >= 1.3f) {
            Column(Modifier.padding(top = 14.dp, bottom = 16.dp)) {
                Label(title, weight = FontWeight.Medium)
                Label(where, muted = true, size = 14)
            }
        } else {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 14.dp, bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Label(title, weight = FontWeight.Medium, mod = Modifier.weight(1f))
                Label(where, muted = true, size = 14)
            }
        }
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(colorResource(R.color.rule)))
    }
}

/** The one spacing rhythm every settings page shares: title to its description/value,
 * row content up to its divider, and text up to a switch. Row top padding is 2 dp less than
 * the bottom: a title's text leading leaves about 5 dp above its glyphs and only about 2 dp
 * below, so 14 over / 16 under reads as the same visible space (about 19 dp) on both sides
 * of a divider. */
internal object UiSpacing {
    val titleToDescription = 6.dp
    val paragraphGap = 8.dp
    val rowTop = 14.dp
    val rowVertical = 16.dp
    val textToSwitch = 16.dp
    val groupGap = 24.dp
    const val DESC_LINE_HEIGHT = 1.45f
}

/** A flat Settings row on the page: title and its note, a rule below, the chevron at the end.
 * At least 48 dp tall for touch. */
@Composable private fun FlatEntry(title: String, note: String?, value: String?, divider: Boolean = true,
                                  action: () -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = action)
            .heightIn(min = 56.dp).padding(top = UiSpacing.rowTop, bottom = UiSpacing.rowVertical),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiSpacing.titleToDescription)) {
                Label(title, weight = FontWeight.Medium)
                if (note != null) Label(note, size = 13, muted = true, lines = Int.MAX_VALUE)
            }
            if (value != null) Label(value, muted = true, size = 15)
            Label("›", muted = true, size = 22)
        }
        // The last row of a section ends with the section space only: no thin divider of its own
        // directly above the next thick section line.
        if (divider) Spacer(Modifier.fillMaxWidth().height(1.dp).background(colorResource(R.color.rule)))
    }
}

internal fun labelStyle(size: Int = 16, weight: FontWeight = FontWeight.Normal): TextStyle =
    TextStyle(fontFamily = inter, fontWeight = weight, fontSize = size.sp,
        lineHeight = (size * UiSpacing.DESC_LINE_HEIGHT).sp)

@Composable internal fun Label(text: String, size: Int = 16, weight: FontWeight = FontWeight.Normal,
                              muted: Boolean = false, inverted: Boolean = false, lines: Int = Int.MAX_VALUE,
                              softWrap: Boolean = true, mod: Modifier = Modifier) {
    BasicText(text, mod, style = labelStyle(size, weight).copy(
        color = colorResource(if (inverted) R.color.page else if (muted) R.color.quiet else R.color.ink)),
        maxLines = lines, softWrap = softWrap, overflow = TextOverflow.Ellipsis)
}
/** Shared document presentation for Open-source licences and an installed pack's LICENSES.txt: selectable,
 * spaced, hard-wrapped source lines joined into normal paragraphs (the file's own text is kept). */
@Composable private fun LicenceDocument(text: String) {
    SelectionContainer {
        Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) { Document(text) }
    }
}

/** Plain text as paragraphs: hard-wrapped lines joined so they wrap to the screen, and a short first line
 * with no closing punctuation (the policy's section names) set as a heading. */
@Composable private fun Document(text: String) {
    for (block in text.trim().split(Regex("\\n\\s*\\n"))) {
        val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) continue
        val titled = lines.size > 1 && lines[0].length <= 40 && lines[0].last() !in ".,:;!?)"
        if (titled) Column { Label(lines[0], size = 15, weight = FontWeight.SemiBold); Label(reflow(lines.drop(1)), size = 14, lines = Int.MAX_VALUE) }
        else Label(reflow(lines), size = 14, lines = Int.MAX_VALUE)
    }
}
/** Joins a line to the next unless it ends a sentence or a list entry, or ends with an address. */
internal fun reflow(lines: List<String>) = buildString {
    for ((i, line) in lines.withIndex()) {
        append(line)
        if (i == lines.lastIndex) break
        val ends = line.last() in ".:;!?)" || line.substringAfterLast(' ').startsWith("http")
        append(if (ends) "\n" else " ")
    }
}
@Composable internal fun Action(text: String, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) { Label(text, weight = FontWeight.Medium, size = 15) }
}
/** A group of plain rows on the page (thin rules between them), as on the main Settings screen:
 * no card box. Kept under its old name so every page that groups rows this way stays flat. */
@Composable internal fun Card(mod: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(mod.fillMaxWidth(), content = content)
}
@Composable internal fun Rule() {
    Spacer(Modifier.fillMaxWidth().height(1.dp).background(colorResource(R.color.rule)))
}
/** A row's title and helper note. Helper copy wraps without limit by default: capping it at
 * two lines ellipsized longer (translated) notes mid-sentence (HEX040-VIS-003). */
@Composable private fun RowScope.RowTitle(title: String, note: String?, noteLines: Int = Int.MAX_VALUE, titleLines: Int = 1) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiSpacing.titleToDescription)) {
        Label(title, weight = FontWeight.Medium, lines = titleLines)
        if (note != null) Label(note, size = 13, muted = true, lines = noteLines)
    }
}
@Composable internal fun Entry(title: String, note: String? = null, value: String = "›", action: (() -> Unit)? = null,
                               titleLines: Int = 1, noteLines: Int = Int.MAX_VALUE) {
    val click = if (action != null) Modifier.clickable(role = Role.Button, onClick = action) else Modifier
    Row(Modifier.fillMaxWidth().then(click).heightIn(min = 52.dp).padding(top = UiSpacing.rowTop, bottom = UiSpacing.rowVertical),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        RowTitle(title, note, noteLines, titleLines)
        if (action != null && value.isNotEmpty()) Label(value, muted = true, size = if (value == "›") 22 else 15)
    }
}

/** Every chosen prefix ("1.", "2.", "3.") shares the widest prefix slot so the language names
 * under CHOSEN start at the same x. Pure over a text measurer, for the tests. */
internal fun languagePrefixSlotPx(measure: (String) -> Float): Float =
    (1..3).maxOf { measure("$it.  ") }

/** A language row: the selected and available names wrap, and the native name sits on a second line
 * when the combined label would not fit the available width. A refused tap's message appears at the
 * tapped row and is announced to accessibility services. */
@Composable private fun LanguageEntry(prefix: String?, language: DictationLanguage, value: String,
                                     notice: String?, action: () -> Unit) {
    val context = LocalContext.current
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val local = localizedLanguageName(context, language)
    val native = language.label
    val different = !local.equals(native, ignoreCase = true)
    val inline = if (different) "$local ($native)" else local
    val titleStyle = labelStyle(16, FontWeight.Medium)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val available = constraints.maxWidth.toFloat()
        val gapPx = with(density) { 10.dp.toPx() }
        val prefixSlotPx = if (prefix != null) languagePrefixSlotPx { text ->
            measurer.measure(text, titleStyle, softWrap = false, maxLines = 1).size.width.toFloat()
        } else 0f
        val prefixWidth = if (prefix != null) prefixSlotPx + gapPx else 0f
        val valueWidth = if (value.isNotEmpty()) {
            measurer.measure(value, labelStyle(15), softWrap = false, maxLines = 1).size.width.toFloat() + gapPx
        } else 0f
        val titleAvailable = available - prefixWidth - valueWidth
        val inlineWidth = measurer.measure(inline, titleStyle, softWrap = false, maxLines = 1).size.width.toFloat()
        val oneLine = fitsOnOneLine(titleAvailable, 0f, inlineWidth)
        val names = languageNameLines(local, native, oneLine)
        val rowModifier = if (notice != null)
            Modifier.semantics { liveRegion = LiveRegionMode.Assertive } else Modifier
        Row(Modifier.fillMaxWidth().then(rowModifier).clickable(role = Role.Button, onClick = action)
            .heightIn(min = 52.dp).padding(top = UiSpacing.rowTop, bottom = UiSpacing.rowVertical),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (prefix != null) Label("$prefix  ", weight = FontWeight.Medium, lines = Int.MAX_VALUE,
                mod = Modifier.widthIn(min = with(density) { prefixSlotPx.toDp() }))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiSpacing.titleToDescription)) {
                names.forEachIndexed { index, text ->
                    if (index == 0) Label(text, weight = FontWeight.Medium, lines = Int.MAX_VALUE)
                    else Label(text, muted = true, size = 14, lines = Int.MAX_VALUE)
                }
                if (notice != null) Label(notice, muted = true, size = 13, lines = Int.MAX_VALUE)
            }
            if (value.isNotEmpty()) Label(value, muted = true, size = 15, lines = Int.MAX_VALUE)
        }
    }
}
@Composable internal fun Toggle(title: String, note: String?, on: Boolean, enabled: Boolean = true, noteLines: Int = Int.MAX_VALUE,
                                change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = change)
        .heightIn(min = 56.dp).padding(top = UiSpacing.rowTop, bottom = UiSpacing.rowVertical),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiSpacing.textToSwitch)) {
        RowTitle(title, note, noteLines)
        Box(Modifier.size(46.dp, 28.dp).background(colorResource(if (on) R.color.ink else R.color.modifier), RoundedCornerShape(50))
            .padding(3.dp), contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart) {
            Spacer(Modifier.size(21.dp).background(colorResource(if (on) R.color.page else R.color.ink), RoundedCornerShape(50)))
        }
    }
}

// The one honest privacy state, in pure form for the tests: what leaves this phone, and to
// which host, for the switches as they stand now.
internal sealed interface PrivacyLine {
    data object BothOff : PrivacyLine
    data class VoiceSent(val host: String) : PrivacyLine
    data class TextSent(val host: String) : PrivacyLine
    data class BothSent(val host: String) : PrivacyLine
    data class BothSentTwo(val voiceHost: String, val textHost: String) : PrivacyLine
    /** A switch is on but its cached state has not resolved yet: make no local or remote claim. */
    data object Unresolved : PrivacyLine
    /** A stored-on provider is temporarily unavailable: no local claim and no sending claim now. */
    data object Paused : PrivacyLine
}

/** A non-breaking space that keeps one line of text height while an unresolved privacy claim is hidden. */
internal const val RESERVED_CLAIM = "\u00A0"

internal fun privacyLineState(onlineOn: Boolean, onlineHost: String?,
                              instructionsOn: Boolean, instructionsHost: String?,
                              onlinePaused: Boolean = false, instructionsPaused: Boolean = false): PrivacyLine {
    // A switch on with a missing or invalid address cannot send, so it reads as off and local.
    val voice = onlineOn && !onlineHost.isNullOrBlank()
    val text = instructionsOn && !instructionsHost.isNullOrBlank()
    return when {
        voice && text -> {
            val v = onlineHost.orEmpty(); val tx = instructionsHost.orEmpty()
            if (v == tx) PrivacyLine.BothSent(v) else PrivacyLine.BothSentTwo(v, tx)
        }
        voice -> PrivacyLine.VoiceSent(onlineHost.orEmpty())
        text -> PrivacyLine.TextSent(instructionsHost.orEmpty())
        onlinePaused || instructionsPaused -> PrivacyLine.Paused
        else -> PrivacyLine.BothOff
    }
}

/** Whether anything is sent off this phone in [line] (chooses the lock or the open icon). */
internal fun PrivacyLine.sends(): Boolean = when (this) {
    PrivacyLine.BothOff, PrivacyLine.Unresolved, PrivacyLine.Paused -> false
    else -> true
}

/** Resolves both providers' effective state off the main thread when a screen opens or settings
 * change, so composition and the keyboard start path only read the cache (no Keystore work). */
internal fun requestProviderStateRefresh(context: Context) {
    OnlineDictationSettings(context).requestStateRefresh()
    AiCleanupSettings(context).requestStateRefresh()
}

/** The present privacy state from the live settings, hosts included, read from the cached effective
 * states without any Keystore work in composition. A provider whose switch is on but whose cached
 * state has not resolved yet makes no local claim until it resolves. */
internal fun privacyLineStateOf(context: Context): PrivacyLine {
    val online = OnlineDictationSettings(context)
    val instructions = AiCleanupSettings(context)
    // The one effective state shared with Settings, the pages and the keyboard: a service that
    // cannot send (off, incomplete, or saved key missing, damaged or bound elsewhere) is off
    // everywhere, so its line, rows and Privacy page never claim a send that cannot happen.
    return privacyLineStateFor(online.cachedState(), online.enabled,
        instructions.cachedState(), instructions.enabled)
}

/** The privacy state distinguishing an unresolved cache for a provider whose switch is on from a
 * resolved off one. Unresolved makes no local claim until it resolves. Pure, for the tests. */
internal fun privacyLineStateFor(online: ProviderEffective, onlineSwitchOn: Boolean,
                                 instructions: ProviderEffective, instructionsSwitchOn: Boolean): PrivacyLine {
    if ((onlineSwitchOn && online.run == ProviderRun.Unresolved) ||
        (instructionsSwitchOn && instructions.run == ProviderRun.Unresolved)) return PrivacyLine.Unresolved
    return privacyLineFromStates(online, instructions)
}

/** The privacy line from two effective provider states (no Context, pure for the tests). Unknown
 * states are off with no destination, so nothing is named. */
internal fun privacyLineFromStates(online: ProviderEffective, instructions: ProviderEffective): PrivacyLine =
    privacyLineState(online.on, online.destination, instructions.on, instructions.destination,
        onlinePaused = online.paused, instructionsPaused = instructions.paused)

/** Home's privacy line: true in every state, naming the real host when anything is sent. */
@Composable internal fun privacyLine(context: Context): String = when (val line = privacyLineStateOf(context)) {
    PrivacyLine.BothOff -> stringResource(R.string.privacy_home_off)
    is PrivacyLine.VoiceSent -> stringResource(R.string.privacy_home_voice, line.host)
    is PrivacyLine.TextSent -> stringResource(R.string.privacy_home_text, line.host)
    is PrivacyLine.BothSent -> stringResource(R.string.privacy_home_both, line.host)
    is PrivacyLine.BothSentTwo -> stringResource(R.string.privacy_home_voice, line.voiceHost) + " " +
        stringResource(R.string.privacy_home_text, line.textHost)
    PrivacyLine.Paused -> stringResource(R.string.provider_paused_key_unavailable)
    PrivacyLine.Unresolved -> RESERVED_CLAIM
}

// Compose 1.8 sends virtual field focus directly to AutofillManager despite the View flag.
// Keep one owner across Instructions → Provider and restore both flags when leaving.
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun ExcludeProviderAutofill() {
    val view = LocalView.current
    DisposableEffect(view) {
        val importance = view.importantForAutofill
        val semanticAutofill = ComposeUiFlags.isSemanticAutofillEnabled
        ComposeUiFlags.isSemanticAutofillEnabled = false
        view.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        onDispose {
            view.importantForAutofill = importance
            ComposeUiFlags.isSemanticAutofillEnabled = semanticAutofill
        }
    }
}
