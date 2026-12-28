package ly.anoma.hex.keyboard

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardHintRowTest {
    private val d = 2.625f

    private fun shape(adv: Float, inkL: Float, inkT: Float, inkR: Float, inkB: Float) =
        TextShape(adv, 0.9688f, 0.2412f, 0.7275f, drawAdvance = adv, inkLeft = inkL, inkTop = inkT,
            inkRight = inkR, inkBottom = inkB)

    private val letters = mapOf(
        'Q' to shape(0.7646f, 0.0596f, -0.7373f, 0.7051f, 0.0684f),
        'W' to shape(0.9854f, 0.0254f, -0.7275f, 0.9600f, 0.0000f),
        'E' to shape(0.6011f, 0.0879f, -0.7275f, 0.5356f, 0.0000f),
        'R' to shape(0.6436f, 0.0879f, -0.7275f, 0.6133f, 0.0000f),
        'T' to shape(0.6455f, 0.0479f, -0.7275f, 0.5977f, 0.0000f),
        'Y' to shape(0.6787f, 0.0254f, -0.7275f, 0.6533f, 0.0000f),
        'U' to shape(0.7441f, 0.0879f, -0.7275f, 0.6563f, 0.0117f),
        'I' to shape(0.2686f, 0.0879f, -0.7275f, 0.1807f, 0.0000f),
        'O' to shape(0.7646f, 0.0596f, -0.7373f, 0.7051f, 0.0098f),
        'P' to shape(0.6387f, 0.0879f, -0.7275f, 0.5850f, 0.0000f),
        'A' to shape(0.6899f, 0.0254f, -0.7275f, 0.6645f, 0.0000f),
        ',' to shape(0.2881f, 0.0625f, -0.1016f, 0.2061f, 0.1753f),
    )
    private val digits = listOf(
        shape(0.4067f, 0.0469f, -0.7275f, 0.3188f, 0.0000f),
        shape(0.6099f, 0.0752f, -0.7373f, 0.5386f, 0.0000f),
        shape(0.6177f, 0.0610f, -0.7373f, 0.5581f, 0.0098f),
        shape(0.6460f, 0.0586f, -0.7275f, 0.5884f, 0.0000f),
        shape(0.5933f, 0.0625f, -0.7275f, 0.5337f, 0.0098f),
        shape(0.6201f, 0.0596f, -0.7373f, 0.5605f, 0.0098f),
        shape(0.5659f, 0.0479f, -0.7275f, 0.5181f, 0.0000f),
        shape(0.6187f, 0.0596f, -0.7373f, 0.5591f, 0.0098f),
        shape(0.6201f, 0.0596f, -0.7374f, 0.5605f, 0.0098f),
        shape(0.6309f, 0.0596f, -0.7373f, 0.5713f, 0.0098f),
    )

    private data class Geom(val w: Float, val h: Float, val base: Float, val radius: Float, val landscape: Boolean, val share: Float)

    private fun geom(landscape: Boolean, share: Float): Geom {
        val rows = KeyboardHeight.scaled(KeyRows.of(411f, landscape), share)
        val widthDp = if (landscape) 914.2857f else 411.4f
        val cell = (widthDp - 2 * KeyboardMetrics.SIDE) / 10f
        val w = (cell - KeyboardMetrics.GAP) * d
        val h = rows.key * d
        val base = if (landscape) KeyRows.LANDSCAPE_LABEL_BASE else KeyRows.of(411f, false).key
        return Geom(w, h, base, minOf(KeyboardMetrics.CORNER * d, h / 2f), landscape, share)
    }

    private fun legacy(g: Geom, label: TextShape, hint: TextShape?) =
        KeyLabels.legacySizes(g.w, g.h, d, g.base, 26f, label, hint)

    private fun pageLabelPx(g: Geom, fontScale: Float): Float {
        val w = letters.getValue('W'); val a = letters.getValue('A'); val h2 = digits[1]
        val keys = listOf(w to h2, a to null)
        val legs = keys.map { (l, h) -> legacy(g, l, h).label }
        val limits = keys.map { (l, h) -> KeyLabels.labelLimit(g.w, g.h, d, g.base, 26f, l, h) }
        val cap = KeyLabels.pageLabelCap(legs, limits, fontScale) ?: Float.MAX_VALUE
        return KeyLabels.labelPx(g.w, g.h, d, g.base, 26f, w, h2, fontScale, cap)
    }

    private fun rowKeys(g: Geom, fontScale: Float): List<HintRowKey> {
        val L = pageLabelPx(g, fontScale)
        return "QWERTYUIOP".mapIndexed { i, c ->
            HintRowKey(g.w, g.h, g.radius, letters.getValue(c), digits[i], L)
        }
    }

    private data class B(val l: Float, val t: Float, val r: Float, val b: Float)

    private fun inside(x: Float, y: Float, w: Float, h: Float, r: Float): Boolean {
        if (x < -0.01f || y < -0.01f || x > w + 0.01f || y > h + 0.01f) return false
        val rr = min(r, min(w, h) / 2f)
        if (x < rr && y < rr && (x - rr) * (x - rr) + (y - rr) * (y - rr) > rr * rr + 0.01f) return false
        if (x > w - rr && y < rr && (x - (w - rr)) * (x - (w - rr)) + (y - rr) * (y - rr) > rr * rr + 0.01f) return false
        if (x < rr && y > h - rr && (x - rr) * (x - rr) + (y - (h - rr)) * (y - (h - rr)) > rr * rr + 0.01f) return false
        if (x > w - rr && y > h - rr && (x - (w - rr)) * (x - (w - rr)) + (y - (h - rr)) * (y - (h - rr)) > rr * rr + 0.01f) return false
        return true
    }

    private fun boxInside(b: B, w: Float, h: Float, r: Float) =
        inside(b.l, b.t, w, h, r) && inside(b.r, b.t, w, h, r) && inside(b.l, b.b, w, h, r) && inside(b.r, b.b, w, h, r)

    private fun hintBox(k: HintRowKey, size: Float, top: Float, end: Float): B {
        val vw = kotlin.math.ceil(k.hint.drawAdvance * size - 1e-4f)
        val left = k.width - end - vw
        val baseline = top + k.hint.ascent * size
        return B(left + k.hint.inkLeft * size, baseline + k.hint.inkTop * size,
            left + k.hint.inkRight * size, baseline + k.hint.inkBottom * size)
    }

    private fun labelBox(k: HintRowKey, shape: TextShape, shift: Float): B {
        val origin = (k.width - shape.drawAdvance * k.labelPx) / 2f
        val baseline = k.height / 2f + ((shape.ascent - shape.descent) / 2f) * k.labelPx + shift
        return B(origin + shape.inkLeft * k.labelPx, baseline + shape.inkTop * k.labelPx,
            origin + shape.inkRight * k.labelPx, baseline + shape.inkBottom * k.labelPx)
    }

    private fun dist(a: B, b: B): Float {
        val dx = max(0f, max(a.l - b.r, b.l - a.r))
        val dy = max(0f, max(a.t - b.b, b.t - a.b))
        return kotlin.math.hypot(dx, dy)
    }

    private fun verify(keys: List<HintRowKey>, plan: HintRowPlan, g: Geom, fontScale: Float) {
        if (plan.hidden) {
            assertTrue("hidden plan carries no size", plan.size == 0f && plan.letterShift == 0f)
            return
        }
        val h0 = legacy(g, letters.getValue('W'), digits[1]).hint
        assertTrue("size within allowed scale: ${plan.size}", plan.size <= h0 * min(fontScale, 1.15f) + 0.05f)
        assertTrue("size not below 85%: ${plan.size}", plan.size >= h0 * 0.85f - 0.05f)
        assertTrue("shift <= 2dp", plan.letterShift <= 2f * d + 0.01f && plan.letterShift >= -0.01f)
        assertEquals("common baseline", plan.top + keys.first().hint.ascent * plan.size, plan.baseline, 0.02f)
        val clear = 1.5f * d
        for (k in keys) {
            val hb = hintBox(k, plan.size, plan.top, plan.end)
            assertTrue("hint inside rounded key", boxInside(hb, k.width, k.height, k.radius))
            for (shape in k.labelCases.ifEmpty { listOf(k.label) }) {
                val lb = labelBox(k, shape, plan.letterShift)
                val gap = dist(hb, lb)
                assertTrue("clearance ${gap / d}dp >=1.5dp", gap + 0.03f >= clear)
                assertTrue("label glyph stays in key", boxInside(lb, k.width, k.height, k.radius))
            }
        }
    }

    @Test fun above100RowHintsAreCommonInsideRoundedAndClearWithA105To130Table() {
        println("HINT_TABLE_BEGIN")
        var sawHidden = false
        for (land in listOf(false, true)) for (share in listOf(0.75f, 1f, 1.25f)) {
            val g = geom(land, share)
            for (percent in listOf(105, 110, 115, 120, 125, 130)) {
                val scale = percent / 100f
                val keys = rowKeys(g, scale)
                val plan = HintRow.plan(keys, d, g.base, scale)
                assertNotNull("plan for ${g.landscape}/$share/$percent", plan)
                plan!!
                verify(keys, plan, g, scale)
                if (plan.hidden) sawHidden = true
                val cell = if (plan.hidden) "hidden"
                else String.format("%.1f|%.1f|%.1f", plan.size / d, plan.baseline / d, plan.clearance / d)
                println("HINT_TABLE|${if (land) "landscape" else "portrait"}|${(share * 100).toInt()}%|$percent|$cell")
            }
        }
        println("HINT_TABLE_END")
        assertTrue("hide fallback is exercised", sawHidden)
        // The expected hide boundary: portrait 75% cannot fit cleanly once the hint must shrink below 85%.
        for (percent in listOf(110, 115, 120, 125, 130)) {
            val g = geom(false, 0.75f)
            val plan = HintRow.plan(rowKeys(g, percent / 100f), d, g.base, percent / 100f)!!
            assertTrue("portrait 75% at $percent must hide", plan.hidden)
        }
    }

    @Test fun atAndBelow100KeepTheOldGeometry() {
        for ((land, share) in listOf(false to 0.75f, true to 1.25f)) {
            val g = geom(land, share)
            val keys = rowKeys(g, 1f)
            assertNull("no row planner at 100%", HintRow.plan(keys, d, g.base, 1f))
            assertNull("no row planner below 100%", HintRow.plan(rowKeys(g, 0.85f), d, g.base, 0.85f))
            val w = letters.getValue('W'); val h2 = digits[1]
            val legacy = KeyLabels.legacySizes(g.w, g.h, d, g.base, 26f, w, h2)
            val at100 = KeyLabels.sizes(g.w, g.h, d, g.base, 26f, w, h2, fontScale = 1f)
            assertEquals("100 exact size", legacy.label, at100.label, 0.001f)
            assertEquals("100 exact hint", legacy.hint, at100.hint, 0.001f)
            assertEquals("100 exact hint top", legacy.hintTop, at100.hintTop, 0.001f)
            assertEquals("100 exact hint end", legacy.hintEnd, at100.hintEnd, 0.001f)
            assertFalse("100 hint visible", at100.hintHidden)
            val low = KeyLabels.sizes(g.w, g.h, d, g.base, 26f, w, h2, fontScale = 0.85f)
            assertEquals("below 100 label scales", legacy.label * 0.85f, low.label, 0.05f)
            assertEquals("below 100 hint scales", legacy.hint * 0.85f, low.hint, 0.05f)
            assertEquals("below 100 top kept", legacy.hintTop, low.hintTop, 0.001f)
            assertEquals("below 100 end kept", legacy.hintEnd, low.hintEnd, 0.001f)
            assertFalse("below 100 hint visible", low.hintHidden)
        }
    }

    @Test fun plannerUsesUnionOfBothLabelCases() {
        val lower = shape(0.82f, 0.04f, -0.55f, 0.78f, 0.00f)
        val upper = shape(0.9854f, 0.0254f, -0.7275f, 0.96f, 0.0000f)
        val hint = digits[1]
        val g = geom(false, 1f)
        val labelPx = 26f * d * 1.3f
        val lowerOnly = HintRow.plan(
            listOf(HintRowKey(g.w, g.h, g.radius, lower, hint, labelPx, listOf(lower))), d, g.base, 1.3f)!!
        val both = HintRow.plan(
            listOf(HintRowKey(g.w, g.h, g.radius, lower, hint, labelPx, listOf(lower, upper))), d, g.base, 1.3f)!!
        if (!both.hidden) {
            val k = HintRowKey(g.w, g.h, g.radius, lower, hint, labelPx, listOf(lower, upper))
            val hb = hintBox(k, both.size, both.top, both.end)
            for (shape in listOf(lower, upper)) {
                val lb = labelBox(k, shape, both.letterShift)
                assertTrue("both-case clearance ${dist(hb, lb) / d}dp", dist(hb, lb) >= 1.5f * d - 0.03f)
            }
        }
        assertTrue("union cannot allow a larger hint than the easier single case",
            both.hidden || lowerOnly.size >= both.size - 0.01f)
    }

    @Test fun commaEmojiMarkFollowsTheSameCornerAndClearanceRule() {
        val comma = letters.getValue(',')
        var adjusted = false
        for (land in listOf(false, true)) for (share in listOf(0.75f, 1f, 1.25f)) {
            val g = geom(land, share)
            for (percent in listOf(105, 115, 130)) {
                val scale = percent / 100f
                val labelPx = KeyLabels.labelPx(g.w, g.h, d, g.base, 26f, comma, null, scale)
                val legacy = KeyLabels.legacySizes(g.w, g.h, d, g.base, 26f, null, null)
                val baseSize = maxOf((legacy.hint * 1.15f).roundToInt(), (14f * d).roundToInt()).toFloat()
                val plan = HintRow.iconPlan(g.w, g.h, g.radius, comma, labelPx, baseSize,
                    legacy.hintTop, legacy.hintEnd, d, listOf(comma))
                assertNotNull(plan)
                plan!!
                assertFalse("emoji mark shown at $land/$share/$percent", plan.hidden)
                assertTrue("emoji size at least 85%", plan.size >= baseSize * 0.85f - 0.05f)
                val icon = B(g.w - plan.end - plan.size, plan.top, g.w - plan.end, plan.top + plan.size)
                assertTrue("emoji inside rounded key", boxInside(icon, g.w, g.h, g.radius))
                val lb = labelBox(HintRowKey(g.w, g.h, g.radius, comma, comma, labelPx), comma, plan.letterShift)
                val gap = dist(icon, lb)
                assertTrue("emoji clear of comma outline", gap + 0.03f >= 1.5f * d)
                assertTrue("emoji shift <=2dp", plan.letterShift <= 2f * d + 0.01f)
                if (plan.top > legacy.hintTop.roundToInt().toFloat()) adjusted = true
            }
        }
        assertTrue("height <100 needs the emoji mark moved down from the scaled corner", adjusted)
        val tiny = HintRow.iconPlan(10f * d, 10f * d, 12f * d, letters.getValue(','), 20f * d,
            14f * d, 3f * d, 4.5f * d, d)
        assertTrue("oversized emoji mark hides", tiny != null && tiny.hidden)
    }
}
