package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import java.io.File
import ly.anoma.hex.typing.TypingPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardFontSizeTest {
    private class MemoryPrefs : SharedPreferences {
        val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            @Suppress("UNCHECKED_CAST") ((map[key] as? Set<String>)?.toMutableSet() ?: defValues)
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

    private fun resDir(): File {
        val roots = listOf("src/main/res", "../app/src/main/res", "android/app/src/main/res",
            "../../android/app/src/main/res").map(::File).filter { it.isDirectory }
        return roots.first()
    }

    private fun keysIn(dir: File): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (file in dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".xml") }) {
            val regex = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            for (match in regex.findAll(file.readText())) out[match.groupValues[1]] = match.groupValues[2]
        }
        return out
    }

    private val d = 2.625f
    private val letterW = TextShape(advance = 0.94f, ascent = 0.969f, descent = 0.242f, cap = 0.727f)
    private val letterM = TextShape(advance = 0.88f, ascent = 0.969f, descent = 0.242f, cap = 0.727f)
    private val letterUO = TextShape(advance = 0.86f, ascent = 0.99f, descent = 0.25f, cap = 0.76f)
    private val letterPolish = TextShape(advance = 0.74f, ascent = 0.969f, descent = 0.242f, cap = 0.727f)
    private val letterVietnamese = TextShape(advance = 0.82f, ascent = 0.99f, descent = 0.25f, cap = 0.76f)
    private val digitHint = TextShape(advance = 0.62f, ascent = 0.969f, descent = 0.242f, cap = 0.727f)
    private val symbolHint = TextShape(advance = 0.98f, ascent = 0.969f, descent = 0.242f, cap = 0.727f)
    private val wideLetters = listOf(letterW, letterM, letterUO, letterPolish, letterVietnamese)

    private fun touches(w: Float, h: Float, s: KeyLabelSizes, label: TextShape, hint: TextShape): Boolean {
        val letterRight = (w + label.advance * s.label) / 2
        val letterTop = h / 2 + ((label.ascent - label.descent) / 2 - label.cap) * s.label
        val hintLeft = w - s.hintEnd - hint.advance * s.hint
        val hintBottom = s.hintTop + hint.ascent * s.hint
        return letterRight > hintLeft && letterTop < hintBottom
    }

    @Test fun defaultFontIsExactlyTodayAndPercentRangeIsIndependent() {
        val prefs = TypingPreferences(MemoryPrefs())
        assertEquals(100, prefs.keyboardFontPercent)
        assertEquals(1f, prefs.keyboardFontShare)
        assertEquals(80, KeyboardFont.MIN)
        assertEquals(130, KeyboardFont.MAX)
        assertEquals(5, KeyboardFont.STEP)
        assertEquals(100, KeyboardFont.DEFAULT)
        assertEquals(80, KeyboardFont.clamp(20))
        assertEquals(130, KeyboardFont.clamp(200))
        prefs.keyboardFontPercent = 105
        assertEquals(105, prefs.keyboardFontPercent)
        assertEquals(1.05f, prefs.keyboardFontShare)
        prefs.heightPercent = 115
        assertEquals(115, prefs.heightPercent)
        assertEquals(105, prefs.keyboardFontPercent)

        val pixel8 = KeyLabels.sizes(KeyLabels.REF_WIDTH * d, KeyLabels.REF_HEIGHT * d, d, KeyLabels.REF_HEIGHT,
            26f, letterW, symbolHint)
        val explicitDefault = KeyLabels.sizes(KeyLabels.REF_WIDTH * d, KeyLabels.REF_HEIGHT * d, d, KeyLabels.REF_HEIGHT,
            26f, letterW, symbolHint, fontScale = 1f)
        assertEquals(26f * d, pixel8.label, 0.01f)
        assertEquals(KeyLabels.HINT * d, pixel8.hint, 0.01f)
        assertEquals(pixel8, explicitDefault)
    }

    @Test fun requestedFontScaleScalesLabelsAndHintsWhereRoomAllows() {
        val w = 60f * d; val h = 60f * d
        for ((percent, labelFactor, hintFactor) in listOf(
            Triple(80, 0.8f, 0.8f), Triple(100, 1f, 1f), Triple(110, 1.1f, 1.1f),
            Triple(120, 1.2f, 1.15f), Triple(130, 1.3f, 1.15f))) {
            val s = KeyLabels.sizes(w, h, d, KeyLabels.REF_HEIGHT, 26f, letterW, digitHint, fontScale = percent / 100f)
            assertEquals("label@$percent", 26f * d * labelFactor, s.label, 0.05f)
            assertEquals("hint@$percent", KeyLabels.HINT * d * hintFactor, s.hint, 0.05f)
        }
    }

    @Test fun limitsHoldAtAllHeightsFontsOrientationsAndWideLetters() {
        for (landscape in listOf(false, true)) {
            val keyWidthDp = if (landscape) 85.72f else 35.43f
            val baseDp = if (landscape) KeyRows.LANDSCAPE_LABEL_BASE else KeyRows.of(411f, false).key
            for (heightShare in listOf(0.75f, 1f, 1.25f)) {
                val rows = KeyboardHeight.scaled(KeyRows.of(411f, landscape), heightShare)
                val w = keyWidthDp * d
                val h = rows.key * d
                for (fontPercent in listOf(80, 100, 130)) {
                    val fontScale = fontPercent / 100f
                    val kinds = wideLetters.flatMap { label -> listOf(digitHint, symbolHint).map { hint -> label to hint } }
                    val legacy = kinds.map { (label, hint) -> KeyLabels.legacySizes(w, h, d, baseDp, 26f, label, hint).label }
                    val limits = kinds.map { (label, hint) -> KeyLabels.labelLimit(w, h, d, baseDp, 26f, label, hint) }
                    val common = if (fontScale == 1f) null else KeyLabels.pageLabelCap(legacy, limits, fontScale)
                    for ((idx, pair) in kinds.withIndex()) {
                        val (label, hint) = pair
                        val s = KeyLabels.sizes(w, h, d, baseDp, 26f, label, hint, fontScale,
                            common ?: Float.MAX_VALUE)
                        assertTrue("label non-negative", s.label >= 0f)
                        assertTrue("width@$landscape/$heightShare/$fontPercent", label.advance * s.label <= w + 0.01f)
                        assertTrue("line height fits key@$landscape/$heightShare/$fontPercent",
                            (label.ascent + label.descent) * s.label <= h + 0.01f)
                        if (!s.hintHidden) {
                            assertTrue("hint stays in key@$landscape/$heightShare/$fontPercent",
                                s.hintTop >= 0f && s.hintTop + hint.ascent * s.hint <= h + 0.01f)
                            assertTrue("hint width stays in key@$landscape/$heightShare/$fontPercent",
                                s.hintEnd + hint.advance * s.hint <= w + 0.01f)
                        } else {
                            assertEquals("hidden hint size@$landscape/$heightShare/$fontPercent", 0f, s.hint, 0.01f)
                        }
                        if (fontScale == 1f) assertEquals("exact default@$landscape/$heightShare",
                            legacy[idx], s.label, 0.01f)
                        else assertEquals("one common page limit@$landscape/$heightShare/$fontPercent",
                            common!!, s.label, 0.01f)
                    }
                }
            }
        }
    }

    @Test fun fontSettingUIAndKeyboardPathsAreWired() {
        // The v3 port: font size leaves the Settings home row for Keyboard › Appearance ›
        // Font size on the hub, on the shared StepSlider.
        val hub = source("KeyboardHubPages.kt")
        assertTrue(hub.contains("fun FontSizePage"))
        val fontPage = hub.substringAfter("fun FontSizePage").substringBefore("fun ToolbarActionsPage")
        assertTrue(fontPage.contains("StepSlider("))
        assertTrue(fontPage.contains("R.string.settings_font_size"))
        assertTrue(fontPage.contains("R.string.keyboard_font_percent"))
        assertTrue(fontPage.contains("KeyboardFont.MIN"))
        assertTrue(fontPage.contains("KeyboardFont.MAX"))
        assertTrue(fontPage.contains("KeyboardFont.STEP"))
        assertTrue(fontPage.contains("typing.keyboardFontPercent ="))
        assertFalse(fontPage.contains("Toggle("))
        assertFalse(File("src/main/java/ly/anoma/hex/KeyboardFontRow.kt").exists())
        assertFalse(File("src/main/java/ly/anoma/hex/KeyboardHeightRow.kt").exists())
        assertFalse(File("src/main/java/ly/anoma/hex/KeyboardSettingSlider.kt").exists())
        assertTrue(source("DeleteWordsRows.kt").contains("steps = (max - min) / step - 1"))

        val settings = source("HexSettings.kt")
        assertFalse(settings.contains("KeyboardHeightRow(typing, revision"))
        assertFalse(settings.contains("KeyboardFontRow(typing, revision"))
        assertTrue(settings.contains("Page.FontSize -> FontSizePage(typing, revision)"))

        val keys = source("KeyCap.kt")
        assertTrue(keys.contains("var fontScale = 1f"))
        assertTrue(keys.contains("var labelSizeCap = Float.MAX_VALUE"))
        assertTrue(keys.contains("shape(label") && keys.contains("labelSizeCap"))
        assertTrue(keys.contains("fun legacyLabelPx("))
        assertTrue(keys.contains("fun labelLimitPx("))
        assertTrue(keys.contains("fun hintRowKey("))
        assertTrue(keys.contains("fun iconPlanFor("))
        assertTrue(keys.contains("internal var hintPlan: HintRowPlan?"))
        assertTrue(keys.contains("internal var hintIconPlan: HintIconPlan?"))
        assertTrue(keys.contains("internal var labelCases: List<String> = emptyList()"))
        assertTrue(keys.contains("internal var labelLocale: String? = null"))
        assertTrue(keys.contains("private fun inkShape("))
        assertTrue(keys.contains("private fun labelCaseShapes("))
        assertTrue(keys.contains("private fun labelAdvanceShape("))
        assertTrue(keys.contains("if (fontScale <= 1f) return current"))
        assertTrue(keys.contains("internal fun refreshHintGeometry()"))
        assertTrue(keys.contains("label.translationY = rowShift"))
        assertTrue(keys.contains("if (plan.hidden)") && keys.contains("h.visibility = INVISIBLE"))
        val labels = source("KeyLabels.kt")
        assertTrue(labels.contains("fun legacySizes("))
        assertTrue(labels.contains("fun labelLimit("))
        assertTrue(labels.contains("fun pageLabelCap("))
        assertTrue(labels.contains("fun labelPx("))
        assertTrue(labels.contains("if (fontScale == 1f) return legacySizes"))
        assertTrue(labels.contains("HintRow.plan(listOf(HintRowKey("))
        assertTrue(labels.contains("hintHidden = true"))

        val rowHints = source("HintRow.kt")
        assertTrue(rowHints.contains("internal object HintRow"))
        assertTrue(rowHints.contains("const val CLEARANCE_DP = 1.5f"))
        assertTrue(rowHints.contains("const val MAX_SHIFT_DP = 2f"))
        assertTrue(rowHints.contains("const val MIN_SCALE = 0.85f"))
        assertTrue(rowHints.contains("const val MAX_SCALE = 1.15f"))
        assertTrue(rowHints.contains("boxInsideRounded"))
        assertTrue(rowHints.contains("key.hint.drawAdvance * size"))
        assertTrue(rowHints.contains("key.hint.inkLeft * size"))
        assertTrue(rowHints.contains("val labelCases: List<TextShape> = listOf(label)"))
        assertTrue(rowHints.contains("fun iconPlan("))
        val rowLayout = source("KeyRowLayout.kt")
        assertTrue(rowLayout.contains("HintRow.plan(keyed.map"))
        assertTrue(rowLayout.contains("hintIconPlan = icon"))
        assertTrue(rowLayout.contains("rowShift = shift"))
        assertTrue(rowLayout.contains("hintPlan = null"))
        assertTrue(rowLayout.contains("fun replanHints()"))
        assertTrue(rowLayout.contains("applyHintPlans(fitted)"))
        assertTrue(rowLayout.contains("refreshHintGeometry()"))

        val plane = source("KeyPlaneView.kt")
        assertTrue(plane.contains("fontScale = fontScale"))
        assertTrue(plane.contains("letterFits"))
        assertTrue(plane.contains("legacyLabelPx(keyWidth, fit.heightPx.toFloat())"))
        assertTrue(plane.contains("KeyLabels.pageLabelCap(kinds, limits, fontScale)"))
        assertTrue(plane.contains("if (fontScale == 1f)"))
        assertTrue(plane.contains("fit.key.labelSizeCap = Float.MAX_VALUE"))
        assertTrue(plane.contains("override fun onMeasure("))
        assertTrue(plane.contains("LetterCase.upper(c, page.letterLayout)"))
        assertTrue(plane.contains("k.labelCases ="))
        assertTrue(plane.contains("comma.labelCases = listOf(commaLabel)"))
        assertTrue(plane.contains("private fun replanHintRows()"))
        assertTrue(plane.contains("val shiftOnly = page.copy(shifted = shown.shifted, locked = shown.locked) == shown"))
        assertTrue(plane.contains("if (!shiftOnly) replanHintRows()"))
        assertTrue(plane.contains("bottom.replanHints()"))
        val relabel = plane.substringAfter("private fun relabel(").substringBefore("/** Labs")
        assertFalse("Shift-only relabel never replans", relabel.contains("replanHints"))

        val popup = source("LetterFeedback.kt")
        assertTrue(popup.contains("fontScale: Float = 1f"))
        assertTrue(popup.contains("internal object PopupText"))
        assertTrue(popup.contains("PopupText.fitPx("))
        assertTrue(popup.contains("TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, baseSp"))
        assertTrue(popup.contains("if (fontScale == 1f) {\n            basePx"))
        assertTrue(popup.contains("36f * fontScale"))
        assertTrue(popup.contains("setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx)"))

        val strip = source("StripView.kt")
        assertTrue(strip.contains("ime.feedback.keyboardFontShare"))
        assertTrue(strip.contains("StripText.SIZE * fontScale"))
        assertTrue(strip.contains("Word(context, fontScale)"))

        val keyboard = source("HexKeyboard.kt")
        assertTrue(keyboard.contains("key == TypingPreferences.KEYBOARD_FONT_PERCENT"))
        assertTrue(keyboard.contains("feedback.keyboardFontShare"))
        assertTrue(keyboard.contains("engine.configureTyping(keepWord = true)"))
        val view = source("KeyboardView.kt")
        assertTrue(view.contains("keyboardFontShare = ime.feedback.keyboardFontShare"))
        assertTrue(view.contains("size.share == share && keyboardFontShare == fontShare"))
        assertTrue(view.contains("LetterFeedback(this, paints, keyboardFontShare)"))

        val panel = source("ListeningPanel.kt")
        assertFalse("recording panel does not follow keyboard font slider", panel.contains("keyboardFont"))
        val app = source("MainActivity.kt")
        assertFalse("app pages follow Android font size, not keyboard font", app.contains("keyboardFont"))
        assertFalse("settings layout follows Android font size", settings.contains("keyboardFontShare"))
        val size = source("KeyboardSize.kt")
        assertTrue(size.contains("internal object KeyboardFont"))
    }

    @Test fun fontSizeLabelExistsInEveryLocaleWithReset() {
        val expected = mapOf(
            "values" to "Font size",
            "values-de" to "Schriftgröße",
            "values-ru" to "Размер шрифта",
            "values-tr" to "Yazı boyutu",
            "values-zh-rCN" to "字体大小",
            "values-vi" to "Cỡ chữ")
        val res = resDir()
        for ((dir, label) in expected) {
            val keys = keysIn(File(res, dir))
            assertEquals("$dir/settings_keyboard_font_size", label, keys["settings_keyboard_font_size"])
            assertTrue("$dir/settings_reset", keys["settings_reset"].orEmpty().isNotBlank())
            assertTrue("$dir/custom_height_percent", keys["custom_height_percent"].orEmpty().isNotBlank())
            assertFalse("$dir explanation string", keys.containsKey("keyboard_font_size_detail"))
        }
    }
}
