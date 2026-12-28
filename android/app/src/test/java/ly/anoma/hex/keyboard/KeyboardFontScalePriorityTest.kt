package ly.anoma.hex.keyboard

import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardFontScalePriorityTest {
    private val d = 2.625f
    private val wShape = TextShape(advance = 0.94f, ascent = 0.969f, descent = 0.242f, cap = 0.727f)
    private val aShape = TextShape(advance = 0.63f, ascent = 0.969f, descent = 0.242f, cap = 0.727f)
    private val digitHint = TextShape(advance = 0.62f, ascent = 0.969f, descent = 0.242f, cap = 0.727f)

    private fun touches(w: Float, h: Float, s: KeyLabelSizes, label: TextShape, hint: TextShape): Boolean {
        val letterRight = (w + label.advance * s.label) / 2
        val letterTop = h / 2 + ((label.ascent - label.descent) / 2 - label.cap) * s.label
        val hintLeft = w - s.hintEnd - hint.advance * s.hint
        val hintBottom = s.hintTop + hint.ascent * s.hint
        return letterRight > hintLeft && letterTop < hintBottom
    }

    private fun keyGeometry(landscape: Boolean, share: Float): Triple<Float, Float, Float> {
        val rows = KeyboardHeight.scaled(KeyRows.of(411f, landscape), share)
        val widthDp = if (landscape) 914.2857f else 411.4f
        val cell = (widthDp - 2 * KeyboardMetrics.SIDE) / 10f
        val keyWidth = (cell - KeyboardMetrics.GAP) * d
        val base = if (landscape) KeyRows.LANDSCAPE_LABEL_BASE else KeyRows.of(411f, false).key
        return Triple(keyWidth, rows.key * d, base)
    }

    @Test fun letterSizeNeverFallsAsFontSettingRisesAndGrowsAtLeast15PercentAtNormalHeight() {
        for (landscape in listOf(false, true)) for (share in listOf(0.75f, 1f, 1.25f)) {
            val (w, h, base) = keyGeometry(landscape, share)
            var previousW = 0f
            var previousA = 0f
            var at100 = 0f
            for (percent in listOf(80, 90, 100, 110, 120, 130)) {
                val scale = percent / 100f
                val sw = KeyLabels.sizes(w, h, d, base, 26f, wShape, digitHint, fontScale = scale)
                val sa = KeyLabels.sizes(w, h, d, base, 26f, aShape, null, fontScale = scale)
                assertTrue("W@$landscape/$share/$percent must not fall: ${sw.label} < $previousW",
                    sw.label >= previousW - 0.01f)
                assertTrue("A@$landscape/$share/$percent must not fall: ${sa.label} < $previousA",
                    sa.label >= previousA - 0.01f)
                if (percent <= 100) {
                    assertEquals("no touch@$landscape/$share/$percent", false, touches(w, h, sw, wShape, digitHint))
                }
                if (percent > 100) {
                    val h0 = KeyLabels.sizes(w, h, d, base, 26f, wShape, digitHint, fontScale = 1f).hint
                    if (sw.hintHidden) {
                        assertEquals("hidden hint has no size@$landscape/$share/$percent", 0f, sw.hint, 0.01f)
                    } else {
                        assertTrue("hint at most 115%@$landscape/$share/$percent", sw.hint <= h0 * 1.15f + 0.02f)
                        assertTrue("hint not below 85%@$landscape/$share/$percent", sw.hint >= h0 * 0.85f - 0.02f)
                        assertTrue("hint stays inside the key@$landscape/$share/$percent",
                            sw.hintTop >= 0f && sw.hintEnd >= 0f)
                    }
                }
                if (percent == 100) at100 = sw.label
                previousW = sw.label; previousA = sa.label
            }
            if (share == 1f) {
                val at130 = KeyLabels.sizes(w, h, d, base, 26f, wShape, digitHint, fontScale = 1.3f).label
                assertTrue("height 100% at 130% must be at least 15% larger@$landscape: $at100 -> $at130",
                    at130 >= at100 * 1.15f - 0.01f)
            }
        }
    }

    private data class PageKey(val name: String, val label: TextShape, val hint: TextShape?)

    private val pageKeys = listOf(
        PageKey("W", wShape, digitHint),
        PageKey("A", aShape, null))
    private val digitSymbolKeys = listOf(
        PageKey("1", TextShape(0.62f, 0.969f, 0.242f, 0.727f), null),
        PageKey("@", TextShape(0.98f, 0.969f, 0.242f, 0.727f), null),
        PageKey("!", TextShape(0.54f, 0.969f, 0.242f, 0.727f), null))

    private fun pageActual(w: Float, h: Float, base: Float, keys: List<PageKey>, fontScale: Float): List<Float> {
        val legacies = keys.map { KeyLabels.legacySizes(w, h, d, base, 26f, it.label, it.hint).label }
        val limits = keys.map { KeyLabels.labelLimit(w, h, d, base, 26f, it.label, it.hint) }
        val cap = KeyLabels.pageLabelCap(legacies, limits, fontScale) ?: Float.MAX_VALUE
        return keys.map { KeyLabels.sizes(w, h, d, base, 26f, it.label, it.hint, fontScale, cap).label }
    }

    @Test fun oneCommonPageSizeIsMonotonicKeepsDefaultExactAndCoversDigitsAndSymbols() {
        for (landscape in listOf(false, true)) for (share in listOf(0.75f, 1f, 1.25f)) {
            val (w, h, base) = keyGeometry(landscape, share)
            for ((kind, keys) in listOf("letters" to pageKeys, "digits/symbols" to digitSymbolKeys)) {
                val percentSizes = listOf(80, 90, 100, 110, 120, 130).map { it to it / 100f }.map { (percent, scale) ->
                    percent to (scale to pageActual(w, h, base, keys, scale))
                }
                for ((percent, value) in percentSizes) {
                    val (scale, actual) = value
                    if (scale == 1f) {
                        val legacies = keys.map { KeyLabels.legacySizes(w, h, d, base, 26f, it.label, it.hint).label }
                        for (i in keys.indices) assertEquals("exact 0.3.0 at 100% $kind/$landscape/$share/${keys[i].name}",
                            legacies[i], actual[i], 0.01f)
                    } else {
                        for (i in 1 until keys.size) assertEquals("one common page size $kind/$landscape/$share/$percent",
                            actual[0], actual[i], 0.01f)
                    }
                    for (i in keys.indices) {
                        assertTrue("page size non-negative $kind/$landscape/$share/$percent", actual[i] >= 0f)
                        val hint = keys[i].hint
                        if (hint != null && scale > 1f) {
                            val s = KeyLabels.sizes(w, h, d, base, 26f, keys[i].label, hint, scale,
                                KeyLabels.pageLabelCap(keys.map { KeyLabels.legacySizes(w, h, d, base, 26f, it.label, it.hint).label },
                                    keys.map { KeyLabels.labelLimit(w, h, d, base, 26f, it.label, it.hint) }, scale) ?: Float.MAX_VALUE)
                            val h0 = KeyLabels.legacySizes(w, h, d, base, 26f, keys[i].label, hint).hint
                            if (s.hintHidden) {
                                assertEquals("hidden hint has no size $kind/$landscape/$share/$percent", 0f, s.hint, 0.01f)
                            } else {
                                assertTrue("hint at most 115% $kind/$landscape/$share/$percent", s.hint <= h0 * 1.15f + 0.02f)
                                assertTrue("hint not below 85% $kind/$landscape/$share/$percent", s.hint >= h0 * 0.85f - 0.02f)
                            }
                        }
                    }
                }
                for (i in keys.indices) {
                    val sizes = percentSizes.map { it.second.second[i] }
                    for (j in 1 until sizes.size) assertTrue("page monotonic $kind/$landscape/$share/${keys[i].name} at ${percentSizes[j].first}",
                        sizes[j] >= sizes[j - 1] - 0.01f)
                }
                if (share == 1f) {
                    val at100 = percentSizes.first { it.first == 100 }.second.second
                    val at130 = percentSizes.last().second.second
                    for (i in keys.indices) assertTrue("height 100 130% grows at least 15% $kind/$landscape/${keys[i].name}: ${at100[i]} -> ${at130[i]}",
                        at130[i] >= at100[i] * 1.15f - 0.01f)
                }
            }
        }
    }

    @Test fun popupFitIsMonotonicAndDefaultExact() {
        val basePx = PopupText.basePx(27f, 1f, 1f, 2.625f)
        val baseWidth = 0.94f * basePx
        val baseLine = 1.211f * basePx
        var previous = 0f
        for (percent in listOf(80, 90, 100, 110, 120, 130)) {
            val scale = percent / 100f
            val rowHeightPx = (36f * (if (scale == 1f) 1f else scale)).roundToInt() * 2.625f
            val maxHeight = rowHeightPx - 2f * 2.625f
            val target = PopupText.basePx(27f, 1f, scale, 2.625f)
            val fit = if (scale == 1f) target else PopupText.fitPx(target, baseWidth, baseLine,
                (37.43f * 2.625f), maxHeight)
            assertTrue("popup must not fall at $percent", fit >= previous - 0.01f)
            if (scale == 1f) assertEquals("popup exact at 100%", basePx, fit, 0.01f)
            previous = fit
        }
        val at100 = PopupText.basePx(27f, 1f, 1f, 2.625f)
        val at130 = PopupText.fitPx(PopupText.basePx(27f, 1f, 1.3f, 2.625f), baseWidth, baseLine,
            37.43f * 2.625f, 47f * 2.625f - 2f * 2.625f)
        assertTrue("popup at 130%% is larger than 100%%: $at100 -> $at130", at130 > at100)
    }

    @Test fun actualDrawnPxTableAndRequirements() {
        val interW = TextShape(0.9854f, 0.9688f, 0.2412f, 0.727f)
        val interA = TextShape(0.6899f, 0.9688f, 0.2412f, 0.727f)
        val inter2 = TextShape(0.6099f, 0.9688f, 0.2412f, 0.727f)
        val tableKeys = listOf(PageKey("W", interW, inter2), PageKey("A", interA, null))
        println("FONT_TABLE_BEGIN")
        for (landscape in listOf(false, true)) {
            for (share in listOf(0.75f, 1f, 1.25f)) {
                val (w, h, base) = keyGeometry(landscape, share)
                val cells = listOf(80, 90, 100, 110, 120, 130).map { percent ->
                    val scale = percent / 100f
                    val sizes = pageActual(w, h, base, tableKeys, scale)
                    val wPx = String.format("%.1f", sizes[0])
                    val aPx = String.format("%.1f", sizes[1])
                    if (wPx == aPx) wPx else "$wPx/$aPx"
                }
                println("FONT_TABLE|${if (landscape) "landscape" else "portrait"}|${(share * 100).toInt()}%|" + cells.joinToString("|"))
                assertTrue("table has 6 columns", cells.size == 6)
                if (share == 1f) {
                    val at100 = pageActual(w, h, base, tableKeys, 1f)
                    val at130 = pageActual(w, h, base, tableKeys, 1.3f)
                    for (i in tableKeys.indices) assertTrue("actual Inter 130/100 >=15% $landscape/${tableKeys[i].name}: ${at100[i]} -> ${at130[i]}",
                        at130[i] >= at100[i] * 1.15f - 0.01f)
                }
            }
        }
        println("FONT_TABLE_END")
        val k = pageKeys.first()
        val (w, h, base) = keyGeometry(false, 1f)
        val s100 = KeyLabels.sizes(w, h, d, base, 26f, k.label, k.hint, fontScale = 1f)
        val s130 = KeyLabels.sizes(w, h, d, base, 26f, k.label, k.hint, fontScale = 1.3f)
        assertTrue("representative height100 130/100 >=1.15", s130.label >= s100.label * 1.15f)
    }

    @Test fun defaultFontIsExactlyThe030DrawingAtEveryHeightAndOrientation() {
        for (landscape in listOf(false, true)) for (share in listOf(0.75f, 1f, 1.25f)) {
            val (w, h, base) = keyGeometry(landscape, share)
            val scale = minOf(
                minOf(w / (KeyLabels.REF_WIDTH * d), base / KeyLabels.REF_HEIGHT),
                KeyLabels.STRETCH * h / (KeyLabels.REF_HEIGHT * d))
            val hint = KeyLabels.HINT * d * scale
            val hintTop = KeyLabels.HINT_TOP * d * scale
            val hintEnd = KeyLabels.HINT_END * d * scale
            val clear = KeyLabels.CLEAR * d * scale
            var expected = 26f * d * scale
            expected = minOf(expected, (w - 2 * KeyLabels.SIDE * d * scale) / wShape.advance)
            val beside = (w - 2 * (hintEnd + digitHint.advance * hint + clear)) / wShape.advance
            val hintBottom = hintTop + digitHint.ascent * hint + clear
            val lift = wShape.cap - (wShape.ascent - wShape.descent) / 2
            val under = (h / 2 - hintBottom) / lift
            expected = minOf(expected, maxOf(beside, under)).coerceAtLeast(0f)
            val actual = KeyLabels.sizes(w, h, d, base, 26f, wShape, digitHint, fontScale = 1f)
            assertEquals("legacy label@$landscape/$share", expected, actual.label, 0.02f)
            assertEquals("legacy hint@$landscape/$share", hint, actual.hint, 0.02f)
            assertEquals("legacy hintTop@$landscape/$share", hintTop, actual.hintTop, 0.02f)
            assertEquals("legacy hintEnd@$landscape/$share", hintEnd, actual.hintEnd, 0.02f)
        }
    }
}
