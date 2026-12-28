package ly.anoma.hex

import android.content.Context
import android.content.SharedPreferences
import ly.anoma.hex.keyboard.HeldDeleteWords
import ly.anoma.hex.keyboard.HoldDelay
import ly.anoma.hex.keyboard.HoldSpace
import ly.anoma.hex.keyboard.KeyColor
import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.SpeechPreferences
import ly.anoma.hex.speech.Style
import ly.anoma.hex.speech.WordReplacements
import ly.anoma.hex.typing.TypingPreferences

/** The one-time step to the minimal interface (0.3.0): behaviour whose switch is no longer shown
 * returns to the defaults a fresh install has today, so nobody is left with a choice they cannot
 * see or change. It runs once, is idempotent if interrupted (the done flag is written last, with
 * synchronous commits), and does nothing on a fresh install.
 *
 * Kept at the user's values: comfort choices (auto-capitalisation, autocorrect and its spatial
 * reading, swipe, pop-ups, haptics, keyboard height with its custom percent, the talk key's side),
 * the chosen typing language (layout and its quick override), the speech model and its legacy
 * switches, everything under setup, both providers' addresses, models, keys and on/off (their
 * preferences files are not edited here at all), and every stored word with the switches that
 * apply them: vocabulary terms and customVocabulary, word replacements, learned fixes with
 * learnFixes, imported words, emoji pins, clipboard pins, and Android's personal dictionary
 * (which lives outside these files). Reset: the dictation language to Automatic (with "picked"
 * and recent languages cleared), translation, style, the dictation formatting switches, the
 * local clean-up switch, signature on/off (its text stays stored), dictation sounds, and every
 * other typing switch no longer shown. */
internal object MinimalUpgrade {
    const val DONE = "minimalUpgradeDone"

    /** Whether any saved words exist in [speech]: vocabulary terms, word replacements, or learned
     * fix records ([hasFixRecords]). One extra Settings entry shows while this holds. */
    fun hasSavedWords(speech: SharedPreferences, hasFixRecords: Boolean, hasImportedWords: Boolean = false): Boolean =
        hasVocabulary(speech) || hasFixRecords || hasImportedWords

    fun hasVocabulary(speech: SharedPreferences): Boolean =
        speech.getString("vocabularyTerms", null).orEmpty().split('\n').any { it.isNotEmpty() } ||
            WordReplacements.decode(speech.getString("wordReplacements", null).orEmpty()).isNotEmpty()

    /** A fresh install has never written any of these files. Checked before anything else in the
     * app writes, so a first launch is not mistaken for an upgrade. */
    fun isFresh(files: List<SharedPreferences>): Boolean = files.all { it.all.isEmpty() }

    /** The reset itself, on the two preferences files that hold hidden behaviour. [chosenLanguages]
     * (codes, in order) and [chosenTyping] are the upgraded install's chosen languages and the one
     * being typed in, kept selected; the marker is written only after both files commit. */
    fun reset(speech: SharedPreferences, typing: SharedPreferences,
              chosenLanguages: List<String> = emptyList(), chosenTyping: String? = null) {
        speech.edit()
            .putString("style", Style.Polished.name)
            // Automatic dictation language: listens for exactly the chosen languages, the typing
            // language first. "picked" and recent languages are cleared with it.
            .remove("spoken")
            .remove("picked")
            .remove("recentLanguages")
            .putString("chosenLanguages", chosenLanguages.joinToString(","))
            .putBoolean("listenForLanguage", true)
            .putBoolean("clean", true)
            .putBoolean("translation", false)
            .putBoolean("lowercase", false)
            .putBoolean("endWithPeriod", true)
            .putBoolean("formatLists", true)
            .putBoolean("spokenPunctuation", true)
            .putBoolean("signature", false)
            .putBoolean("signatureSameLine", false)
            .putBoolean("dictationSounds", false)
            .commit()
        typing.edit()
            .putBoolean(TypingPreferences.SUGGEST_SWEAR_WORDS, false)
            .putBoolean("letterSymbols", false)
            .putBoolean(TypingPreferences.NUMBER_ROW, false)
            .putBoolean(TypingPreferences.LOCAL_CURRENCY, false)
            .putBoolean(TypingPreferences.EMOJI_SUGGESTIONS, false)
            .putBoolean(TypingPreferences.EMOJI_SEARCH, false)
            .putBoolean(TypingPreferences.EMOJI_FAVOURITES, false)
            .putBoolean(TypingPreferences.KEYBOARD_TOOLS, false)
            .putBoolean(TypingPreferences.TOOLS_BETWEEN_WORDS, false)
            .putBoolean(TypingPreferences.SMART_QUOTES, false)
            .putBoolean(TypingPreferences.SWIPE_DELETE_LETTERS, false)
            .putBoolean(TypingPreferences.DELETE_WORDS, false)
            .putInt(TypingPreferences.DELETE_WORDS_DELAY, HeldDeleteWords.FIRST_GAP)
            .putInt(TypingPreferences.DELETE_WORDS_SPEEDUP, HeldDeleteWords.SPEEDUP)
            .putBoolean(TypingPreferences.ARABIC_LAYOUT, false)
            .putBoolean(TypingPreferences.KOREAN_LAYOUT, false)
            .putBoolean(TypingPreferences.MARKS_TAKE_FIX_SPACE, false)
            .putBoolean(TypingPreferences.MARKS_KEEP_SPACE, false)
            .putBoolean(TypingPreferences.HOLD_CLICK, false)
            .putBoolean(TypingPreferences.SLIDE_TICKS, false)
            .putBoolean(TypingPreferences.CLOSING_QUOTE_TAKES_SPACE, false)
            .putBoolean(TypingPreferences.SWIFTKEY_LAYOUT, false)
            .putBoolean(TypingPreferences.COMPACT_GERMAN, false)
            .putBoolean(TypingPreferences.HUNGARIAN_QWERTY, false)
            .putBoolean(TypingPreferences.LEARN_WORDS, false)
            .putBoolean(TypingPreferences.ADAPTIVE_TOUCH, false)
            .putBoolean(TypingPreferences.FAST_TAPS, false)
            .putBoolean(TypingPreferences.LETTER_SPACES, false)
            .putBoolean(TypingPreferences.SHIFTED_WORDS, false)
            .putBoolean(TypingPreferences.CLIPBOARD_HISTORY, false)
            .putBoolean(TypingPreferences.OFFER_COPIED, false)
            .putBoolean(TypingPreferences.CLIPBOARD_KEYS, false)
            .putBoolean(TypingPreferences.PASSWORD_MANAGER_SUGGESTIONS, false)
            // Hold space back to switching language (this overrides the older cursor switch too).
            .putString(TypingPreferences.HOLD_SPACE, HoldSpace.Languages.key)
            .putBoolean(TypingPreferences.SPACE_HOLD_CURSOR, false)
            .putBoolean(TypingPreferences.VOLUME_IN_MENU, false)
            .putBoolean(TypingPreferences.RECENT_LANGUAGES_FIRST, false)
            .putBoolean(TypingPreferences.KEY_CLICK_VOLUME, false)
            .putBoolean(TypingPreferences.SILENT_KEYS, false)
            .putBoolean(TypingPreferences.KEY_VIBRATION, false)
            .putBoolean(TypingPreferences.VOICE_ONLY, false)
            .putBoolean(TypingPreferences.VOICE_BAR_FROM_MENU, false)
            .putBoolean(TypingPreferences.VOICE_BAR_FIRST, false)
            .putString(TypingPreferences.HOLD_DELAY, HoldDelay.Default.key)
            .putBoolean(TypingPreferences.KEY_COLORS, false)
            .putString(TypingPreferences.KEY_COLOR, KeyColor.Automatic.key)
            .putBoolean(TypingPreferences.HARDWARE_KEYBOARD, false)
            .putBoolean(TypingPreferences.TEST_KEYBOARD_ON_HOME, false)
            .apply {
                if (chosenTyping != null) putString(TypingPreferences.CHOSEN_TYPING, chosenTyping)
                else remove(TypingPreferences.CHOSEN_TYPING)
            }
            .commit()
    }

    /** The step itself on already-opened preferences, for the tests: the marker is written only
     * after the resets commit, so a crash halfway reruns the (idempotent) step. Returns whether
     * the reset ran (false on a fresh install, and when the marker is already set). */
    fun runOnce(speech: SharedPreferences, typing: SharedPreferences, setup: SharedPreferences,
                files: List<SharedPreferences>, currentTyping: DictationLanguage?): Boolean {
        if (setup.getBoolean(DONE, false)) return false
        val fresh = isFresh(files)
        if (!fresh) {
            val chosen = DictationLanguage.upgradeChosen(currentTyping)
            reset(speech, typing, chosen.map { it.code }, currentTyping?.code)
        }
        setup.edit().putBoolean(DONE, true).commit()
        return !fresh
    }

    /** The optional components whose switches are gone (Quick Settings tile, speech requests,
     * speech recognizer). The upgrade returns each to its disabled manifest default. */
    val OPTIONAL_COMPONENTS = listOf(
        "ly.anoma.hex.QuickDictationTile",
        "ly.anoma.hex.SpeechRequestActivity",
        "ly.anoma.hex.HexRecognitionService")

    /** Disables the optional components, safely repeatable (each helper only sets the
     * component's enabled state, to its manifest default when off). */
    fun disableOptionalComponents(context: Context) {
        runCatching { QuickDictation.setEnabled(context, false) }
        runCatching { SpeechRequests.setEnabled(context, false) }
        runCatching { SpeechRecognizerLab.setEnabled(context, false) }
    }

    // Also runs on installs that already completed the 0.3.0 reset. Removing an empty
    // choice restores phone defaults, including Automatic's fresh-install model behavior.
    fun dropDisabledLanguages(speech: SharedPreferences, typing: SharedPreferences) {
        val disabled = DictationLanguage.disabled.map { it.code }
        fun clean(prefs: SharedPreferences, key: String) {
            val codes = prefs.getString(key, null)?.split(',') ?: return
            val kept = codes.filterNot { it.trim() in disabled }
            if (kept.size == codes.size) return
            val edit = prefs.edit()
            if (kept.isEmpty()) edit.remove(key) else edit.putString(key, kept.joinToString(","))
            edit.apply()
        }
        for (key in listOf("chosenLanguages", "spoken", "picked", "recentLanguages")) clean(speech, key)
        clean(typing, TypingPreferences.CHOSEN_TYPING)
    }

    /** Runs the reset once on an existing install; on a fresh install it only marks the step done.
     * Returns whether the reset ran. Safe to call from the app and from the keyboard. */
    fun runOnce(context: Context): Boolean {
        val app = context.applicationContext
        val setup = app.getSharedPreferences("setup", Context.MODE_PRIVATE)
        val speech = app.getSharedPreferences("speech", Context.MODE_PRIVATE)
        val typing = app.getSharedPreferences("typing", Context.MODE_PRIVATE)
        dropDisabledLanguages(speech, typing)
        if (setup.getBoolean(DONE, false)) return false
        // The provider files are deliberately not read here: their addresses, keys and on/off
        // are never touched, and an install that set them has speech or typing preferences too.
        val files = listOf(speech, typing, setup,
            app.getSharedPreferences("modelChoice", Context.MODE_PRIVATE),
            app.getSharedPreferences(ly.anoma.hex.typing.AdaptiveTouchStore.FILE, Context.MODE_PRIVATE))
        // Before the marker is written: a crash after this reruns the whole (repeatable) step.
        disableOptionalComponents(app)
        // Read the typing language before the reset: the upgrade's chosen languages are
        // Vietnamese and English plus it when different, and it stays selected.
        val currentTyping = runCatching { SpeechPreferences(app).typingDictation }.getOrNull()
        return runOnce(speech, typing, setup, files, currentTyping)
    }
}
