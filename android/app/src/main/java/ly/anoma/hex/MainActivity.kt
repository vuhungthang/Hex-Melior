package ly.anoma.hex

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import ly.anoma.hex.cleanup.ProviderStateCache
import ly.anoma.hex.speech.*
import ly.anoma.hex.typing.TypingPreferences

internal data class Setup(val mic: Boolean = false, val enabled: Boolean = false, val chosen: Boolean = false,
                         val micNeedsSettings: Boolean = false) {
    val ready get() = mic && enabled && chosen
    /** Setup's one button: the next step Android needs a person for, in order, so a step already done is skipped. */
    val next get() = when {
        !mic -> if (micNeedsSettings) Next.MicrophoneSettings else Next.Microphone
        !enabled -> Next.Keyboard
        !chosen -> Next.Choose
        else -> Next.Try
    }
}
internal enum class Next(val label: Int) {
    Microphone(R.string.setup_next_microphone), MicrophoneSettings(R.string.setup_next_settings),
    Keyboard(R.string.setup_next_keyboard), Choose(R.string.setup_next_choose), Try(R.string.setup_next_try)
}

/** Home's placeholder: it asks to choose Hex as the keyboard until Hex is the selected keyboard. */
internal fun practicePlaceholderRes(keyboardChosen: Boolean): Int =
    if (keyboardChosen) R.string.practice_placeholder else R.string.practice_placeholder_choose

/** The Activity's page on launch: a saved instance state wins; a stored 3 or 4 was an old
 * page before settings and chat moved into the app, so a fresh launch still opens Home. */
internal fun restoredMainPage(saved: Int?, stored: Int?): Int {
    if (saved != null) return saved.coerceIn(1, 4)
    val storedPage = (stored ?: 2).coerceIn(1, 4)
    return if (storedPage == 3 || storedPage == 4) 2 else storedPage
}

class MainActivity : ComponentActivity() {
    companion object {
        /** The keyboard's settings tool opens Text on its one Settings screen, not Home. */
        const val EXTRA_PAGE = "app.hexmelior.extra.page"
        const val STATE_MAIN_PAGE = "ly.anoma.hex.page"
        const val PAGE_KEYBOARD = "keyboard"
        /** Kept for callers that still send it: the diagnostics page is gone, so it opens Settings. */
        const val PAGE_DIAGNOSTICS = "diagnostics"
    }
    private val prefs by lazy { getSharedPreferences("setup", MODE_PRIVATE) }
    private val imm by lazy { getSystemService(InputMethodManager::class.java) }
    private var setup by mutableStateOf(Setup())
    /** 1 setup, 2 practice pad (home), 3 settings. */
    private var page by mutableIntStateOf(2)
    private val speech by lazy { SpeechPreferences(this) }
    private val typing by lazy { TypingPreferences(this) }
    /** Enable was tapped: back from Android's keyboard list with Text on, the keyboard picker opens by itself. Kept in
     * preferences, so it still does when Android ended Text's process while its list was open. */
    private var enabling: Boolean
        get() = prefs.getBoolean("enabling", false)
        set(value) { prefs.edit().putBoolean("enabling", value).apply() }
    private val changed = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = refresh()
    }
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(ThemeChoice.configuredContext(newBase))
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeChoice.apply(this)
        enableEdgeToEdge()
        // The one-time step to the minimal interface, before anything here writes preferences that
        // would make a fresh install look like an existing one.
        MinimalUpgrade.runOnce(this)
        val savedPage = savedInstanceState?.getInt(STATE_MAIN_PAGE, 0)?.takeIf { it != 0 }
        page = restoredMainPage(savedPage, prefs.getInt("page", 2))
        // The keyboard's settings tool opens Text on Settings for the launch that carried the extra.
        // The task keeps its base intent, so a Recents relaunch still carries it: a restored or history
        // launch ignores it.
        val fromHistory = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        val settingsOnOpen = savedInstanceState == null && !fromHistory && intent.getStringExtra(EXTRA_PAGE).let { it == PAGE_KEYBOARD || it == PAGE_DIAGNOSTICS }
        intent.removeExtra(EXTRA_PAGE)
        if (settingsOnOpen) page = 3
        // Debug builds only: am start --es cpu_capacity 300,300,1024,1024 (right after a force-stop, before any dictation)
        // rates the cores as given, so an emulator, which the kernel doesn't rate, keeps dictation's threads pinned.
        if (BuildConfig.DEBUG) intent.getStringExtra("cpu_capacity")?.let { given ->
            SpeechModel.capacityOverride = given.split(',').map { it.trim().toIntOrNull() }
        }
        for (name in listOf(Settings.Secure.DEFAULT_INPUT_METHOD, Settings.Secure.ENABLED_INPUT_METHODS))
            contentResolver.registerContentObserver(Settings.Secure.getUriFor(name), false, changed)
        refresh()
        SpeechId.downloads.forEach { it.store?.refresh(this) }
        TinyAsrModels.refreshAll(this)
        speech.migrateModel()
        setContent {
            HexTheme {
                val softwareKeyboard = LocalSoftwareKeyboardController.current
                // Setup opened from Settings returns there on Back while incomplete; onboarding's own
                // Back keeps its practice-pad destination once setup is ready.
                var setupFromSettings by rememberSaveable { mutableStateOf(false) }
                LaunchedEffect(page) { if (page == 3) softwareKeyboard?.hide() }
                BackHandler(page == 3 || page == 4) { go(2) }
                BackHandler(page == 1 && (setup.ready || setupFromSettings)) {
                    if (setupFromSettings) { setupFromSettings = false; go(3) } else go(2)
                }
                // Every way out of setup (Skip, auto-go when ready, Next) drops the Settings origin.
                val leaveSetup: (Int) -> Unit = { target -> setupFromSettings = false; go(target) }
                val savedModel = selectedSpeechModel(speech, page)
                val setupPlan = speechModelPlan(savedModel, speech.chosenLanguages,
                    speech.translation && speech.translatable, ready = { it == SpeechId.Tiny })
                val setupModel = setupPlan.offered
                val model = speechModelStore(setupModel, speech.phoneLanguage.spoken).state.collectAsState().value
                when (page) {
                    3 -> HexSettings(setup, speech, typing,
                        { setupFromSettings = true; go(1) }, { go(2) }, { go(4) })
                    4 -> ChatPad(setup, { go(2) }, { go(3) })
                    2 -> PracticePad(setup, speech, typing, model, setupModel,
                        ask = ::askForMic,
                        enable = { enabling = true; startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) },
                        choose = { imm.showInputMethodPicker() },
                        rowAction = {
                            speech.downloadAsked(setupModel)
                            if (setupModel == SpeechId.TinyAsr) {
                                val stores = listOfNotNull(
                                    TinyAsrPack.packFor(speech.phoneLanguage.spoken)?.store,
                                    TinyAsrComponents.vad, TinyAsrComponents.lid)
                                stores.forEach { store ->
                                    if (store.state.value == ModelStore.State.WaitingForWifi) store.useMobileData(this)
                                    else store.download(this)
                                }
                            } else {
                                val store = requireNotNull(setupModel.store)
                                if (model == ModelStore.State.WaitingForWifi) store.useMobileData(this) else store.download(this)
                            }
                        },
                        openSettings = { go(3) }, openSetup = { setupFromSettings = false; go(1) }, openChat = { go(4) })
                    else -> SetupScreen(setup, leaveSetup, ::askForMic,
                        enable = { enabling = true; startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) },
                        choose = { imm.showInputMethodPicker() }, model = model, setupModel = setupModel, rowAction = {
                            speech.downloadAsked(setupModel)
                            if (setupModel == SpeechId.TinyAsr) {
                                val stores = listOfNotNull(
                                    TinyAsrPack.packFor(speech.phoneLanguage.spoken)?.store,
                                    TinyAsrComponents.vad, TinyAsrComponents.lid)
                                stores.forEach { store ->
                                    if (store.state.value == ModelStore.State.WaitingForWifi) store.useMobileData(this)
                                    else store.download(this)
                                }
                            } else {
                                val store = requireNotNull(setupModel.store)
                                if (model == ModelStore.State.WaitingForWifi) store.useMobileData(this) else store.download(this)
                            }
                        },
                        typing = typing, language = speech.phoneLanguage)
                }
            }
        }
    }

    private fun go(target: Int) {
        val next = target.coerceIn(1, 4)
        page = next
        prefs.edit().putInt("page", next).apply()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_MAIN_PAGE, page)
    }
    private fun refresh() {
        val id = imm.enabledInputMethodList.firstOrNull { it.packageName == packageName }?.id
        val selected = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        val granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted && prefs.getBoolean("asked", false)) prefs.edit().remove("asked").apply()
        setup = Setup(granted, id != null, id != null && id == selected,
            prefs.getBoolean("asked", false) && !granted && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO))
    }

    private fun askForMic() {
        if (setup.micNeedsSettings) startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + packageName)))
        else {
            prefs.edit().putBoolean("asked", true).apply()
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    override fun onResume() {
        super.onResume(); refresh()
        requestProviderStateRefresh(this)
        ThemeChoice.applySystemBars(this)
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // The provider pages' never-send flags follow the foreground only.
        if (!hasFocus) { ly.anoma.hex.cleanup.AiCleanupPageState.showing = false; ly.anoma.hex.onlinedictation.OnlineDictationPageState.showing = false }
        if (!hasFocus) return
        ThemeChoice.applySystemBars(this)
        refresh()
        // Android asks for two steps (turn Text on, then pick it); this saves the second tap. Android only shows
        // the picker to the window it already treats as focused, which it learns just after this call.
        if (enabling && page == 1) {
            enabling = false
            if (setup.enabled && !setup.chosen) window.decorView.postDelayed({
                if (hasWindowFocus() && page == 1 && !setup.chosen) imm.showInputMethodPicker()
            }, 300)
        }
    }
    override fun onStop() {
        ly.anoma.hex.cleanup.AiCleanupPageState.showing = false; ly.anoma.hex.onlinedictation.OnlineDictationPageState.showing = false
        super.onStop()
    }
    override fun onPause() {
        ly.anoma.hex.cleanup.AiCleanupPageState.showing = false; ly.anoma.hex.onlinedictation.OnlineDictationPageState.showing = false
        super.onPause()
    }
    override fun onDestroy() { contentResolver.unregisterContentObserver(changed); super.onDestroy() }
}

@Composable
internal fun HexTheme(content: @Composable () -> Unit) {
    val ink = colorResource(R.color.ink)
    val page = colorResource(R.color.page)
    // The stored choice is the source of truth; the system only fills in when none is stored.
    // Keyboard › Appearance › Theme writes the same setup store, so listen for it and redraw at once
    // (ThemeChoice.apply also sets the platform night mode, which carries the choice to the IME).
    val themeContext = androidx.compose.ui.platform.LocalContext.current
    var themeRevision by remember { mutableIntStateOf(0) }
    DisposableEffect(themeContext) {
        val store = themeContext.getSharedPreferences("setup", android.content.Context.MODE_PRIVATE)
        val changed = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> themeRevision++ }
        store.registerOnSharedPreferenceChangeListener(changed)
        onDispose { store.unregisterOnSharedPreferenceChangeListener(changed) }
    }
    val darkNow = remember(themeRevision) { ThemeChoice.effectiveDark(themeContext) }
    SideEffect { (themeContext as? Activity)?.let(ThemeChoice::applySystemBars) }
    val scheme = if (darkNow) darkColorScheme() else lightColorScheme()
    MaterialTheme(typography = hexTypography, colorScheme = scheme.copy(
        primary = colorResource(R.color.ink), onPrimary = colorResource(R.color.page),
        surface = page, background = page, onSurface = ink, onBackground = ink,
        onSurfaceVariant = colorResource(R.color.quiet), surfaceVariant = colorResource(R.color.sheet),
        outline = colorResource(R.color.rule)), content = content)
}

/** Caps for saved-instance-state text: generous for a pad, bounded for the save bundle. */
private const val PRACTICE_MAX_CHARS = 10_000

/** Home: the practice pad. A large plain writing area that takes focus (and opens the keyboard) at once
 * once setup is complete; the text is never saved. Unfinished setup or a missing speech model shows as
 * the one action that fixes it. */
@Composable
private fun PracticePad(setup: Setup, speech: SpeechPreferences, typing: TypingPreferences,
                        model: ModelStore.State, setupModel: SpeechId, ask: () -> Unit,
                        enable: () -> Unit, choose: () -> Unit, rowAction: () -> Unit,
                        openSettings: () -> Unit, openSetup: () -> Unit, openChat: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    // Kept through rotation and theme recreation in saved instance state only (never storage),
    // capped so a very long text cannot overflow the save bundle.
    var text by rememberSaveable { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    var labelRevision by remember { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> labelRevision++ }
        val stores = listOf("typing", "speech", "ai_cleanup", "online_dictation").map { context.getSharedPreferences(it, android.content.Context.MODE_PRIVATE) }
        stores.forEach { it.registerOnSharedPreferenceChangeListener(listener) }
        onDispose { stores.forEach { it.unregisterOnSharedPreferenceChangeListener(listener) } }
    }
    val languageLabel = remember(labelRevision) { localizedLanguageName(context, speech.typingDictation) }
    val chosenCount = remember(labelRevision) { speech.chosenLanguages.size }
    val providerCacheVersion by ProviderStateCache.changes.collectAsState()
    LaunchedEffect(labelRevision) { requestProviderStateRefresh(context) }
    Surface(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            val density = LocalDensity.current
            var headerPx by remember { mutableIntStateOf(0) }
            var footerPx by remember { mutableIntStateOf(0) }
            val fieldMinHeight = practiceFieldHeight(maxHeight,
                with(density) { headerPx.toDp() }, with(density) { footerPx.toDp() })
        Column(Modifier.fillMaxSize().widthIn(max = 520.dp).verticalScroll(rememberScrollState())) {
            Column(Modifier.fillMaxWidth().onSizeChanged { headerPx = it.height }) {
            Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(16.dp))
                Icon(painterResource(R.drawable.hex_mark), null, Modifier.size(26.dp),
                    tint = colorResource(R.color.ink))
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                ThemeButton()
                IconButton(onClick = { keyboard?.hide(); openSettings() }, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.practice_settings),
                        Modifier.size(24.dp), tint = colors.onSurface)
                }
            }
            Box(Modifier.padding(horizontal = 24.dp)) { PracticeSectionLabel(stringResource(R.string.practice_label) + "  /  " + languageLabel) }
            }
            val focus = remember { FocusRequester() }
            val windowFocused = LocalWindowInfo.current.isWindowFocused
            LaunchedEffect(windowFocused, setup.ready) {
                if (windowFocused && setup.ready) { focus.requestFocus(); keyboard?.show() }
            }
            BasicTextField(value = text, onValueChange = { text = it.take(PRACTICE_MAX_CHARS) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp)
                    .heightIn(min = fieldMinHeight).focusRequester(focus),
                textStyle = TextStyle(color = colors.onSurface, fontFamily = inter, fontSize = 30.sp,
                    lineHeight = 40.sp, letterSpacing = (-0.8).sp),
                cursorBrush = SolidColor(colorResource(R.color.ink)),
                decorationBox = { field ->
                    Box {
                        if (text.isEmpty()) Column {
                            Text(stringResource(practicePlaceholderRes(setup.chosen)),
                                color = colors.onSurfaceVariant, fontSize = 30.sp, lineHeight = 40.sp)
                            Text(stringResource(R.string.practice_placeholder_sub),
                                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(top = 4.dp))
                        }
                        field()
                    }
                },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.None))
            Column(Modifier.fillMaxWidth().onSizeChanged { footerPx = it.height }) {
            // A first dictation in the pad is confirmed from the completed dictation's actual engine:
            // the built-in model's note only when it really wrote it; otherwise (or when unknown) just
            // that dictation worked, with no guessed attribution.
            val before = remember { lastDictation.value }
            val last by lastDictation.collectAsState()
            var completed by remember { mutableStateOf<DictationTimes?>(null) }
            LaunchedEffect(last) {
                val dictation = last
                if (dictation != null && dictation !== before && dictation.place == DictationPlace.Keyboard && dictation.insertedMs != null)
                    completed = dictation
            }
            val note = when (completed?.let { practiceNoteKind(it.usedModel, model) }) {
                PracticeNoteKind.BuiltInLoading -> stringResource(R.string.setup_try_built_in_loading,
                    (model as? ModelStore.State.Loading)?.percent ?: 0)
                PracticeNoteKind.BuiltInReady -> stringResource(R.string.setup_try_built_in_ready)
                PracticeNoteKind.BuiltIn -> stringResource(R.string.setup_try_built_in)
                PracticeNoteKind.Done -> stringResource(R.string.setup_try_done)
                null -> null
            }
            if (note != null) Text(note, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
            val privacyState = remember(labelRevision, providerCacheVersion) { privacyLineStateOf(context) }
            if (privacyState.sends()) {
                // While anything is sent off this phone, its line sits above "Try a practice chat"
                // where the keyboard cannot cover it, in place of the space-bar hint.
                Row(Modifier.padding(horizontal = 24.dp, vertical = 4.dp), verticalAlignment = Alignment.Top) {
                    Icon(painterResource(R.drawable.ic_external), null, Modifier.size(16.dp).padding(top = 2.dp),
                        tint = colors.onSurface)
                    Spacer(Modifier.width(8.dp))
                    Text(privacyLine(context), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            } else if (privacyState is PrivacyLine.Unresolved) {
                // A switch is on but its state has not resolved yet: reserve the claim's line, make no claim.
                Row(Modifier.padding(horizontal = 24.dp, vertical = 4.dp), verticalAlignment = Alignment.Top) {
                    Spacer(Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(RESERVED_CLAIM, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            } else if (privacyState is PrivacyLine.Paused) {
                // Temporarily unavailable: no local claim and no sending claim now.
                Row(Modifier.padding(horizontal = 24.dp, vertical = 4.dp), verticalAlignment = Alignment.Top) {
                    Text(privacyLine(context), color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall)
                }
            } else if (showsSpaceSwitchHint(chosenCount)) {
                Text(stringResource(R.string.practice_hint_space), color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 24.dp))
            }
            Row(Modifier.fillMaxWidth().clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = openChat)
                .heightIn(min = 48.dp).padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.try_in_chat), fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f))
                Text("›", color = colors.onSurfaceVariant, fontSize = 22.sp)
            }
            // One action when setup is unfinished or the chosen speech model is missing.
            val actionLabel = when {
                !setup.ready -> stringResource(setup.next.label)
                model == ModelStore.State.Available -> stringResource(R.string.model_download) + " " + speechModelStore(setupModel, speech.spoken).megabytes + " MB"
                model == ModelStore.State.WaitingForWifi -> stringResource(R.string.model_use_mobile_data)
                model is ModelStore.State.Retry -> stringResource(R.string.model_try_again)
                else -> null
            }
            if (actionLabel != null) {
                Button(onClick = {
                    when {
                        !setup.ready -> when (setup.next) {
                            Next.Microphone, Next.MicrophoneSettings -> ask()
                            Next.Keyboard -> enable()
                            Next.Choose -> choose()
                            Next.Try -> openSetup()
                        }
                        else -> rowAction()
                    }
                }, shape = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colorResource(R.color.ink),
                        contentColor = colorResource(R.color.page)),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).height(56.dp)) {
                    Text(actionLabel, style = MaterialTheme.typography.titleMedium)
                }
                if (model is ModelStore.State.Loading || model == ModelStore.State.WaitingForWifi) {
                    TextButton(onClick = { speechModelStore(setupModel, speech.spoken).cancel(context) },
                        modifier = Modifier.padding(horizontal = 24.dp)) {
                        Text(stringResource(R.string.models_cancel_download))
                    }
                }
            }
            Row(Modifier.padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.Top) {
                if (privacyState is PrivacyLine.BothOff) {
                    Icon(painterResource(R.drawable.ic_lock), null,
                        Modifier.size(16.dp).padding(top = 2.dp), tint = colors.onSurface)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(privacyLine(context), color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall)
                        Text(stringResource(R.string.practice_never_saved), color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    // Sends, or unresolved (whose reserved placeholder sits above): no local claim here.
                    Column {
                        Text(stringResource(R.string.practice_never_saved), color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            }
        }
        }
    }
}



/** The theme button on Home, Settings and Chat: a moon in light, a sun in dark. The theme follows
 * the system until tapped; then the choice is stored and also applies to the keyboard. */
@Composable
internal fun ThemeButton() {
    val context = LocalContext.current
    val dark = ThemeChoice.effectiveDark(context)
    IconButton(onClick = {
        ThemeChoice.toggle(context)
        (context as? Activity)?.recreate()
    }, modifier = Modifier.size(48.dp)) {
        Icon(painterResource(if (dark) R.drawable.ic_sun else R.drawable.ic_moon),
            stringResource(if (dark) R.string.theme_to_light else R.string.theme_to_dark), Modifier.size(24.dp),
            tint = MaterialTheme.colorScheme.onSurface)
    }
}

/** Chat: a small local practice screen. The samples are on screen only, the field types with the
 * keyboard, and Send adds a bubble on screen. Nothing is sent anywhere or saved. */
@Composable
private fun ChatPad(setup: Setup, back: () -> Unit, openSettings: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var draft by rememberSaveable { mutableStateOf("") }
    var sent by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused, setup.ready) {
        if (windowFocused && setup.ready) { focus.requestFocus(); keyboard?.show() }
    }
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().fillMaxHeight().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { keyboard?.hide(); back() }, modifier = Modifier.size(48.dp)) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back), Modifier.size(24.dp),
                            tint = colors.onSurface)
                    }
                    Box(Modifier.size(42.dp).background(colorResource(R.color.sheet),
                        androidx.compose.foundation.shape.CircleShape), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.chat_name).take(1), color = colorResource(R.color.ink),
                            fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.chat_name), style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f))
                    ThemeButton()
                    IconButton(onClick = { keyboard?.hide(); openSettings() }, modifier = Modifier.size(48.dp)) {
                        Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.practice_settings),
                            Modifier.size(24.dp), tint = colors.onSurface)
                    }
                }
                HorizontalDivider(color = colors.outline)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ChatBubble(stringResource(R.string.chat_incoming_1), mine = false)
                    ChatBubble(stringResource(R.string.chat_mine_1), mine = true)
                    ChatBubble(stringResource(R.string.chat_incoming_2), mine = false)
                    sent.forEach { ChatBubble(it, mine = true) }
                }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f).border(1.dp, colors.outline, RoundedCornerShape(24.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp)) {
                        BasicTextField(value = draft, onValueChange = { draft = it.take(ChatCaps.MAX_BUBBLE_CHARS) },
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                            textStyle = TextStyle(color = colors.onSurface, fontFamily = inter, fontSize = 16.sp,
                                lineHeight = 22.sp),
                            cursorBrush = SolidColor(colorResource(R.color.ink)),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences,
                                imeAction = ImeAction.None), maxLines = 3)
                    }
                    Box(Modifier.size(48.dp).clickable(role = androidx.compose.ui.semantics.Role.Button) {
                        if (draft.isNotBlank()) { sent = ChatCaps.append(sent, draft); draft = "" }
                    }.background(colorResource(R.color.ink).copy(alpha = if (draft.isBlank()) 0.38f else 1f), androidx.compose.foundation.shape.CircleShape),
                        contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.ic_action_send), stringResource(R.string.chat_send_label),
                            Modifier.size(22.dp), tint = colorResource(R.color.page))
                    }
                }
            }
        }
    }
}

@Composable private fun ChatBubble(text: String, mine: Boolean) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        Box(Modifier.widthIn(max = 320.dp).background(
            colorResource(if (mine) R.color.modifier else R.color.sheet),
            RoundedCornerShape(topStart = 19.dp, topEnd = 19.dp,
                bottomStart = if (mine) 19.dp else 5.dp, bottomEnd = if (mine) 5.dp else 19.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(text, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun SetupScreen(setup: Setup, go: (Int) -> Unit, ask: () -> Unit, enable: () -> Unit, choose: () -> Unit,
                        model: ModelStore.State, setupModel: SpeechId, rowAction: () -> Unit,
                        typing: TypingPreferences, language: PhoneLanguage) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().fillMaxHeight().safeDrawingPadding().padding(horizontal = 24.dp)) {
                Row(Modifier.fillMaxWidth().height(64.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.hex_mark), null, Modifier.size(26.dp),
                        tint = colorResource(R.color.ink))
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                }
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    // Moves to the practice pad by itself once the last step is done here (not on Back).
                    var wasReady by remember { mutableStateOf(setup.ready) }
                    LaunchedEffect(setup.ready) {
                        if (setup.ready && !wasReady) { delay(800); go(2) }
                        wasReady = setup.ready
                    }
                    Spacer(Modifier.height(20.dp))
                    OnDevice()
                    Spacer(Modifier.height(14.dp))
                    Heading(stringResource(R.string.setup_title))
                    Detail(stringResource(R.string.setup_detail))
                    Spacer(Modifier.height(8.dp))
                    Column(Modifier.fillMaxWidth()) {
                        SetupRow(stringResource(R.string.setup_microphone), stringResource(
                            if (setup.micNeedsSettings) R.string.setup_microphone_blocked else R.string.setup_microphone_note), setup.mic)
                        HorizontalDivider(color = colors.outline)
                        SetupRow(stringResource(R.string.setup_keyboard), stringResource(when {
                            setup.chosen -> R.string.setup_keyboard_chosen
                            setup.enabled -> R.string.setup_keyboard_enabled
                            else -> R.string.setup_keyboard_off
                        }), setup.chosen)
                        HorizontalDivider(color = colors.outline)
                        ModelRow(setupModel, speechModelStore(setupModel, language.spoken), model, rowAction)
                        HorizontalDivider(color = colors.outline)
                        SetupRow(stringResource(R.string.settings_dictation_language), languageNote(language), false)
                    }
                    // Said before Android's own warning, which every keyboard gets, so it isn't a surprise.
                    if (setup.next == Next.Keyboard) Detail(stringResource(R.string.setup_keyboard_warning))
                    Spacer(Modifier.height(16.dp))
                }
                val next = setup.next
                Button(onClick = {
                    when (next) {
                        Next.Microphone, Next.MicrophoneSettings -> ask()
                        Next.Keyboard -> enable()
                        Next.Choose -> choose()
                        Next.Try -> go(2)
                    }
                }, shape = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colorResource(R.color.ink),
                        contentColor = colorResource(R.color.page)),
                    modifier = Modifier.fillMaxWidth().height(56.dp)) {
                    Text(stringResource(next.label), style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { go(2) }, modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.setup_skip))
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

/** The design's section label: a short rule in the ink colour, then small uppercase accent type. */
@Composable
internal fun PracticeSectionLabel(text: String) {
    Column(Modifier.padding(horizontal = 0.dp).padding(top = 12.dp, bottom = 4.dp)) {
        Spacer(Modifier.fillMaxWidth().height(2.dp).background(colorResource(R.color.ink)))
        Spacer(Modifier.height(10.dp))
        Text(text.uppercase(), color = colorResource(R.color.ink), fontSize = 13.sp,
            lineHeight = 17.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp,
            modifier = Modifier.padding(bottom = 4.dp))
    }
}

@Composable private fun Heading(text: String) = Text(text, fontSize = 36.sp, lineHeight = 42.sp,
    letterSpacing = (-1.2).sp, fontWeight = FontWeight.Bold)

@Composable private fun Detail(text: String) {
    Spacer(Modifier.height(10.dp))
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
}

@Composable private fun SetupRow(title: String, note: String, ready: Boolean) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        if (ready) Text(stringResource(R.string.setup_ready), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 12.dp))
    }
}

/** "Speech on this phone", as the welcome page had it. */
@Composable private fun OnDevice() {
    Row(Modifier.heightIn(min = 32.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(4.dp))
        .padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(13.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.setup_on_device), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** The language row's line: what Automatic dictates in and why, or the language chosen in Settings. */
@Composable private fun languageNote(language: PhoneLanguage): String {
    val ctx = LocalContext.current
    val spoken = localizedLanguageName(ctx, language.spoken)
    val others = language.others.map { localizedLanguageName(ctx, it) }
    return when {
        language.listensAmong.isNotEmpty() -> language.listensAmong.joinToString(stringResource(R.string.language_list_separator)) { localizedLanguageName(ctx, it) }
        !language.automatic -> spoken
        language.unsupported != null -> stringResource(R.string.setup_language_unsupported, spoken, language.unsupported)
        others.size >= 2 -> stringResource(R.string.setup_language_first, spoken, stringResource(R.string.setup_language_or, others[0], others[1]))
        others.size == 1 -> stringResource(R.string.setup_language_first, spoken, others[0])
        else -> stringResource(R.string.setup_language_phone, spoken)
    }
}

/** What practice says after a completed keyboard dictation: the built-in note only when the
 * completed dictation's actual model is the built-in Whisper Tiny; otherwise (including when
 * the engine is unavailable) just that dictation worked, with no attribution. Pure. */
internal enum class PracticeNoteKind { Done, BuiltIn, BuiltInLoading, BuiltInReady }

internal fun practiceNoteKind(usedModel: SpeechId?, model: ModelStore.State): PracticeNoteKind =
    if (usedModel == SpeechId.Tiny) when (model) {
        is ModelStore.State.Loading -> PracticeNoteKind.BuiltInLoading
        ModelStore.State.Ready -> PracticeNoteKind.BuiltInReady
        else -> PracticeNoteKind.BuiltIn
    } else PracticeNoteKind.Done

/** The speech model's state in a few words, the same in setup and in Settings. */
@Composable internal fun modelStatus(state: ModelStore.State) = when (state) {
    ModelStore.State.Ready -> stringResource(R.string.model_ready)
    ModelStore.State.Available -> stringResource(R.string.model_available)
    is ModelStore.State.Retry -> stringResource(when (state.problem) {
        ModelStore.Problem.Connection -> R.string.model_no_connection
        ModelStore.Problem.Space -> R.string.model_no_space
        ModelStore.Problem.Server -> R.string.model_stopped
    })
    is ModelStore.State.Loading -> stringResource(R.string.model_loading, state.percent)
    ModelStore.State.WaitingForWifi -> stringResource(R.string.model_waiting_wifi)
}
internal fun modelAction(state: ModelStore.State) = when (state) {
    ModelStore.State.Available -> R.string.model_download
    is ModelStore.State.Retry -> R.string.model_try_again
    ModelStore.State.WaitingForWifi -> R.string.model_use_mobile_data
    else -> null
}

@Composable private fun ModelRow(model: SpeechId, store: ModelStore, state: ModelStore.State, download: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 54.dp)) {
            Column(Modifier.weight(1f)) {
                Text(model.title, fontWeight = FontWeight.Medium)
                Text("${store.megabytes} MB · " + if (state == ModelStore.State.Available && model == SpeechId.Nano) stringResource(R.string.models_recommended) else modelStatus(state),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
        modelAction(state)?.let { TextButton(onClick = download) { Text(stringResource(it)) } }
        val context = LocalContext.current
        if (state is ModelStore.State.Loading || state == ModelStore.State.WaitingForWifi)
            TextButton(onClick = { store.cancel(context) }) { Text(stringResource(R.string.models_cancel_download)) }
        if (state is ModelStore.State.Loading) LinearProgressIndicator(progress = { state.percent / 100f },
            modifier = Modifier.fillMaxWidth(), trackColor = MaterialTheme.colorScheme.outline)
    }
}
