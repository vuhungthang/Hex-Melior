package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import java.io.File
import ly.anoma.hex.R
import ly.anoma.hex.typing.TypingPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardHeightSettingTest {
    private class MemoryPrefs : SharedPreferences {
        val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            val edits = HashMap<String, Any?>()
            override fun putString(key: String?, value: String?) = apply { if (key != null) edits[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) edits[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) edits[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) edits[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) edits[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) edits[key] = value }
            override fun remove(key: String?) = apply { if (key != null) edits.remove(key) }
            override fun clear() = apply { edits.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() { map.putAll(edits) }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private fun source(name: String): String {
        val roots = listOf("src/main/java", "../app/src/main/java", "android/app/src/main/java",
            "../../android/app/src/main/java").map(::File).filter { it.isDirectory }
        return roots.first().walkTopDown().first { it.name == name }.readText()
    }

    private fun keysIn(dir: File): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (file in dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".xml") }) {
            val regex = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            for (match in regex.findAll(file.readText())) out[match.groupValues[1]] = match.groupValues[2]
        }
        return out
    }

    @Test fun freshDefaultAndRangeAreTheHundredPercentSlider() {
        val prefs = TypingPreferences(MemoryPrefs())
        assertEquals(100, prefs.heightPercent)
        assertEquals(1f, prefs.heightShare)
        assertEquals(75, CustomHeight.MIN)
        assertEquals(125, CustomHeight.MAX)
        assertEquals(5, CustomHeight.STEP)
        assertEquals(75, CustomHeight.clamp(10))
        assertEquals(125, CustomHeight.clamp(400))
        assertEquals(117, CustomHeight.clamp(117))
    }

    @Test fun storedNamedStepAndCustomPercentStayUnchangedUntilMoved() {
        val named = MemoryPrefs().apply {
            map[TypingPreferences.HEIGHT] = KeyboardHeight.Tall.key
            map[TypingPreferences.CUSTOM_HEIGHT] = false
        }
        val old = TypingPreferences(named)
        assertEquals(117, old.heightPercent)
        assertEquals(KeyboardHeight.Tall.share, old.heightShare)
        assertFalse(named.map.containsKey(TypingPreferences.CUSTOM_HEIGHT_PERCENT))
        assertEquals(KeyboardHeight.Tall.key, named.map[TypingPreferences.HEIGHT])
        assertEquals(false, named.map[TypingPreferences.CUSTOM_HEIGHT])

        val custom = MemoryPrefs().apply {
            map[TypingPreferences.HEIGHT] = KeyboardHeight.Short.key
            map[TypingPreferences.CUSTOM_HEIGHT] = true
            map[TypingPreferences.CUSTOM_HEIGHT_PERCENT] = 118
        }
        val fine = TypingPreferences(custom)
        assertEquals(118, fine.heightPercent)
        assertEquals(1.18f, fine.heightShare)
        assertEquals(118, custom.map[TypingPreferences.CUSTOM_HEIGHT_PERCENT])
        assertEquals(KeyboardHeight.Short.key, custom.map[TypingPreferences.HEIGHT])

        named.map[TypingPreferences.CUSTOM_HEIGHT] = true
        named.map[TypingPreferences.CUSTOM_HEIGHT_PERCENT] = 120
        val moved = TypingPreferences(named)
        assertEquals(120, moved.heightPercent)
        assertEquals(1.2f, moved.heightShare)
        assertEquals("old named step is kept untouched", KeyboardHeight.Tall.key, named.map[TypingPreferences.HEIGHT])

        moved.heightPercent = 100
        assertEquals(100, moved.heightPercent)
        assertEquals(1f, moved.heightShare)
        assertEquals(100, named.map[TypingPreferences.CUSTOM_HEIGHT_PERCENT])
    }

    @Test fun settingsRowUsesSharedSliderWithoutLabToggleOrExplanation() {
        val row = source("KeyboardHeightRow.kt")
        assertTrue(row.contains("KeyboardSettingSlider("))
        assertTrue(row.contains("R.string.settings_keyboard_height"))
        assertTrue(row.contains("R.string.custom_height_percent"))
        assertTrue(row.contains("CustomHeight.MIN"))
        assertTrue(row.contains("CustomHeight.MAX"))
        assertTrue(row.contains("CustomHeight.STEP"))
        assertTrue(row.contains("baseline = 100"))
        assertTrue(row.contains("R.string.settings_reset"))
        assertTrue(row.contains("typing.heightPercent ="))
        assertFalse(row.contains("Toggle("))
        assertFalse(row.contains("custom_height_detail"))
        assertFalse(row.contains("Labs"))

        val settings = source("HexSettings.kt")
        assertTrue(settings.contains("KeyboardHeightRow(typing, revision"))
        assertFalse(settings.contains("CustomHeightRows("))
        assertTrue(settings.contains("KeyboardFontRow(typing, revision"))

        val layout = source("KeyboardSettingSlider.kt")
        assertTrue(layout.contains("Label(name, weight = FontWeight.Medium"))
        assertTrue(layout.contains("ScaleResetSlot(Modifier.width(resetWidth), changed, resetLabel, onReset)"))
        assertTrue(layout.contains("ScaleResetSlot(Modifier.weight(1f), changed, resetLabel, onReset)"))
        assertTrue(layout.contains("ScaleValueSlot(valueWidth, shown)"))
        assertTrue(layout.contains("ScaleValueSlot(stackedValueWidth, shown)"))
        assertTrue(layout.contains("Box(mod.heightIn(min = 48.dp)"))
        assertTrue(layout.contains("if (changed)"))
        assertTrue(layout.contains("sizeIn(minWidth = 48.dp, minHeight = 48.dp)"))
        assertTrue(layout.contains("Label(resetLabel, size = 14, muted = true, lines = 1, softWrap = false)"))
        assertTrue(layout.contains("private fun ScaleValueSlot(width: Dp"))
        assertTrue(layout.contains("Column(Modifier.fillMaxWidth().padding(top = UiSpacing.rowTop, bottom = UiSpacing.rowVertical))"))
        assertFalse(layout.contains("padding(start = inset"))
        assertTrue(layout.contains("steps = 0"))
        assertTrue(layout.contains("Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics"))
        assertTrue(layout.contains("contentDescription = \"\$name, \$shown\""))
        assertTrue(layout.contains("stateDescription = shown"))
        assertTrue(layout.contains("val stacked = fontScale >= 1.5f"))
        assertTrue(layout.contains("val resetWidth = minOf(96.dp * fontScale, available * 0.55f)"))
        assertTrue(layout.contains("val valueWidth = minOf(64.dp * fontScale, available * 0.35f)"))
        assertTrue(layout.contains("val stackedValueWidth = minOf(64.dp * fontScale, available * 0.30f)"))
        assertTrue(layout.contains("Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),\n                    verticalAlignment = Alignment.CenterVertically)"))
        val settingsText = source("HexSettings.kt")
        assertTrue(settingsText.contains("softWrap: Boolean = true"))
        assertTrue(settingsText.contains("softWrap = softWrap"))
        // 320 dp screen minus 48 dp page padding = 272 dp; font 2.0 stacked slots leave 190.4 dp for
        // Reset, enough for German "Zurücksetzen" (~181 dp at 28 sp) on one line, and 48 dp reserve a
        // fixed row height whether Reset is hidden or shown.
        val available = 272f
        val resetSlot = available - minOf(64f * 2f, available * 0.30f)
        assertTrue(resetSlot >= 181f)
        assertTrue(14f * 2f * 1.45f < 48f)

        val otherSlider = source("DeleteWordsRows.kt")
        val body = otherSlider.substringAfter("fun StepSlider(")
        assertTrue(body.contains("steps = (max - min) / step - 1"))
        assertTrue(body.contains("contentDescription = name"))
        assertTrue(body.contains("padding(start = 16.dp, end = 16.dp, top = 4.dp)"))

        val keyboard = source("HexKeyboard.kt")
        assertTrue(keyboard.contains("TypingPreferences.HEIGHT || key == TypingPreferences.CUSTOM_HEIGHT"))
        assertTrue(keyboard.contains("key == TypingPreferences.CUSTOM_HEIGHT_PERCENT") && keyboard.contains("resize()"))
        assertTrue(keyboard.contains("engine.configureTyping(keepWord = true)"))
        assertFalse("the old labs height page is removed", File("src/main/java/ly/anoma/hex/CustomHeightRows.kt").exists())
    }

    @Test fun heightStringsExistInEveryLocaleAndRetiredLabsStringsAreGone() {
        val roots = listOf("src/main/res", "../app/src/main/res", "android/app/src/main/res",
            "../../android/app/src/main/res").map(::File).filter { it.isDirectory }
        val res = roots.first()
        val expectedLabel = mapOf(
            "values" to "Keyboard height",
            "values-de" to "Tastaturhöhe",
            "values-ru" to "Высота клавиатуры",
            "values-tr" to "Klavye yüksekliği",
            "values-zh-rCN" to "键盘高度",
            "values-vi" to "Chiều cao bàn phím")
        val expectedReset = mapOf(
            "values" to "Reset",
            "values-de" to "Zurücksetzen",
            "values-ru" to "Сброс",
            "values-tr" to "Sıfırla",
            "values-zh-rCN" to "重置",
            "values-vi" to "Đặt lại")
        for ((dir, label) in expectedLabel) {
            val keys = keysIn(File(res, dir))
            assertEquals("$dir/settings_keyboard_height", label, keys["settings_keyboard_height"])
            assertEquals("$dir/settings_reset", expectedReset.getValue(dir), keys["settings_reset"])
            assertTrue("$dir/custom_height_percent missing", keys.containsKey("custom_height_percent"))
            assertFalse("$dir/custom_height still exists", keys.containsKey("custom_height"))
            assertFalse("$dir/custom_height_detail still exists", keys.containsKey("custom_height_detail"))
        }
    }
}
