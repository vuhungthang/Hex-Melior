package ly.anoma.hex

import android.content.SharedPreferences
import ly.anoma.hex.keyboard.HoldDelay
import ly.anoma.hex.keyboard.HoldSpace
import ly.anoma.hex.keyboard.KeyboardHeight
import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.Style
import ly.anoma.hex.speech.WordReplacement
import ly.anoma.hex.speech.WordReplacements
import ly.anoma.hex.typing.TypingPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one-time step to the minimal interface: what resets to a fresh install's defaults, what
 * keeps the user's value, once only, and nothing on a fresh install. */
class MinimalUpgradeTest {
    private class MemoryPrefs : SharedPreferences {
        val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val edits = HashMap<String, Any?>()
            private val removes = HashSet<String>()
            private var clear = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) { edits[key] = value; removes.remove(key) } }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) edits[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) edits[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) edits[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) edits[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) edits[key] = value }
            override fun remove(key: String?) = apply { if (key != null) { edits.remove(key); removes.add(key) } }
            override fun clear() = apply { clear = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clear) map.clear()
                map.putAll(edits); removes.forEach { map.remove(it) }
            }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    @Test fun upgradeDropsOnlyDisabledLanguageChoicesAndRestoresDefaultsWhenEmpty() {
        val speech = MemoryPrefs()
        val typing = MemoryPrefs()
        speech.map.putAll(mapOf("chosenLanguages" to "vi,zh,es", "spoken" to "zh", "picked" to "zh",
            "recentLanguages" to "zh,es", "style" to "Casual"))
        typing.map.putAll(mapOf(TypingPreferences.CHOSEN_TYPING to "zh", "swipe" to true))
        MinimalUpgrade.dropDisabledLanguages(speech, typing)
        assertEquals(mapOf("chosenLanguages" to "vi,es", "recentLanguages" to "es", "style" to "Casual"), speech.map)
        assertEquals(mapOf("swipe" to true), typing.map)
        speech.map["chosenLanguages"] = "zh"
        MinimalUpgrade.dropDisabledLanguages(speech, typing)
        assertFalse(speech.contains("chosenLanguages"))
    }

    private fun speech(): MemoryPrefs = MemoryPrefs().apply {
        edit().putString("style", Style.Casual.name)
            .putString("spoken", "es").putString("picked", "es").putString("recentLanguages", "es,de")
            .putBoolean("listenForLanguage", false).putBoolean("translation", true)
            .putBoolean("lowercase", true).putBoolean("endWithPeriod", false)
            .putBoolean("formatLists", false).putBoolean("spokenPunctuation", false)
            .putBoolean("clean", false).putBoolean("signature", true)
            .putBoolean("signatureSameLine", true).putBoolean("dictationSounds", true)
            // Kept at the user's values:
            .putBoolean("customVocabulary", true).putBoolean("learnFixes", true)
            .putString("vocabularyTerms", "Saigon").putString("signatureText", "— me")
            .putString("speechModel", "cohere-2-nano").putBoolean("fastEnglish", true)
            .putBoolean("fastEnglishOffByHand", true).putBoolean("pickModel", true)
            .apply()
    }
    private fun typing(): MemoryPrefs = MemoryPrefs().apply {
        edit().putString(TypingPreferences.HOLD_SPACE, HoldSpace.Dictation.key)
            .putBoolean(TypingPreferences.SPACE_HOLD_CURSOR, true)
            .putBoolean(TypingPreferences.SWIFTKEY_LAYOUT, true)
            .putBoolean(TypingPreferences.NUMBER_ROW, true)
            .putBoolean(TypingPreferences.VOICE_ONLY, true)
            .putBoolean(TypingPreferences.KEY_COLORS, true).putString(TypingPreferences.KEY_COLOR, "black")
            .putString(TypingPreferences.HOLD_DELAY, HoldDelay.Long.key)
            .putBoolean(TypingPreferences.CLIPBOARD_HISTORY, true)
            .putBoolean(TypingPreferences.ADAPTIVE_TOUCH, true)
            .putBoolean(TypingPreferences.FAST_TAPS, true)
            .putBoolean(TypingPreferences.HARDWARE_KEYBOARD, true)
            // Kept at the user's values:
            .putBoolean("autoCapitalize", false).putBoolean("autocorrect", false)
            .putBoolean("spatial", false).putBoolean("swipe", false)
            .putBoolean("popups", false).putBoolean("haptics", false)
            .putString(TypingPreferences.HEIGHT, KeyboardHeight.Tall.key)
            .putBoolean(TypingPreferences.CUSTOM_HEIGHT, true).putInt(TypingPreferences.CUSTOM_HEIGHT_PERCENT, 120)
            .putBoolean(TypingPreferences.HEX_KEY_LEFT, true)
            .putBoolean(TypingPreferences.USE_IMPORTED_WORDS, true)
            .putString("layout", "en").putString("typingOnly", "vi")
            .putString(TypingPreferences.PINNED_EMOJI, "😀")
            .apply()
    }

    @Test fun hiddenSpeechBehaviourResetsToFreshDefaults() {
        val s = speech(); val ty = typing()
        MinimalUpgrade.reset(s, ty, listOf("vi", "en"), "vi")
        assertEquals(Style.Polished.name, s.getString("style", null))
        assertNull(s.getString("spoken", null))
        assertFalse(s.contains("picked"))
        assertFalse(s.contains("recentLanguages"))
        assertTrue(s.getBoolean("listenForLanguage", false))
        assertTrue(s.getBoolean("clean", false))
        assertFalse(s.getBoolean("translation", true))
        assertFalse(s.getBoolean("lowercase", true))
        assertTrue(s.getBoolean("endWithPeriod", false))
        assertTrue(s.getBoolean("formatLists", false))
        assertTrue(s.getBoolean("spokenPunctuation", false))
        assertFalse(s.getBoolean("signature", true))
        assertFalse(s.getBoolean("signatureSameLine", true))
        assertFalse(s.getBoolean("dictationSounds", true))
        assertEquals("vi,en", s.getString("chosenLanguages", null))
        assertEquals(DictationLanguage.Vietnamese, TypingPreferences(ty).chosenTyping)
    }

    @Test fun keptSpeechBehaviourAndStoredWordsSurvive() {
        val s = speech()
        val replacements = WordReplacements.encode(listOf(WordReplacement("saigon", "Sài Gòn")))
        s.edit().putString("wordReplacements", replacements).apply()
        MinimalUpgrade.reset(s, typing())
        assertTrue(s.getBoolean("customVocabulary", false))
        assertTrue(s.getBoolean("learnFixes", false))
        assertEquals("Saigon", s.getString("vocabularyTerms", null))
        assertEquals(replacements, s.getString("wordReplacements", null))
        assertEquals("— me", s.getString("signatureText", null))
        assertEquals("cohere-2-nano", s.getString("speechModel", null))
        assertTrue(s.getBoolean("fastEnglish", false))
        assertTrue(s.getBoolean("fastEnglishOffByHand", false))
        assertTrue(s.getBoolean("pickModel", false))
    }

    @Test fun typingChoicesStayNowThatTheKeyboardHubShowsThem() {
        val t = typing()
        // chosenTyping is written by reset on the same file.
        MinimalUpgrade.reset(speech(), t, listOf("vi", "en"), "en")
        val prefs = TypingPreferences(t)
        // The one choice no page offers any more: Hold space › Dictate becomes Change language.
        assertEquals(HoldSpace.Languages, prefs.holdSpace)
        // Every other typing choice the hub now shows keeps the person's value, the older
        // cursor switch included.
        assertTrue(t.getBoolean(TypingPreferences.SPACE_HOLD_CURSOR, false))
        assertTrue(prefs.swiftKeyLayout)
        assertTrue(prefs.numberRow)
        assertTrue(prefs.voiceOnly)
        assertTrue(prefs.keyColors)
        assertEquals(ly.anoma.hex.keyboard.KeyColor.Black, prefs.keyColor)
        assertEquals(HoldDelay.Long, prefs.holdDelay)
        assertTrue(prefs.clipboardHistory)
        assertTrue(prefs.adaptiveTouch)
        assertTrue(prefs.fastTaps)
        assertTrue(prefs.hardwareKeyboard)
        // Kept:
        assertFalse(prefs.autoCapitalize)
        assertFalse(prefs.autocorrect)
        assertFalse(prefs.spatial)
        assertFalse(prefs.swipe)
        assertFalse(prefs.popups)
        assertFalse(prefs.haptics)
        assertEquals(KeyboardHeight.Tall, prefs.height)
        assertTrue(prefs.customHeight)
        assertEquals(120, prefs.customHeightPercent)
        assertTrue(prefs.hexKeyLeft)
        assertEquals("en", t.getString("layout", null))
        assertEquals("vi", t.getString("typingOnly", null))
        assertEquals("😀", t.getString(TypingPreferences.PINNED_EMOJI, null))
        assertEquals(DictationLanguage.English, prefs.chosenTyping)
        // Imported words stay as the user had them, switch included.
        assertTrue(prefs.importedWords)
    }

    @Test fun runsOnceAndMarksDoneAfterTheReset() {
        val s = speech(); val t = typing(); val setup = MemoryPrefs()
        assertTrue(MinimalUpgrade.runOnce(s, t, setup, listOf(s, t, setup), DictationLanguage.Spanish))
        assertTrue(setup.getBoolean(MinimalUpgrade.DONE, false))
        assertEquals("vi,en,es", s.getString("chosenLanguages", null))
        assertEquals("es", t.getString(TypingPreferences.CHOSEN_TYPING, null))
        // A later change is not reset again.
        s.edit().putString("style", Style.Notes.name).apply()
        assertFalse(MinimalUpgrade.runOnce(s, t, setup, listOf(s, t, setup), DictationLanguage.Spanish))
        assertEquals(Style.Notes.name, s.getString("style", null))
    }

    @Test fun freshInstallOnlyMarksDone() {
        val s = MemoryPrefs(); val t = MemoryPrefs(); val setup = MemoryPrefs()
        assertFalse(MinimalUpgrade.runOnce(s, t, setup, listOf(s, t, setup), DictationLanguage.English))
        assertTrue(setup.getBoolean(MinimalUpgrade.DONE, false))
        assertFalse(s.contains("chosenLanguages"))
        assertFalse(s.contains("style"))
    }

    @Test fun optionalComponentsAreTheDisabledManifestOnes() {
        // The upgrade disables these three (their switches are gone); their manifest defaults
        // are disabled, so returning to the default is what disabling means.
        assertEquals(listOf(
            "ly.anoma.hex.QuickDictationTile",
            "ly.anoma.hex.SpeechRequestActivity",
            "ly.anoma.hex.HexRecognitionService"), MinimalUpgrade.OPTIONAL_COMPONENTS)
        val manifest = listOf("src/main/AndroidManifest.xml", "../app/src/main/AndroidManifest.xml",
            "android/app/src/main/AndroidManifest.xml", "../../android/app/src/main/AndroidManifest.xml")
            .map { java.io.File(it) }.firstOrNull { it.isFile }?.readText().orEmpty()
        assertTrue(manifest.isNotEmpty())
        for (name in MinimalUpgrade.OPTIONAL_COMPONENTS) {
            val short = "." + name.substringAfterLast('.')
            val at = manifest.indexOf(short)
            assertTrue("$short declared", at >= 0)
            assertTrue("$short disabled by default", manifest.substring(at, at + 400).contains("android:enabled=\"false\""))
        }
    }

    @Test fun savedWordsVisibility() {
        val empty = MemoryPrefs()
        assertFalse(MinimalUpgrade.hasSavedWords(empty, hasFixRecords = false))
        assertTrue(MinimalUpgrade.hasSavedWords(empty, hasFixRecords = true))
        val terms = MemoryPrefs().apply { edit().putString("vocabularyTerms", "Saigon\n").apply() }
        assertTrue(MinimalUpgrade.hasSavedWords(terms, hasFixRecords = false))
        val replacements = MemoryPrefs().apply {
            edit().putString("wordReplacements", WordReplacements.encode(listOf(WordReplacement("a", "b")))).apply()
        }
        assertTrue(MinimalUpgrade.hasSavedWords(replacements, hasFixRecords = false))
        // Imported words alone are enough for the entry to show.
        assertTrue(MinimalUpgrade.hasSavedWords(empty, hasFixRecords = false, hasImportedWords = true))
    }
}
