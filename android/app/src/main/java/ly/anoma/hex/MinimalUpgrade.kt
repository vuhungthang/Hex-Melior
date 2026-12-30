package ly.anoma.hex

import android.content.Context
import android.content.SharedPreferences
import ly.anoma.hex.keyboard.HoldSpace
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
 * local clean-up switch, signature on/off (its text stays stored), and dictation sounds —
 * the speech behaviour this line still shows no switch for.
 *
 * Typing behaviour is no longer reset at all: the Keyboard hub (Settings › Keyboard) shows a
 * switch for every typing preference this step used to return to its default, so a not-yet-run
 * upgrade keeps the person's choices now that they can see and change them. The one typing
 * choice still not offered is Hold space › Dictate, which becomes Change language; Cursor
 * (and the older cursor switch it reads through) is kept as chosen. */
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
        // Typing choices stay as chosen: Settings › Keyboard shows a switch for each of them now,
        // so none returns to a default unseen. The one choice no page offers any more is Hold
        // space › Dictate; it becomes switching language, while Cursor (and the older cursor
        // switch it reads through) is kept.
        typing.edit()
            .apply {
                if (typing.getString(TypingPreferences.HOLD_SPACE, null) == HoldSpace.Dictation.key)
                    putString(TypingPreferences.HOLD_SPACE, HoldSpace.Languages.key)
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
