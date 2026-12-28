package ly.anoma.hex.keyboard

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.provider.UserDictionary
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import android.inputmethodservice.InputMethodService
import android.util.Size
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import android.widget.inline.InlinePresentationSpec
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import kotlin.math.roundToInt
import ly.anoma.hex.BuildConfig
import ly.anoma.hex.MainActivity
import ly.anoma.hex.cleanup.AiCleanupSettings
import ly.anoma.hex.cleanup.AiCleanupSnapshot
import ly.anoma.hex.cleanup.CleanupConfig
import ly.anoma.hex.cleanup.CleanupCoordinator
import ly.anoma.hex.cleanup.CleanupFailure
import ly.anoma.hex.cleanup.CleanupGate
import ly.anoma.hex.cleanup.CleanupUrls
import ly.anoma.hex.cleanup.HttpCleanupTransport
import ly.anoma.hex.cleanup.CleanupDeliveryNotice
import ly.anoma.hex.cleanup.cleanupDeliveryNotice
import ly.anoma.hex.onlinedictation.ONLINE_FAILED_NOTE
import ly.anoma.hex.onlinedictation.OnlineDictationSettings
import ly.anoma.hex.onlinedictation.OnlineSnapshot
import ly.anoma.hex.onlinedictation.OnlineSpeech
import ly.anoma.hex.speech.DictationText
import ly.anoma.hex.R
import ly.anoma.hex.diagnostics.Diagnostics
import ly.anoma.hex.language.LanguagePacks
import ly.anoma.hex.speech.LOW_MEMORY_NOTE
import ly.anoma.hex.speech.MIC_MUTED_NOTE
import ly.anoma.hex.speech.LocalSpeech
import ly.anoma.hex.speech.DictationFixStore
import ly.anoma.hex.speech.DictationPlace
import ly.anoma.hex.speech.MicCapture
import ly.anoma.hex.speech.Signature
import ly.anoma.hex.speech.SpeechPhase
import ly.anoma.hex.speech.SpeechOptions
import ly.anoma.hex.speech.SpeechModel
import ly.anoma.hex.speech.SpeechPreferences
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.speech.keepAwake
import ly.anoma.hex.speech.swipeUnreadableIn
import ly.anoma.hex.speech.typingLayout
import ly.anoma.hex.typing.AdaptiveTouchStore
import ly.anoma.hex.typing.FastTaps
import ly.anoma.hex.typing.ImportedWords
import ly.anoma.hex.typing.PersonalDictionary
import ly.anoma.hex.typing.PersonalWords
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingPreferences
import ly.anoma.hex.updates.Updates

internal fun themeRebuildAllowed(phase: SpeechPhase, held: Boolean): Boolean =
    !(held && (phase == SpeechPhase.Opening || phase == SpeechPhase.Listening))

/** Dictation's notes arrive from MicCapture as English sentences: the ones a person sees, in the phone's
 * language (one not listed here shows as it is). */
internal fun Context.speechNote(note: String?) = when (note) {
    "Allow the microphone in Hex" -> getString(R.string.keyboard_hint_microphone)
    "Microphone unavailable. Try again." -> getString(R.string.keyboard_note_microphone)
    "Couldn’t transcribe. Try again." -> getString(R.string.keyboard_note_transcribe)
    "No speech heard" -> getString(R.string.keyboard_note_no_speech)
    MIC_MUTED_NOTE -> getString(R.string.keyboard_note_mic_muted)
    "Speech model unavailable" -> getString(R.string.keyboard_note_model)
    "Stopped at 1 minute" -> getString(R.string.keyboard_note_minute)
    LOW_MEMORY_NOTE -> getString(R.string.keyboard_note_low_memory)
    ONLINE_FAILED_NOTE -> getString(R.string.online_dictation_failed_local)
    else -> note
}

/** The input method: the editor's lifecycle, the views and dictation. Typing lives in [KeyboardEngine]. */
class HexKeyboard : InputMethodService() {
    private var view: KeyboardView? = null
    /** Labs › Keyboard › Voice-only mode's bar, in place of the keyboard while the voice subtype is current. */
    private var bar: VoiceBarView? = null
    /** The subtype the system last announced; a fresh bind may announce none, so [subtypeMode] asks the manager. */
    private var currentSubtype: InputMethodSubtype? = null
    /** The bar asked to go back for this dictation: its note won't ask again, and only ✕ forces a retry. */
    private var left = false
    /** Posted after a failed dictation's note, so the note is read before the keyboard comes back. */
    private val pendingLeave = Runnable { leaveVoiceOnly() }
    /** The current subtype's mode, "voice" for Labs › Keyboard › Voice-only mode's subtype. */
    private fun subtypeMode(): String? {
        val manager = getSystemService(InputMethodManager::class.java).currentInputMethodSubtype
        if (manager != null) currentSubtype = manager
        return (manager ?: currentSubtype)?.mode
    }
    /** The bar's mode, asked only while the lab is on: with it off the system query never runs. */
    private fun voiceOnly(subtype: InputMethodSubtype? = null) =
        feedback.voiceOnly && VoiceOnly.shows(true, subtype?.mode ?: subtypeMode())
    /** Labs › Keyboard › Voice bar from the Hex menu: the menu's Voice only collapsed the keys for this showing. */
    private var collapsed = false
    /** What the input view should be: null for the keys, false for the voice subtype's bar, true for the collapsed bar.
     * The voice subtype's bar wins, and a password field always gets its keys. */
    private fun barKind(subtype: InputMethodSubtype? = null): Boolean? = when {
        voiceOnly(subtype) -> false
        VoiceOnly.collapses(feedback.voiceBarFromMenu, collapsed, engine.secure) -> true
        else -> null
    }
    /** Whether a new showing starts as the collapsed bar (Labs › Keyboard › Open as the voice bar). */
    private fun opensCollapsed() = VoiceOnly.opensCollapsed(feedback.voiceBarFromMenu, feedback.voiceBarFirst)
    private lateinit var capture: MicCapture
    /** AI clean-up's settings, read into a snapshot at each keyboard dictation's start. */
    private val aiCleanupSettings by lazy { AiCleanupSettings(applicationContext) }
    /** Online dictation's settings, read into a snapshot at each keyboard dictation's start. */
    private val onlineDictationSettings by lazy { OnlineDictationSettings(applicationContext) }
    /** The keyboard's recognizer: online dictation first when its snapshot allows it, else the local model
     * (which is also every other place's recognizer, unchanged). Only the keyboard submits online attempts:
     * Home, Quick Settings, speech requests and the recognizer never attach a snapshot. */
    private val onlineSpeech by lazy {
        OnlineSpeech(applicationContext, eligibleNow = { onlineEligibleNow() })
    }
    /** AI clean-up attempts on their own executor, delivered in spoken order (see CleanupCoordinator).
     * Only the keyboard submits: Home, Quick Settings, speech requests and the recognizer never do. */
    private val cleanupCoordinator by lazy {
        CleanupCoordinator(HttpCleanupTransport, poster = { r -> main.post(r) }).also { coordinator ->
            coordinator.onActiveChanged = { main.post { refreshCleanupStrip() } }
        }
    }
    /** A cleaned dictation's "Use original" offer: the original (already signed when [signature]),
     * shaped by the engine on the swap exactly as it would have gone in. */
    private class UseOriginal(val text: String, val language: String, val signature: Boolean,
                              val heard: String, val learn: Boolean)
    private var useOriginalOffer: UseOriginal? = null
    /** The strip notice clean-up itself is showing now, so refreshes can give the line back. */
    private var cleanupNotice: StripNotice? = null
    private val expireUseOriginal = Runnable {
        useOriginalOffer = null
        val strip = view
        strip?.cleanedUp(false, null)
        if (strip != null && strip.shownNotice === cleanupNotice) { strip.notice(null); cleanupNotice = null }
    }
    /** The field dictations are spoken in, so a text only ever goes back into its own. */
    private val field = DictationField()
    internal val preferences by lazy { SpeechPreferences(this) }
    /** Labs › Learn from my fixes: the word pairs, their counts and when each was last made, and the
     * tracker's reports. */
    private val fixes by lazy { DictationFixStore(this) }
    internal var nextEnglish: Boolean? = null
    /** The routes the dictation in flight was started with (audio and text), for the listening panel. */
    private var route = DictationRoute(null, null)
    internal fun dictationRoute() = route
    /** The dictation in flight is push-to-talk (started by holding its key): the strip stays calm
     * (language + talk key only) until the key lifts. Tap-to-talk leaves this false, so its
     * finish and cancel stay visible. Cleared when the dictation ends. */
    @Volatile internal var pushToTalk = false
    /** The options the dictation in flight started with: its language decides mid-sentence case. */
    internal val feedback by lazy { TypingPreferences(this) }
    /** The layout the keys draw: the pinned one, unless it is a Labs layout (العربية, 한국어) whose switch is off
     * (it stays pinned, so turning the lab back on restores it), else the dictation language's own, else English's. */
    internal val layoutLanguage get() = feedback.typingLayoutFor(preferences.typingDictation.layout)
    /** The keys' typing model, or none when the layout is only English's stand-in for a dictation language
     * without one: English keys and accents, but no English next words or autocorrections for its text. A pinned
     * العربية or 한국어 reads like Русский: no model of its own, and nothing English in its place. An installed
     * language pack replaces the stand-in when its language is the typing language (Polish today). */
    private fun installedPack() = LanguagePacks.activePack(this, feedback, preferences)
    internal val typingLanguage get() = installedPack()?.languageTag ?: if (feedback.chosenTyping != null)
        typingLayout(null, preferences.typingDictation)?.layoutCode
        else typingLayout(feedback.pinnedLayout, preferences.spoken)?.layoutCode
    // Android's personal dictionary is read off the main thread, and again whenever it changes.
    private val words = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue(),
        { Thread(it, "Hex personal words") }, ThreadPoolExecutor.DiscardPolicy())
    private val dictionaryChanged = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            engine.personalWordsChanged()
            // Labs › Keyboard › Learn new words: once the dictionary is read back (the reloads above run first on the
            // same thread), what it holds decides; a word removed in Android's settings can be learned again.
            words.execute { added.clear() }
        }
    }
    internal val engine by lazy {
        KeyboardEngine(InputConnectionTarget(this), feedback, { layoutLanguage }, { typingLanguage },
            { language ->
                val pack = installedPack()?.takeIf { it.languageTag == language }
                SpatialDecoder(if (pack != null) TypingModel.packed(assets, pack.modelFile, language)
                    else TypingModel.sharedAsset(assets, language))
            },
            readPersonal = { PersonalWords.read(contentResolver, it, if (feedback.importedWords) ImportedWords.read(this) else emptyList()) },
            background = words,
            emoji = EmojiWords(assets, words),
            adaptiveTouch = { if (feedback.adaptiveTouch) AdaptiveTouchStore.get(this) else null },
            fastTaps = { if (feedback.fastTaps) FastTaps(feedback.fastTapsGain) { feedback.fastTapsGain = it } else null },
            swipeUnavailable = ::swipeUnavailable,
            learnWord = ::learnWord,
            packLayout = { installedPack()?.layout },
            allowsAutocorrect = { language -> installedPack()?.takeIf { it.languageTag == language }?.capabilities?.autocorrect ?: true })
    }
    /** Labs › Keyboard › Emoji search's index, read the first time a search opens. */
    internal val emojiSearchIndex by lazy { EmojiSearchIndex(assets, words) }
    private val themeChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "theme") main.post { rebuildThemeIfChanged() }
    }
    /** The catalogued/installed language packs changed (activation or removal): drop old pack decoders and
     * reconfigure the keyboard from the new choice. */
    private val packsChanged = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        val language = LanguagePacks.packChangedLanguage(prefs, key)
            ?: return@OnSharedPreferenceChangeListener
        Handler(Looper.getMainLooper()).post { engine.languagePackChanged(language) }
    }
    private val typingChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == TypingPreferences.SUGGEST_SWEAR_WORDS) engine.swearWordsChanged()
        if (key == TypingPreferences.KEY_COLORS || key == TypingPreferences.KEY_COLOR) recolor()
        if (key == TypingPreferences.NUMBER_ROW) engine.numberRowChanged()
        if (key == TypingPreferences.SWIFTKEY_LAYOUT) engine.swiftKeyLayoutChanged()
        if (key == TypingPreferences.COMPACT_GERMAN) engine.compactGermanChanged()
        if (key == TypingPreferences.HUNGARIAN_QWERTY) engine.hungarianQwertyChanged()
        // Labs › Keyboard › Arabic layout: turning it on or off draws العربية's keys, or the layout it falls back to.
        if (key == TypingPreferences.ARABIC_LAYOUT || key == TypingPreferences.KOREAN_LAYOUT) engine.configureTyping()
        if (key == TypingPreferences.LOCAL_CURRENCY) engine.localCurrencyChanged()
        if (key == TypingPreferences.EMOJI_SUGGESTIONS) engine.emojiSuggestionsChanged()
        if (key == TypingPreferences.KEYBOARD_TOOLS) { engine.keyboardToolsChanged(); watchClipboard() }
        if (key == TypingPreferences.TOOLS_BETWEEN_WORDS) engine.keyboardToolsChanged()
        if (key == TypingPreferences.VOICE_ONLY) modeChanged()
        if (key == TypingPreferences.VOICE_BAR_FROM_MENU || key == TypingPreferences.VOICE_BAR_FIRST) {
            collapsed = opensCollapsed(); modeChanged(keepDictation = true)
        }
        if (key == TypingPreferences.PASSWORD_MANAGER_SUGGESTIONS) clearInline()
        if (key == TypingPreferences.HEIGHT || key == TypingPreferences.CUSTOM_HEIGHT ||
            key == TypingPreferences.CUSTOM_HEIGHT_PERCENT || key == TypingPreferences.KEYBOARD_FONT_PERCENT) resize()
        if (key == TypingPreferences.ADAPTIVE_TOUCH) engine.adaptiveTouchChanged()
        if (key == TypingPreferences.FAST_TAPS) engine.fastTapsChanged()
        if (key == TypingPreferences.FAST_TAPS_GAIN) engine.fastTapsGainChanged(feedback.fastTapsGain)
        if (key == TypingPreferences.LETTER_SPACES) engine.letterSpacesChanged()
        if (key == TypingPreferences.SHIFTED_WORDS) engine.shiftedWordsChanged()
        if (key == TypingPreferences.HEX_KEY_LEFT) view?.hexKeySideChanged()
        if (key == TypingPreferences.USE_IMPORTED_WORDS || key == TypingPreferences.IMPORTED_WORDS) engine.personalWordsChanged()
        if (key == TypingPreferences.CLIPBOARD_HISTORY) clipKeeper.sync()
        if (key == TypingPreferences.OFFER_COPIED || key == TypingPreferences.CLIPBOARD_HISTORY ||
            key == TypingPreferences.CLIPBOARD_KEYS) view?.toolsChanged()
    }
    // The strip's Paste tool comes and goes with the clipboard (Labs › Keyboard › Keyboard tools): the
    // listener exists only while the lab is on and the input view is shown.
    private val clipboard by lazy { getSystemService(ClipboardManager::class.java) }
    @Volatile private var hasClip = false
    private val clipboardChanged = ClipboardManager.OnPrimaryClipChangedListener {
        hasClip = clipboard?.hasPrimaryClip() == true
        engine.clipboardChanged()
    }
    private var viewing = false
    private var watchingClipboard = false
    /** Labs › Keyboard › Hardware keyboard: the view built is the strip without keys (or would be if it were built). */
    private var compactShown = false
    /** The keys Hex took in [onKeyDown], so their lift goes with them. */
    private val taken = HashSet<Int>()
    // Labs › Keyboard › Hardware keyboard: the dictation shortcut's Space is down, so its repeats are swallowed even
    // once the modifier is let go first, and whether this press started a dictation that its release finishes (Hold
    // the shortcut to talk).
    private var shortcutDown = false
    private var shortcutHolds = false
    private fun watchClipboard() {
        val watch = viewing && feedback.keyboardTools && bar == null
        if (watch == watchingClipboard) return
        watchingClipboard = watch
        if (watch) {
            hasClip = clipboard?.hasPrimaryClip() == true
            clipboard?.addPrimaryClipChangedListener(clipboardChanged)
        } else clipboard?.removePrimaryClipChangedListener(clipboardChanged)
    }
    internal fun hasClipboard(): Boolean {
        if (!watchingClipboard) hasClip = clipboard?.hasPrimaryClip() == true
        return hasClip
    }
    internal val previewAllowed get() = !engine.secure

    // Labs › Keyboard › Clipboard history: while the lab is on, every copy is looked at as Android announces it,
    // with the keyboard shown or not (Android lets the default keyboard read the clipboard and shows it no notice).
    // Off, the listener is gone and nothing is read.
    private val clipCopied: ClipboardManager.OnPrimaryClipChangedListener =
        ClipboardManager.OnPrimaryClipChangedListener { clipKeeper.copied() }
    private val clipKeeper: ClipboardKeeper = ClipboardKeeper(enabled = { feedback.clipboardHistory },
        listen = { on -> if (on) clipboard.addPrimaryClipChangedListener(clipCopied) else clipboard.removePrimaryClipChangedListener(clipCopied) },
        read = ::keepClip, forget = { ClipboardHistory.deleteAll(this) })
    /** A field is open: copies made in a password field, or one that asks not to be learned from, are not kept. */
    private var inField = false
    private fun keepClip() = ClipboardHistory.copied(this, clipboard.primaryClipDescription, { clipboard.primaryClip },
        secureField = inField && engine.secure, noLearning = inField && !engine.learnsTyping)
    // Expired texts leave the file when they expire, not when someone next looks: a timer for the earliest expiry while
    // this process lives (none while nothing unpinned is kept), and a purge as the keyboard starts and each time it
    // shows. The timer counts only while the phone is awake and never sees a clock moved on, so the screen coming on and
    // a clock change purge too, listened for only while a text waits to expire. No alarm, no permission, nothing that
    // keeps Hex running; if Android has stopped Hex, the next start purges.
    private val expiry = Handler(Looper.getMainLooper())
    private val expire = Runnable { expireClips() }
    private val wakeOrClock = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = expireClips()
    }
    private var awaitingExpiry = false
    private fun expireClips() {
        expiry.removeCallbacks(expire)
        val next = if (feedback.clipboardHistory) ClipboardHistory.purge(this) else null
        if (next != null) expiry.postDelayed(expire, (next - System.currentTimeMillis()).coerceAtLeast(0))
        awaitExpiry(next != null)
        // Labs › Keyboard › Offer what I just copied: a new copy, or one gone, shows in an open strip at once.
        if (feedback.offerCopied) view?.toolsChanged()
    }
    private fun awaitExpiry(await: Boolean) {
        if (await == awaitingExpiry) return
        awaitingExpiry = await
        if (!await) return unregisterReceiver(wakeOrClock)
        val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_TIME_CHANGED) }
        // Registered directly, not through ContextCompat: before Android 13 that needs the
        // DYNAMIC_RECEIVER_NOT_EXPORTED permission the manifest removes, and throws without it. Both actions are
        // protected system broadcasts, so no other app can send them on Android 12 either.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerReceiver(wakeOrClock, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(wakeOrClock, filter)
    }
    /** A text from the Hex menu's Clipboard page goes in as typed; never in a password field. */
    internal fun pasteCopied(text: String) {
        if (engine.secure) return
        // A word being composed (a hardware word, 한국어, Hex Melior's Telex) is finished as text first, so the
        // paste goes in after it instead of over it; [KeyboardEngine.pasted] then forgets it as before.
        engine.pasted()
        if (currentInputConnection?.commitText(text, 1) == true) engine.pasted()
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(ly.anoma.hex.ThemeChoice.configuredContext(newBase))
    }
    /** The darkness the shown keys were built in, so a later theme change rebuilds them (keeping the word). */
    private var viewDark: Boolean? = null
    override fun onCreate() {
        ly.anoma.hex.MinimalUpgrade.runOnce(this)
        ly.anoma.hex.ThemeChoice.apply(this)
        runCatching { androidx.emoji2.text.EmojiCompat.get() }
        // The stored light/dark choice changed (tapped in the app): rebuild the shown keys in
        // the new colours at once, keeping any unfinished word. A held push-to-talk keeps its
        // view under the finger until the finger lifts; the phase change then picks up the theme.
        getSharedPreferences("setup", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(themeChanged)
        setTheme(R.style.HexIme)
        super.onCreate()
        getSharedPreferences("typing", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(typingChanged)
        getSharedPreferences(LanguagePacks.PACK_PREFS, MODE_PRIVATE).registerOnSharedPreferenceChangeListener(packsChanged)
        getSharedPreferences(ly.anoma.hex.cleanup.AiCleanupSettings.FILE, MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(aiCleanupChanged)
        getSharedPreferences(OnlineDictationSettings.FILE, MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(onlineDictationChanged)
        contentResolver.registerContentObserver(UserDictionary.Words.CONTENT_URI, true, dictionaryChanged)
        capture = MicCapture(applicationContext, onlineSpeech, DictationPlace.Keyboard, update = ::showStatus, meter = ::showLevel,
            insert = ::commitSpeech)
        // The lab off is the keyboard it always was: never touch the system's subtype list for it.
        if (feedback.voiceOnly) VoiceOnly.setEnabled(this, true)
        collapsed = opensCollapsed()
        clipKeeper.sync()
        ClipboardHistory.changed = { expiry.post(expire) }
        expireClips()
    }
    override fun onEvaluateFullscreenMode() = false
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        matchNavigationBar()
        // A keyboard attached or folded away, or Android's "Show on-screen keyboard" changed: the strip or the keys.
        if (view != null && compactShown != hardwareStrip()) rebuildView()
        rebuildThemeIfChanged()
    }

    private fun rebuildThemeIfChanged(phase: SpeechPhase = capture.phase) {
        if (view == null || bar != null) return
        val dark = viewDark ?: return
        if (dark == ly.anoma.hex.ThemeChoice.effectiveDark(this)) return
        if (!themeRebuildAllowed(phase, pushToTalk)) return
        rebuildView()
    }

    /** The strip and the keys swapped while the same field stays open ([KeyboardView] built again at once). */
    private fun rebuildView() {
        val old = view ?: return
        old.cancelGestures(); old.reset()
        setInputView(inputView())
        if (!isInputViewShown) return
        engine.configureTyping(keepWord = true); view?.status(capture.phase, idleHint())
        viewing = true; watchClipboard()
        refreshCleanupStrip()
    }

    /** HexIme's navigation bar colour and icon tint reach the window once, in the light or dark mode it was made in;
     * the keys follow a later switch, so the bar under them (Android's back and switcher) is set again to match. */
    private fun matchNavigationBar() {
        val w = window?.window ?: return
        @Suppress("DEPRECATION") // Still the colour Android draws under the IME's back and switcher buttons.
        val themed = ly.anoma.hex.ThemeChoice.configuredContext(this).resources
        w.navigationBarColor = themed.getColor(R.color.keyboard)
        val light = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        w.insetsController?.setSystemBarsAppearance(if (themed.getBoolean(R.bool.light_bars)) light else 0, light)
    }
    override fun onCreateInputView(): View = inputView()

    /** Labs › Keyboard › Hardware keyboard: Android hides the whole input view (mic and strip included) while a
     * physical keyboard is attached, so Hex answers with its strip instead. Any other case is Android's to decide. */
    override fun onEvaluateInputViewShown(): Boolean = hardwareStrip() || super.onEvaluateInputViewShown()

    /** The same for Android's own second check: without it the keys stay hidden even when the input view says it
     * wants to show (the "Show on-screen keyboard" setting is off while a keyboard is attached). */
    override fun onShowInputRequested(flags: Int, configChange: Boolean): Boolean =
        hardwareStrip() || super.onShowInputRequested(flags, configChange)

    /** Whether the showing is Labs › Keyboard › Hardware keyboard's strip: the lab is on, a Bluetooth or USB keyboard
     * is attached, and the person has not asked Android to keep the on-screen keyboard up with it. The voice bar,
     * whose showing is explicit, is never replaced. */
    internal fun hardwareStrip(): Boolean = barKind() == null && HardwareKeyboard.strip(feedback.hardwareKeyboard,
        resources.configuration.keyboard, resources.configuration.hardKeyboardHidden, showImeWithHardKeyboard())

    /** Android's "Show on-screen keyboard" while a physical keyboard is attached: on, the keys are the person's own
     * choice and Hex only reads what is typed. Some makers keep this in their own settings; a read that fails is the
     * off Hex needs. */
    private fun showImeWithHardKeyboard(): Boolean = try {
        // Settings.Secure.SHOW_IME_WITH_HARD_KEYBOARD, which the public SDK doesn't expose.
        Settings.Secure.getInt(contentResolver, "show_ime_with_hard_keyboard", 0) == 1
    } catch (_: RuntimeException) {
        false
    }

    /** The bar for the voice subtype with the lab on, or the collapsed bar, else the full keyboard. */
    private fun inputView(): View {
        bar?.removeCallbacks(pendingLeave)
        val kind = barKind()
        if (kind != null) {
            view = null; engine.surface = null
            viewDark = ly.anoma.hex.ThemeChoice.effectiveDark(this)
            return VoiceBarView(ly.anoma.hex.ThemeChoice.configuredContext(this), ::tapVoice, ::cancelVoiceOnly, collapsed = kind).also { bar = it; left = false }
        }
        bar = null
        val compact = hardwareStrip()
        compactShown = compact
        viewDark = ly.anoma.hex.ThemeChoice.effectiveDark(this)
        return KeyboardView(ly.anoma.hex.ThemeChoice.configuredContext(this), this, compact).also {
            it.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) { viewing = false; watchClipboard() }
            })
            view = it; engine.surface = it
        }
    }

    /** The voice subtype, or its lab, changed under a shown or remembered view: swap it and start dictation.
     * [keepDictation]: collapsing or expanding the keys in the same field, so a dictation going on carries over. */
    private fun modeChanged(subtype: InputMethodSubtype? = null, keepDictation: Boolean = false) {
        // The voice subtype's bar takes over: coming back to Hex's keyboard subtype shows the keys, not the collapsed bar.
        if (voiceOnly(subtype)) collapsed = false
        if (barKind(subtype) == bar?.collapsed) return
        if (view == null && bar == null) return // Nothing shown yet: onCreateInputView picks the mode.
        // Neither mode inherits a dictation started in the other, except the keys and their collapsed bar.
        if (!keepDictation) capture.cancel() else { view?.cancelGestures(); view?.reset() }
        setInputView(inputView())
        if (!isInputViewShown) return
        val voice = bar
        if (voice != null) {
            if (voice.collapsed) { voiceStatus(voice, capture.phase, barText(capture.phase)); viewing = true; watchClipboard() }
            else beginVoice()
        } else {
            // The swapped-in keyboard is shown for the first time: give it what onStartInputView would. Back from the
            // collapsed bar in the same field, a word half-typed before Voice only keeps its suggestions.
            engine.configureTyping(keepWord = keepDictation)
            view?.status(capture.phase, idleHint())
            Updates.keyboardShown(this, engine.secure) { view?.notice(it) }
            viewing = true
            watchClipboard()
            // Only Show keyboard (or the lab going off) offers a dictation waiting from the collapsed bar; the voice
            // subtype coming back to the keys stays as it was.
            if (keepDictation) offerKept()
            refreshCleanupStrip()
        }
    }
    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        currentSubtype = newSubtype
        modeChanged(newSubtype)
    }
    /** Labs › Keyboard › Key colors changed (tried in Hex's own settings, the keyboard may be showing): the keys are
     * built again in the new colours, at once unless a dictation is running; then the next showing has them. */
    private fun recolor() {
        val old = view ?: return
        if (old.colored(feedback.drawnKeyColor) || capture.phase != SpeechPhase.Idle) return
        old.cancelGestures(); old.reset()
        setInputView(inputView())
        if (!isInputViewShown) return
        engine.configureTyping(keepWord = true); view?.status(capture.phase, idleHint())
        viewing = true; watchClipboard()
    }

    /** The field's type as Hex last started in it: an app can change it in place (restarting the same box). */
    private var fieldType = 0 to 0
    private var fieldPackage: String? = null
    private var fieldId = 0
    private var typeChanged = false
    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        typeChanged = restarting && fieldType != attribute.inputType to attribute.imeOptions
        fieldType = attribute.inputType to attribute.imeOptions
        val sameEditor = restarting && inField && capture.phase != SpeechPhase.Idle &&
            !typeChanged && attribute.packageName == fieldPackage && attribute.fieldId == fieldId &&
            !FieldTyping.of(attribute.inputType, attribute.imeOptions).secure &&
            (attribute.fieldId > 0 || (attribute.initialSelStart == engine.selectionStart && attribute.initialSelEnd == engine.selectionEnd))
        fieldPackage = attribute.packageName
        fieldId = attribute.fieldId
        if (!sameEditor) nextEnglish = null
        // Another field never receives an old result: its dictation is kept to offer. An in-place restart on the
        // exact same editor while dictating (Compose recomposition, window resize) preserves the active dictation.
        field.started(attribute.packageName, sameField = sameEditor)
        if (!sameEditor) capture.leave()
        engine.startInput(attribute, keepState = sameEditor)
        // A new field (or this box now a different kind of field) ends any clean-up it made ineligible
        // and any "Use original" from the field before; a same-field restart keeps both.
        if (!sameEditor) { clearUseOriginal(); cleanupCoordinator.abortIneligible() }
        inField = true
        // A field opening resolves both providers' effective state off the main thread: the start of
        // a recording reads only the cached state, treating anything unresolved as not sending.
        onlineDictationSettings.requestStateRefresh()
        aiCleanupSettings.requestStateRefresh()
    }
    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        matchNavigationBar()
        expireClips()
        // A subtype or lab change may have arrived while no view existed: it shows the right one.
        if (voiceOnly()) collapsed = false
        val kind = barKind()
        if (kind != bar?.collapsed || (kind == null && view == null)) setInputView(inputView())
        bar?.takeIf { it.collapsed }?.let {
            // The collapsed bar stays idle in a new field until its Hex key is tapped.
            voiceStatus(it, capture.phase, barText(capture.phase))
            viewing = true; watchClipboard()
            return
        }
        if (bar != null) {
            // A restart after the bar asked to leave (text inserted, or Android's picker standing in for a
            // switch) keeps it idle instead of recording the same field again.
            if (VoiceOnly.startsOnShow(restarting, left)) beginVoice()
            else bar?.let { voiceStatus(it, SpeechPhase.Idle, getString(R.string.voice_only_hint)) }
            viewing = true
            return
        }
        // Settings › Keyboard › Height or Labs › Keyboard › Key colors changed while a dictation ran: the new keys
        // now, before they show. Labs › Keyboard › Hardware keyboard's lab may have changed too: the strip or the keys.
        if (view?.sized(feedback.heightShare, feedback.keyboardFontShare) == false ||
            view?.colored(feedback.drawnKeyColor) == false ||
            (viewDark != null && viewDark != ly.anoma.hex.ThemeChoice.effectiveDark(this)) ||
            (view != null && view?.compact != hardwareStrip())) setInputView(inputView())
        view?.cancelGestures()
        // Another type in the same box: back to its keys, as a new field opens (configureTyping draws them).
        if (typeChanged) view?.closeMenu(configure = false)
        engine.configureTyping()
        view?.status(capture.phase, idleHint())
        // Hex Preview's update line (Play builds have none); never in a password field.
        Updates.keyboardShown(this, engine.secure) { view?.notice(it) }
        if (BuildConfig.DIAGNOSTICS) Diagnostics.keyboardShown(this, info.packageName, engine.secure) { view?.notice(it) }
        viewing = true
        watchClipboard()
        offerKept()
        refreshCleanupStrip()
    }
    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
                                   candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        engine.updateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
    }

    // Android 11's inline autofill suggestions (Labs › Keyboard › Password manager suggestions): the
    // service builds the chips and fills the field when one is tapped; Hex asks for them and lays
    // them out, and never reads one. Off, no request is made, so the system's own autofill dropdown
    // is exactly as before.
    /** A response's inflation still running when the strip moves on is dropped, not shown late. */
    private var inlineGeneration = 0
    /** The strip's inline chips go: a new field, the keyboard hiding, or the lab turning off. */
    private fun clearInline() {
        inlineGeneration++
        view?.inlineSuggestions(emptyList(), emptyList())
    }
    // ViewStyle.Builder.setBackground is internal to androidx.autofill; the style bundle is the
    // documented way password managers render inline chips, as commented where it is built below.
    @SuppressLint("RestrictedApi")
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        // The voice-only bar has no strip to show chips in: asking would put Android in inline mode
        // where nothing shows them, so the system's own autofill UI would never appear either.
        if (!feedback.passwordManagerSuggestions || barKind() != null) return null
        val density = resources.displayMetrics.density
        val strip = (if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
            KeyboardMetrics.STRIP_LANDSCAPE else KeyboardMetrics.STRIP) * density
        val height = InlineAutofill.chipHeight(strip.roundToInt(), density)
        val widths = InlineAutofill.chipWidths(density)
        // Password managers draw their own chip only when the style bundle carries the androidx
        // UiVersions they know; its text follows the strip's. The chip's background is set too,
        // tinted with the key colour: left out, the service draws its own white pill, and the
        // strip's light dark-mode text on it was unreadable (#2888).
        val chip = ViewStyle.Builder().setBackground(
            Icon.createWithResource(this, R.drawable.autofill_chip).setTint(getColor(R.color.key)))
            .build()
        val style = InlineSuggestionUi.newStyleBuilder()
            .setChipStyle(chip)
            .setTitleStyle(TextViewStyle.Builder().setTextColor(getColor(R.color.ink))
                .setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f).build())
            .setSubtitleStyle(TextViewStyle.Builder().setTextColor(getColor(R.color.quiet))
                .setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f).build())
            .build()
        val spec = InlinePresentationSpec.Builder(Size(widths.first, height), Size(widths.last, height))
            .setStyle(UiVersions.newStylesBuilder().addStyle(style).build())
            .build()
        return InlineSuggestionsRequest.Builder(listOf(spec))
            .setMaxSuggestionCount(InlineAutofill.MAX)
            .build()
    }
    /** The service's answer. A tap lets Android fill the field; Hex never reads a login, a code or
     * a card. The unpinned chips fill the scrolling row and the pinned ones sit at its edge. */
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        if (!feedback.passwordManagerSuggestions || barKind() != null) return false
        val strip = view ?: return false
        val suggestions = response.inlineSuggestions
        val split = InlineAutofill.split(suggestions.map { it.info.isPinned })
        // A new answer replaces the old row at once, then each chip appears as its inflation
        // lands: one that never does cannot keep stale chips up or hold back the rest.
        val generation = ++inlineGeneration
        strip.inlineSuggestions(emptyList(), emptyList())
        if (suggestions.isEmpty()) return true
        val views = arrayOfNulls<View>(suggestions.size)
        for (index in suggestions.indices) {
            val suggestion = suggestions[index]
            suggestion.inflate(this, Size(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), mainExecutor) { content ->
                if (generation != inlineGeneration || view !== strip) return@inflate
                views[index] = content
                strip.inlineSuggestions(
                    split.unpinned.mapNotNull { views[it] }, split.pinned.mapNotNull { views[it] })
            }
        }
        return true
    }

    /** The strip's Paste tool: the editor's own paste, so Hex never reads the clipboard itself. */
    internal fun pasteClipboard() {
        if (engine.secure) return
        // As pasteCopied: a composing word is finished first, so the editor's paste cannot replace it.
        engine.pasted()
        if (currentInputConnection?.performContextMenuAction(android.R.id.paste) == true) engine.pasted()
    }
    /** Labs › Keyboard › Clipboard keys' Copy: the selection, or the whole field when nothing is selected, as an ordinary
     * copy (Android 13 and later show their own copied preview), so Clipboard history keeps it by its usual rules.
     * Never in a password field; a field whose text Hex can't read (a terminal's `TYPE_NULL` editor) copies nothing. */
    internal fun copyField() {
        if (engine.secure) return
        val ic = currentInputConnection ?: return
        val text = ClipboardKeys.copied(ic.getSelectedText(0)) {
            ic.getExtractedText(ExtractedTextRequest(), 0)?.text
                ?: "${ic.getTextBeforeCursor(COPY_FALLBACK_CHARS, 0) ?: ""}${ic.getTextAfterCursor(COPY_FALLBACK_CHARS, 0) ?: ""}"
        } ?: return
        clipboard?.setPrimaryClip(ClipData.newPlainText(null, text))
    }
    /** The strip's Settings tool: Hex opens on its Keyboard page, not Home. */
    internal fun openKeyboardSettings() = startActivity(Intent(this, MainActivity::class.java)
        .putExtra(MainActivity.EXTRA_PAGE, MainActivity.PAGE_KEYBOARD)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))

    /** Settings › Keyboard height or Font size changed: the keys are built again at the new size, at once unless a
     * dictation is running (its bar stays until it ends; the next time the keyboard opens has them). */
    private fun resize() {
        val old = view ?: return
        if (old.sized(feedback.heightShare, feedback.keyboardFontShare) || capture.phase != SpeechPhase.Idle) return
        old.cancelGestures(); old.reset()
        setInputView(inputView())
        if (isInputViewShown) { engine.configureTyping(keepWord = true); view?.status(capture.phase, idleHint()) }
    }

    internal fun nextIme() {
        capture.cancel()
        if (!switchToNextInputMethod(false)) getSystemService(InputMethodManager::class.java).showInputMethodPicker()
    }
    private fun idleHint(): String = when {
        engine.secure -> getString(R.string.keyboard_hint_password)
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
            getString(R.string.keyboard_hint_microphone)
        // Labs › Keyboard › Hardware keyboard: the hint names the chord picked, or only the Hex key with none.
        compactShown -> feedback.hardwareShortcut.hint(this)
        else -> getString(R.string.keyboard_hint_hold)
    }
    // Labs › Keyboard › Learn new words: what this process added, touched only on the words thread.
    private val added = HashSet<String>()
    /** Labs › Keyboard › Learn new words: [word] joins Android's personal dictionary off the main thread (the content
     * observer then reads it back), and the strip says so until typing starts; a tap on the line takes it out again. */
    private fun learnWord(word: String, language: String) {
        words.execute {
            // The same word kept twice before the dictionary is read back (its chip tapped again) is added once.
            val key = "$language:${word.lowercase()}"
            if (!added.add(key)) return@execute
            if (!PersonalDictionary.add(this, word, language)) { added.remove(key); return@execute }
            main.post {
                // Another notice (Hex Preview's update line) keeps the line, and this one gives the strip back to its
                // suggestions after a few seconds if no key took it away first.
                val strip = view ?: return@post
                if (strip.shownNotice != null) return@post
                val note = StripNotice(getString(R.string.keyboard_note_learned, word), getString(R.string.keyboard_note_dismiss),
                    tap = { words.execute { PersonalDictionary.remove(contentResolver, word, language); added.remove(key) } },
                    dismiss = {})
                strip.notice(note)
                main.postDelayed({ if (view?.shownNotice === note) view?.notice(null) }, LEARNED_NOTICE_MS)
            }
        }
    }
    /** A swipe in a dictation language without a typing model types nothing: the strip names the language until typing
     * starts, a tap or its ✕ (in place of Hex Preview's update line, which comes back in the next field). */
    private fun swipeUnavailable() {
        val language = ly.anoma.hex.speech.swipeUnreadableLanguage(
            if (feedback.chosenTyping != null) null else feedback.pinnedLayout, preferences.typingDictation) ?: return
        view?.notice(StripNotice(getString(R.string.keyboard_note_swipe,
            ly.anoma.hex.speech.localizedLanguageName(this, language)), getString(R.string.keyboard_note_dismiss),
            tap = {}, dismiss = {}))
    }
    internal fun beginSpeech(): Boolean {
        if (engine.secure || currentInputConnection == null || !capture.canStart ||
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            view?.status(capture.phase, idleHint())
            return false
        }
        engine.clearForDictation()
        val started = startedOptions(preferences.options(nextEnglish))
        route = started.route
        capture.start(started.options, field.current)
        nextEnglish = null
        return true
    }
    internal fun toggleSpeech() = when (capture.phase) {
        // A dictation may start while the one before still transcribes; texts go in in order.
        SpeechPhase.Idle, SpeechPhase.Transcribing -> { beginSpeech(); Unit }
        SpeechPhase.Opening, SpeechPhase.Listening -> finishSpeech()
    }
    internal fun finishSpeech() {
        if (capture.phase == SpeechPhase.Listening || capture.phase == SpeechPhase.Opening) capture.finish()
    }
    /** The microphone's ✕: discards the recording/transcription as before, and also skips a pending
     * clean-up the same way as the strip's skip (original inserted at once, late reply discarded). */
    internal fun cancelSpeech() {
        capture.cancelLatest()
        cleanupCoordinator.head()?.skip()
    }

    /** AI clean-up settings changed (switch, URL, model or key): jobs from older revisions are
     * cancelled and disconnected, their originals inserted once. Not posted: the change must not return
     * with an old request still free to send. */
    private val aiCleanupChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        cleanupCoordinator.cancelStale(aiCleanupSettings.revision())
        aiCleanupSettings.requestStateRefresh()
    }

    /** Online dictation settings changed (switch, URL, model or key): an in-flight request is disconnected
     * at once, so no more audio is sent under stale settings; its decode then rechecks the revision and runs
     * the same audio through the local model. Not posted: the change must not return with a request still
     * free to send. */
    private val onlineDictationChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        onlineSpeech.cancelInFlight()
        onlineDictationSettings.requestStateRefresh()
    }

    /** The bar records as it appears, with [beginSpeech]'s guards: a field or microphone that can't dictate
     * says why in the bar, which keeps its ✕ to go back. */
    private fun beginVoice() {
        val voice = bar ?: return
        voice.removeCallbacks(pendingLeave)
        left = false
        val blocked = when {
            engine.secure -> getString(R.string.keyboard_hint_password)
            currentInputConnection == null -> getString(R.string.voice_only_unavailable)
            !capture.canStart -> getString(R.string.keyboard_note_microphone)
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                getString(R.string.keyboard_hint_microphone)
            else -> null
        }
        if (blocked != null) { voice.status(SpeechPhase.Idle, blocked); return }
        engine.clearForDictation()
        val started = startedOptions(preferences.options(nextEnglish))
        route = started.route
        capture.start(started.options, field.current)
        nextEnglish = null
    }
    /** The bar's ✓: finish the dictation, or start one again after a blocked or failed start. */
    private fun tapVoice() {
        if (bar == null) return
        when (capture.phase) {
            SpeechPhase.Idle -> beginVoice()
            SpeechPhase.Opening, SpeechPhase.Listening -> finishSpeech()
            SpeechPhase.Transcribing -> Unit
        }
    }
    /** Labs › Keyboard › Voice bar from the Hex menu: the menu's Voice only collapses the keys into the bar in this
     * field; the text, the cursor and the field stay, as does a dictation still transcribing. */
    internal fun collapseKeys() {
        if (!feedback.voiceBarFromMenu || engine.secure) return
        collapsed = true
        modeChanged(keepDictation = true)
    }
    /** The collapsed bar's Show keyboard: the keys again in the same field. A recording finishes as with ✓, so what
     * was said still goes in. */
    private fun expandKeys() {
        finishSpeech()
        collapsed = false
        modeChanged(keepDictation = true)
    }
    /** The bar's ✕: always leaves, even when an automatic leave only opened Android's picker. The collapsed bar's
     * first key is Show keyboard instead. */
    private fun cancelVoiceOnly() {
        if (bar?.collapsed == true) { expandKeys(); return }
        cancelSpeech()
        left = false
        leaveVoiceOnly()
    }
    /** The bar is done: back to the keyboard that opened it, or Android's picker when there is none. A picker
     * is not a leave (Hex is still up), so only ✕ asks again; its note never does. */
    private fun leaveVoiceOnly() {
        // The collapsed bar is the full keyboard's own: it stays, idle, for the next dictation.
        if (left || bar == null || bar?.collapsed == true || !isInputViewShown) return
        left = true
        bar?.removeCallbacks(pendingLeave)
        if (!switchToPreviousInputMethod()) getSystemService(InputMethodManager::class.java).showInputMethodPicker()
    }
    private fun showStatus(phase: SpeechPhase, note: String?) {
        // Hands-free dictation can outlast the display timeout; a hidden IME would cancel it.
        window?.window.keepAwake(phase)
        val spoken = speechNote(note)
        val voice = bar
        if (voice != null) {
            voiceStatus(voice, phase, spoken ?: barText(phase))
            if (voice.collapsed) return
            // A failed dictation says so for a moment before the keyboard comes back, unless its text
            // already went back: the 1-minute stop inserts and then adds that note.
            if (spoken != null && phase == SpeechPhase.Idle && !left) {
                voice.removeCallbacks(pendingLeave)
                voice.postDelayed(pendingLeave, VOICE_NOTE_MS)
            }
            return
        }
        rebuildThemeIfChanged(phase)
        view?.status(phase, spoken ?: idleHint(), note != null)
        if (phase == SpeechPhase.Idle) pushToTalk = false
    }
    /** The voice bar's status, showing and announcing the recording destination while listening. */
    private fun voiceStatus(voice: VoiceBarView, phase: SpeechPhase, message: String) {
        val destination = if (phase == SpeechPhase.Opening || phase == SpeechPhase.Listening)
            this.listeningRouteText(route.disclosure()) else null
        voice.status(phase, message, destination)
    }
    /** The bar's line for [phase] when there is no note. */
    private fun barText(phase: SpeechPhase) = getString(when (phase) {
        SpeechPhase.Opening, SpeechPhase.Listening -> R.string.voice_only_listening
        SpeechPhase.Transcribing -> R.string.keyboard_transcribing
        SpeechPhase.Idle -> when {
            bar?.collapsed != true -> R.string.voice_only_hint
            cleanupCoordinator.activeCount > 0 -> R.string.keyboard_cleanup_cleaning
            kept?.let(::offerable) == true -> R.string.voice_bar_kept
            else -> R.string.voice_bar_hint
        }
    })
    private fun showLevel(level: Float) {
        bar?.setLevel(level); view?.setLevel(level)
    }
    /** AI clean-up's snapshot at a keyboard dictation's start: only the settings revision (never
     * a key or config), whether its field allowed clean-up then, and its language. The AI clean-up
     * settings page's own fields never send. Settings are re-read just before sending. The
     * listening disclosure is derived from the same captured field, snapshots and effective
     * provider states, so it names exactly the routes that can send. */
    private fun withAiCleanupSnapshot(options: SpeechOptions): SpeechOptions = startedOptions(options).options

    private class Started(val options: SpeechOptions, val route: DictationRoute)

    private fun startedOptions(options: SpeechOptions): Started {
        val info = currentInputEditorInfo
        val typing = info?.let { FieldTyping.of(it.inputType, it.imeOptions) }
        val eligible = typing != null && !ly.anoma.hex.cleanup.AiCleanupPageState.showing &&
            !ly.anoma.hex.onlinedictation.OnlineDictationPageState.showing &&
            CleanupGate.fieldEligible(typing.secure, typing.learns, typing.exact, typing.keyEvents, typing.words)
        // Online dictation's snapshot rides the same start: the same field rule as clean-up, and neither
        // provider settings page on screen (their own fields never send).
        val onlineEligible = typing != null && !ly.anoma.hex.cleanup.AiCleanupPageState.showing &&
            !ly.anoma.hex.onlinedictation.OnlineDictationPageState.showing &&
            CleanupGate.fieldEligible(typing.secure, typing.learns, typing.exact, typing.keyEvents, typing.words)
        // The online snapshot attaches only when online dictation could send at this start, from the
        // cached effective state (no Keystore work on this main thread); an unresolved or stale cache
        // reads unresolved (off with no destination), so nothing is sent. The text snapshot likewise
        // attaches only when Instructions is resolved on at this start. Turning either on mid-recording
        // therefore never sends, and while unresolved or off everything is local, silently.
        val onlineState = onlineDictationSettings.cachedState()
        val cleanupState = aiCleanupSettings.cachedState()
        val captured = captureProviderStart(
            options, onlineState, cleanupState, onlineEligible, eligible,
            onlineDictationSettings.revision(), aiCleanupSettings.revision())
        // A recording that starts while a provider is Paused keeps this recording's captured route
        // (no send/snapshot), and asks for an asynchronous refresh so a later recording in the same
        // field can see recovery without a preference revision.
        if (onlineState.paused) onlineDictationSettings.requestStateRefresh()
        if (cleanupState.paused) aiCleanupSettings.requestStateRefresh()
        // What the listening panel names now binds the whole dictation: an unresolved start names no
        // route and carries no start binding, so a later resolution or destination change cannot send.
        val route = captured.route
        val started = options.copy(aiCleanup = captured.cleanupSnapshot, onlineDictation = captured.onlineSnapshot,
            recordingStartBinding = route.recordingBinding, textStartBinding = route.textBinding)
        return Started(started, route)
    }

    /** Whether the field open now still allows online dictation, rechecked just before the audio would leave:
     * the same rule as clean-up, and neither provider settings page showing. */
    private fun onlineEligibleNow(): Boolean {
        if (ly.anoma.hex.cleanup.AiCleanupPageState.showing ||
            ly.anoma.hex.onlinedictation.OnlineDictationPageState.showing) return false
        val info = currentInputEditorInfo ?: return false
        val typing = FieldTyping.of(info.inputType, info.imeOptions)
        return !engine.secure && CleanupGate.fieldEligible(typing.secure, typing.learns, typing.exact,
            typing.keyEvents, typing.words)
    }

    /** Whether the field open now still allows AI clean-up, rechecked before sending and at insertion. */
    private fun cleanupEligibleNow(): Boolean {
        if (ly.anoma.hex.cleanup.AiCleanupPageState.showing ||
            ly.anoma.hex.onlinedictation.OnlineDictationPageState.showing) return false
        val info = currentInputEditorInfo ?: return false
        val typing = FieldTyping.of(info.inputType, info.imeOptions)
        return !engine.secure && CleanupGate.fieldEligible(typing.secure, typing.learns, typing.exact,
            typing.keyEvents, typing.words)
    }

    /** A dictation's text, for the field it was spoken in ([spokenIn]): typed there even with the keyboard hidden, or
     * dropped when that field is gone. With AI clean-up on and its field eligible (revision snapshotted at the
     * start, settings re-read just before sending), the formatted [text] \u2014 [heard] stays the raw transcript
     * for learned fixes \u2014 goes to the provider first, on clean-up\u2019s own executor; every other path inserts
     * exactly as before, except that while an earlier dictation is still being cleaned every keyboard dictation
     * joins the same spoken-order queue, so none of them can overtake it. */
    private fun commitSpeech(text: String, heard: String, options: SpeechOptions, spokenIn: Int) {
        val snapshot = options.aiCleanup
        val startBinding = options.textStartBinding
        if (snapshot != null && snapshot.fieldEligible && startBinding != null &&
            DictationText.words(text).size >= CleanupGate.MIN_WORDS && cleanupEligibleNow() &&
            (cleanupCoordinator.hasPending() || aiCleanupSettings.settingsUsableForSendGate())) {
            cleanupCoordinator.submit(text, snapshot.revision,
                reload = { aiCleanupSettings.reloadForSend(startBinding) },
                currentRevision = { aiCleanupSettings.revision() },
                eligibleNow = { field.takes(spokenIn, currentInputConnection != null, engine.secure) && cleanupEligibleNow() },
                routeValid = { CleanupUrls.bindingStillHolds(startBinding, aiCleanupSettings.currentBinding()) }
            ) { cleanedText, cleaned, reason ->
                deliverCleaned(text, heard, options, spokenIn, cleanedText, cleaned, reason)
            }
            refreshCleanupStrip()
            leaveVoiceOnly()
            return
        }
        if (cleanupCoordinator.hasPending()) {
            // Skips clean-up itself, but lands behind the dictation still being cleaned.
            cleanupCoordinator.submitImmediate(text) { cleanedText, cleaned, reason ->
                deliverCleaned(text, heard, options, spokenIn, cleanedText, cleaned, reason)
            }
            leaveVoiceOnly()
            return
        }
        if (field.takes(spokenIn, currentInputConnection != null, engine.secure)) insertSpoken(text, heard, options)
        else keep(text, heard, options, field.appOf(spokenIn))
        leaveVoiceOnly()
    }

    /** A clean-up attempt\u2019s delivery, in spoken order: [text] (cleaned, or the original on any
     * failure) goes in through the same takes check as an ordinary dictation \u2014 signature included,
     * inside [insertSpoken], after the clean-up \u2014 or is kept for its app when the field went away.
     * A failure inserted directly shows a short notice naming its reason in plain words; when the
     * text went to Kept instead, the "Insert dictation" offer wins and no failure notice overwrites it. */
    private fun deliverCleaned(original: String, heard: String, options: SpeechOptions, spokenIn: Int,
                               text: String, cleaned: Boolean, reason: CleanupFailure?) {
        // Rechecked at insertion: a field that turned ineligible (password, no-learning, URL/email/
        // TYPE_NULL, or the AI clean-up page itself) since the reply arrived takes the original.
        val usable = cleaned && cleanupEligibleNow()
        val inserted = if (cleaned && !usable) original else text
        val insertedDirectly = field.takes(spokenIn, currentInputConnection != null, engine.secure)
        if (insertedDirectly) insertSpoken(inserted, heard, options)
        else keep(inserted, heard, options, field.appOf(spokenIn))
        val keptPending = !insertedDirectly && kept != null
        when (cleanupDeliveryNotice(usable, insertedDirectly, keptPending, reason != null || (cleaned && !usable))) {
            // "Cleaned up" shows only when the clean-up really changed the text that went in.
            CleanupDeliveryNotice.UseOriginal -> if (usable && text != original) offerUseOriginal(original, heard, options)
            CleanupDeliveryNotice.Failure -> showCleanupFailure(reason ?: CleanupFailure.Ineligible)
            CleanupDeliveryNotice.KeptOffer, CleanupDeliveryNotice.None -> Unit
        }
        leaveVoiceOnly()
        refreshCleanupStrip()
    }

    /** Offers "Cleaned up" + Undo for the dictation just inserted cleaned, while it is still before the cursor. */
    private fun offerUseOriginal(original: String, heard: String, options: SpeechOptions) {
        val own = currentInputEditorInfo?.packageName == packageName
        val signed = if (own) null else Signature.append(original, preferences.signatureText, preferences.signature,
            preferences.signatureSameLine)
        useOriginalOffer = UseOriginal(signed ?: original,
            if (options.translate) "en" else options.spoken.code, signed != null, heard,
            options.learnFixes && preferences.learnFixes && !options.translate)
        main.removeCallbacks(expireUseOriginal)
        main.postDelayed(expireUseOriginal, USE_ORIGINAL_MS)
    }

    /** The strip's failure line for a clean-up that fell back to the original: a plain reason, never
     * the key, the URL, the transcript or the server's body. */
    private fun showCleanupFailure(reason: CleanupFailure) {
        val strip = view ?: return
        val note = StripNotice(getString(when (reason) {
            CleanupFailure.Timeout -> R.string.keyboard_cleanup_timed_out
            CleanupFailure.Network -> R.string.keyboard_cleanup_no_connection
            CleanupFailure.HttpError -> R.string.keyboard_cleanup_provider_error
            CleanupFailure.Redirect -> R.string.keyboard_cleanup_redirect
            CleanupFailure.TooLarge -> R.string.keyboard_cleanup_too_large
            CleanupFailure.InvalidUtf8 -> R.string.keyboard_cleanup_bad_reply
            CleanupFailure.Sse -> R.string.keyboard_cleanup_bad_reply
            CleanupFailure.BadReply -> R.string.keyboard_cleanup_bad_reply
            CleanupFailure.GuardRejected -> R.string.keyboard_cleanup_not_cleaning
            CleanupFailure.InvalidUrl -> R.string.keyboard_cleanup_bad_url
            CleanupFailure.Cancelled, CleanupFailure.Ineligible -> R.string.keyboard_cleanup_skipped
        }), getString(R.string.keyboard_note_dismiss), tap = {}, dismiss = {})
        strip.notice(note)
    }

    /** The strip's clean-up lines: "Cleaning up…" (tap or ✕ skips to the original at once) while an
     * attempt runs, then "Use original" after a cleaned insertion. Shown again whenever the keyboard
     * is shown, so the state survives rotation and hiding. */
    private var showingCleaning = false

    private fun refreshCleanupStrip() {
        val strip = view ?: return
        if (cleanupCoordinator.activeCount > 0) {
            if (showingCleaning && strip.shownNotice === cleanupNotice) return
            val note = StripNotice(getString(R.string.keyboard_cleanup_cleaning),
                getString(R.string.keyboard_cleanup_use_original),
                tap = { skipCleaning() }, dismiss = { skipCleaning() })
            cleanupNotice = note
            showingCleaning = true
            strip.notice(note)
            return
        }
        showingCleaning = false
        val offer = useOriginalOffer
        if (offer != null) {
            // The offer lives only while the cleaned text is still directly before the cursor in
            // this field (canSwapDictation guards both, and engine edits drop the dictation, which
            // hides the strip through undoDictation): Undo then puts the original back in place
            // and never touches later typing.
            if (!engine.canSwapDictation) {
                useOriginalOffer = null; main.removeCallbacks(expireUseOriginal); strip.cleanedUp(false, null)
            } else {
                strip.cleanedUp(true) {
                    useOriginalOffer = null; main.removeCallbacks(expireUseOriginal)
                    strip.cleanedUp(false, null)
                    engine.swapDictation(offer.text, offer.language, offer.signature, offer.heard, offer.learn)
                }
                return
            }
        }
        if (cleanupNotice != null && strip.shownNotice === cleanupNotice) {
            strip.notice(null)
            cleanupNotice = null
        }
    }

    private fun skipCleaning() {
        cleanupCoordinator.head()?.skip()
    }

    private fun clearUseOriginal() {
        useOriginalOffer = null
        main.removeCallbacks(expireUseOriginal)
        view?.cleanedUp(false, null)
    }
    private fun insertSpoken(text: String, heard: String, options: SpeechOptions) {
        // Read now, so a toggle or text changed while it transcribed applies to this dictation. Hex's own
        // fields, such as Settings' practice box, never get the signature.
        val own = currentInputEditorInfo?.packageName == packageName
        val signed = if (own) null else Signature.append(text, preferences.signatureText, preferences.signature,
            preferences.signatureSameLine)
        engine.insertDictation(signed ?: text, if (options.translate) "en" else options.spoken.code, signed != null,
            heard, options.learnFixes && preferences.learnFixes && !options.translate)
    }

    /** A dictation whose field went away, held in memory only for [KEPT_MS], never written to disk, the clipboard or a
     * log. The strip offers it once, in a field of the same app that isn't a password one; it goes when inserted,
     * dismissed, when that showing ends, or after [KEPT_MS]. Several join in the order they were spoken. */
    private class Kept(val text: String, val heard: String, val options: SpeechOptions, val app: String) {
        var offered = false
    }
    private var kept: Kept? = null
    private val main = Handler(Looper.getMainLooper())
    private val forgetKept = Runnable { dropKept() }
    private fun keep(text: String, heard: String, options: SpeechOptions, app: String?) {
        if (app == null) return
        val earlier = kept?.takeIf { it.app == app && !it.offered }
        kept = Kept(earlier?.let { it.text + " " + text } ?: text, earlier?.let { it.heard + " " + heard } ?: heard, options, app)
        main.removeCallbacks(forgetKept)
        main.postDelayed(forgetKept, KEPT_MS)
        offerKept()
    }
    private fun offerable(waiting: Kept) = !waiting.offered && isInputViewShown && currentInputConnection != null &&
        DictationField.offersKept(waiting.app, currentInputEditorInfo?.packageName, engine.secure)
    private fun offerKept() {
        val waiting = kept ?: return
        if (!offerable(waiting)) return
        // The collapsed bar has no strip: its line says a dictation waits, and Show keyboard offers it there.
        val voice = bar
        if (voice?.collapsed == true) { if (capture.phase == SpeechPhase.Idle) voice.status(SpeechPhase.Idle, barText(SpeechPhase.Idle)); return }
        val strip = view ?: return
        waiting.offered = true
        strip.notice(StripNotice(getString(R.string.keyboard_kept), getString(R.string.keyboard_kept_discard),
            tap = { insertKept(waiting) }, dismiss = { dropKept() }))
    }
    private fun insertKept(waiting: Kept) {
        if (kept !== waiting) return
        dropKept()
        if (currentInputConnection != null && DictationField.offersKept(waiting.app, currentInputEditorInfo?.packageName, engine.secure))
            insertSpoken(waiting.text, waiting.heard, waiting.options)
    }
    private fun dropKept() {
        val had = kept != null
        kept = null; main.removeCallbacks(forgetKept)
        // The collapsed bar's "dictation waiting" line goes with it.
        val voice = bar
        if (had && voice?.collapsed == true && capture.phase == SpeechPhase.Idle) voice.status(SpeechPhase.Idle, barText(SpeechPhase.Idle))
    }
    /** The keyboard goes away. Hidden with its field still there (an app hiding it, Back), a recording stops as with ✓
     * and its text still goes into that field; with the field gone ([fieldGone]), it stops the same way and its text is
     * kept to offer, never typed into another field. Either way the microphone closes now. A kept dictation the strip
     * already offered goes with this showing. */
    private fun leaveEditor(fieldGone: Boolean) {
        bar?.removeCallbacks(pendingLeave)
        viewing = false; watchClipboard()
        taken.clear()
        // The chord's Space may lift elsewhere: a later plain Space must neither be swallowed nor finish a dictation.
        shortcutDown = false; shortcutHolds = false
        clearInline(); view?.reset(); view?.cancelGestures(); engine.leave(); nextEnglish = null
        if (fieldGone) { cleanupCoordinator.abortIneligible(); capture.leave() } else finishSpeech()
        if (kept?.offered == true) { dropKept(); view?.notice(null) }
    }
    // Labs › Keyboard › Emoji search: Back while it is open leaves the search and the panel for the letters, typing into
    // the field again, instead of hiding the keyboard. Android 13 and later deliver Back to the keyboard's window as a
    // back callback, held only while the search is open; Android 12 sends the key.
    private fun leaveEmojiSearch() { view?.closeEmoji(); engine.letters() }
    private val searchBack: Any? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        android.window.OnBackInvokedCallback { leaveEmojiSearch() } else null
    internal fun emojiSearchOpen(open: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val callback = searchBack as android.window.OnBackInvokedCallback
        val dispatcher = window?.onBackInvokedDispatcher ?: return
        if (open) dispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
        else dispatcher.unregisterOnBackInvokedCallback(callback)
    }
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && view?.searchingEmoji == true) { event.startTracking(); return true }
        // Labs › Keyboard › Hardware keyboard: Ctrl+Space (or the shortcut picked) dictates and, in a field Hex can
        // correct, letters, spaces and marks are typed through its own model; every other key stays the app's. The
        // lab off, no key is looked at.
        if (keysOfHardwareKeyboard()) {
            if (shortcutDown && keyCode == KeyEvent.KEYCODE_SPACE && event.repeatCount > 0) return true
            when (HardwareKeyboard.action(keyCode, event.metaState, event.unicodeChar, feedback.hardwareShortcut)) {
                HardwareKeyboard.Action.Dictate -> {
                    if (event.repeatCount == 0) {
                        shortcutDown = true
                        shortcutHolds = when (capture.phase) {
                            SpeechPhase.Idle, SpeechPhase.Transcribing -> { pushToTalk = feedback.hardwareShortcutHold; beginSpeech() && feedback.hardwareShortcutHold }
                            SpeechPhase.Opening, SpeechPhase.Listening -> { finishSpeech(); false }
                        }
                    }
                    taken.add(keyCode); return true
                }
                HardwareKeyboard.Action.Delete -> if (typesHardwareKeys()) {
                    engine.hardwareBackspace()
                    taken.add(keyCode); return true
                }
                HardwareKeyboard.Action.Finish -> engine.hardwareFinish()
                HardwareKeyboard.Action.Type -> if (typesHardwareKeys()) {
                    val char = event.unicodeChar.toChar()
                    val typed = when {
                        char.isLetter() -> engine.hardwareLetter(char.toString())
                        // A quote inside a word joins it, as the keys' own quote does.
                        char == '\'' || char == '"' -> { engine.quote(char); true }
                        else -> { engine.type(char.toString()); true }
                    }
                    if (typed) { taken.add(keyCode); return true }
                }
                HardwareKeyboard.Action.Pass -> Unit
            }
        }
        return super.onKeyDown(keyCode, event)
    }
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && view?.searchingEmoji == true) {
            if (event.isTracking && !event.isCanceled) leaveEmojiSearch()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_SPACE && shortcutDown) {
            shortcutDown = false
            // Hold the shortcut to talk: held past the hold delay, letting go finishes; a tap stays hands-free.
            if (shortcutHolds && HardwareShortcut.held(event.eventTime - event.downTime,
                    feedback.holdSpaceMillis(ViewConfiguration.getLongPressTimeout().toLong()))) finishSpeech()
            shortcutHolds = false
        }
        if (taken.remove(keyCode)) return true
        return super.onKeyUp(keyCode, event)
    }
    /** A physical keyboard is attached and Labs › Keyboard › Hardware keyboard is on: its keys are Hex's to read. */
    private fun keysOfHardwareKeyboard(): Boolean = feedback.hardwareKeyboard &&
        HardwareKeyboard.attached(resources.configuration.keyboard)
    /** Whether Hex types a physical key into the editor itself: a field the model reads words and corrections for, and
     * never under the voice bar, which has no text to type into. */
    private fun typesHardwareKeys() = bar == null && engine.hardwareTyping
    override fun onFinishInputView(finishingInput: Boolean) { leaveEditor(finishingInput); super.onFinishInputView(finishingInput) }
    override fun onFinishInput() {
        field.finished(); fieldPackage = null; fieldId = 0
        leaveEditor(fieldGone = true); inField = false; super.onFinishInput()
    }
    // The keyboard dismissed: the next showing has its keys again (Labs › Keyboard › Voice bar from the Hex menu), or
    // the bar with Labs › Keyboard › Open as the voice bar on.
    override fun onWindowHidden() { leaveEditor(fieldGone = false); collapsed = opensCollapsed(); super.onWindowHidden() }
    // The speech model is a few hundred MB while loaded; give it back on memory pressure or background/hidden trim
    // (Android 14+ delivers TRIM_MEMORY_UI_HIDDEN and TRIM_MEMORY_BACKGROUND rather than RUNNING_*).
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) SpeechModel.releaseSoon()
    }
    override fun onDestroy() {
        dropKept()
        getSharedPreferences("typing", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(typingChanged)
        getSharedPreferences(LanguagePacks.PACK_PREFS, MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(packsChanged)
        getSharedPreferences(ly.anoma.hex.cleanup.AiCleanupSettings.FILE, MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(aiCleanupChanged)
        getSharedPreferences(OnlineDictationSettings.FILE, MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(onlineDictationChanged)
        contentResolver.unregisterContentObserver(dictionaryChanged); words.shutdownNow()
        viewing = false; watchClipboard()
        clipKeeper.stop()
        ClipboardHistory.changed = null; expiry.removeCallbacks(expire); awaitExpiry(false)
        bar?.removeCallbacks(pendingLeave)
        view?.cancelGestures(); view = null; bar = null; engine.surface = null; cleanupCoordinator.close(); capture.close(); super.onDestroy()
    }

    private companion object {
        /** A failed voice-only dictation's note stays this long before the keyboard comes back. */
        const val VOICE_NOTE_MS = 1_200L
        /** How long a dictation whose field went away waits, in memory only, to be offered. */
        const val KEPT_MS = 120_000L
        /** "Use original" stays as long as Undo dictation does (KeyboardEngine's 12 s). */
        const val USE_ORIGINAL_MS = 12_000L
        /** Labs › Keyboard › Learn new words' line gives the strip back after this long. */
        const val LEARNED_NOTICE_MS = 4_000L
        /** Clipboard keys' Copy reads this much either side of the cursor from an editor with no extracted text. */
        const val COPY_FALLBACK_CHARS = 10_000
    }
}
