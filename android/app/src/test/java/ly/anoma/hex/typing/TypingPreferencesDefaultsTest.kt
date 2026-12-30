package ly.anoma.hex.typing

import android.content.SharedPreferences
import ly.anoma.hex.keyboard.CorrectionStrength
import ly.anoma.hex.keyboard.CustomHeight
import ly.anoma.hex.keyboard.HeightLearning
import ly.anoma.hex.keyboard.KeyboardFont
import ly.anoma.hex.keyboard.KeyboardHeight
import ly.anoma.hex.keyboard.SwipeSensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The v3 keyboard settings' preferences: the seven proposed controls' defaults and clamps, and height
 * learning's counting on the preference store (a manual drag wins until a fresh window of words). */
class TypingPreferencesDefaultsTest {
    private class MemoryPrefs : SharedPreferences {
        private val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val edits = HashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) edits[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) edits[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) edits[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) edits[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) edits[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) edits[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals += key }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clearAll) map.clear()
                removals.forEach(map::remove)
                map.putAll(edits)
            }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private fun prefs() = TypingPreferences(MemoryPrefs())

    @Test fun proposedControlsStartAtTheirDefaults() {
        val p = prefs()
        assertEquals(CorrectionStrength.Standard, p.correctionStrength)
        assertTrue(p.doubleSpacePeriod)
        assertTrue(p.autoSpaceAfterPunctuation)
        assertEquals(SwipeSensitivity.Standard, p.swipeSensitivity)
        assertEquals(3, p.swipeSuggestionCount)
        assertFalse(p.swipeLegacy)
        assertTrue(p.nextWordSuggestions)
        assertTrue(p.adaptiveKeyboardHeight)
        assertEquals(KeyboardFont.DEFAULT, p.keyboardFontPercent)
        assertEquals(1f, p.fontShare)
    }

    @Test fun numericChoicesClamp() {
        val p = prefs()
        p.swipeSuggestionCount = 9; assertEquals(4, p.swipeSuggestionCount)
        p.swipeSuggestionCount = 1; assertEquals(3, p.swipeSuggestionCount)
        p.keyboardFontPercent = 999; assertEquals(KeyboardFont.MAX, p.keyboardFontPercent)
        // This line's KeyboardFont clamp keeps a finer stored value inside the range (no step snap).
        p.keyboardFontPercent = 83; assertEquals(83, p.keyboardFontPercent)
        p.customHeightPercent = 999; assertEquals(CustomHeight.MAX, p.customHeightPercent)
    }

    @Test fun learningWaitsForAWindowThenStepsAndCountsAgain() {
        val p = prefs()
        repeat(HeightLearning.WINDOW - 1) { p.recordHeightOutcome(missed = true) }
        assertFalse(p.customHeight)
        assertEquals(KeyboardHeight.Normal.share, p.heightShare)
        p.recordHeightOutcome(missed = true)
        assertTrue(p.customHeight)
        assertEquals(102, p.customHeightPercent)
        // The window starts again: one word is counted, nothing moves.
        p.recordHeightOutcome(missed = false)
        assertEquals(102, p.customHeightPercent)
    }

    @Test fun aManualDragWinsUntilNewSignalsAccumulate() {
        val p = prefs()
        p.setDraggedHeightPercent(90)
        assertTrue(p.customHeight)
        assertEquals(90, p.customHeightPercent)
        // A clean window after the drag eases it one step, not back to the pre-drag height.
        repeat(HeightLearning.WINDOW) { p.recordHeightOutcome(missed = false) }
        assertEquals(89, p.customHeightPercent)
    }

    @Test fun learningOffDropsTheCountsAndResetReturnsToNormal() {
        val p = prefs()
        p.adaptiveKeyboardHeight = false
        repeat(HeightLearning.WINDOW) { p.recordHeightOutcome(missed = true) }
        assertFalse(p.customHeight)
        p.adaptiveKeyboardHeight = true
        p.setDraggedHeightPercent(120)
        p.resetHeightToDefault()
        assertFalse(p.customHeight)
        assertEquals(KeyboardHeight.Normal, p.height)
        assertEquals(1f, p.heightShare)
        // Counts were cleared by the reset: a fresh window must fill before anything moves.
        repeat(HeightLearning.WINDOW - 1) { p.recordHeightOutcome(missed = true) }
        assertFalse(p.customHeight)
    }
}
