package ly.anoma.hex.keyboard

import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** One hinted key's drawn shapes and keycap: the label and corner hint ink and the label's final px. */
internal data class HintRowKey(
    val width: Float,
    val height: Float,
    val radius: Float,
    val label: TextShape,
    val hint: TextShape,
    val labelPx: Float,
    /** Every case this key can draw in its row's locale (small and capital); the row plans for their union. */
    val labelCases: List<TextShape> = listOf(label),
)

/** One row's shared corner hint geometry: size, top margin, baseline, right-edge inset and letter shift. */
internal data class HintRowPlan(
    val hidden: Boolean,
    val size: Float,
    val top: Float,
    val end: Float,
    val baseline: Float,
    val letterShift: Float,
    val clearance: Float,
)

/** A corner icon's geometry (the emoji mark on the comma key), checked by the same rules. */
internal data class HintIconPlan(
    val hidden: Boolean,
    val size: Float,
    val top: Float,
    val end: Float,
    val clearance: Float,
    val letterShift: Float = 0f,
)

/** Above-100% corner hints: one common size, baseline and right inset for the whole row, inside the rounded
 * keycap and clear of the letter's ink. Letters may move down up to 2 dp; the hint may shrink to 85% of its
 * 0.3.0 size; if even that cannot fit cleanly the row's hints are hidden. Below and at 100% this is unused. */
internal object HintRow {
    const val CLEARANCE_DP = 1.5f
    const val MAX_SHIFT_DP = 2f
    const val MIN_SCALE = 0.85f
    const val MAX_SCALE = 1.15f
    /** The ratio model draws from 1000 px outlines; real-size glyph bounds/hinting can be ~1 px tighter. */
    private const val DEVICE_ROUNDING_PAD_PX = 1.5f
    /** Real anti-aliased hint ink reaches past the advance box; keep that fringe inside the rounded corner. */
    private const val CORNER_INSET_PAD_PX = 2f
    private const val EPS = 0.01f

    private data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float)

    private fun insideRounded(x: Float, y: Float, w: Float, h: Float, radius: Float): Boolean {
        if (x < -EPS || y < -EPS || x > w + EPS || y > h + EPS) return false
        val r = min(radius, min(w, h) / 2f).coerceAtLeast(0f)
        if (r <= 0f) return true
        val inTopLeft = x < r && y < r
        if (inTopLeft) {
            val dx = x - r; val dy = y - r
            if (dx * dx + dy * dy > r * r + EPS) return false
        }
        val inTopRight = x > w - r && y < r
        if (inTopRight) {
            val dx = x - (w - r); val dy = y - r
            if (dx * dx + dy * dy > r * r + EPS) return false
        }
        val inBottomLeft = x < r && y > h - r
        if (inBottomLeft) {
            val dx = x - r; val dy = y - (h - r)
            if (dx * dx + dy * dy > r * r + EPS) return false
        }
        val inBottomRight = x > w - r && y > h - r
        if (inBottomRight) {
            val dx = x - (w - r); val dy = y - (h - r)
            if (dx * dx + dy * dy > r * r + EPS) return false
        }
        return true
    }

    private fun boxInsideRounded(b: Box, w: Float, h: Float, radius: Float): Boolean =
        insideRounded(b.left, b.top, w, h, radius) && insideRounded(b.right, b.top, w, h, radius) &&
            insideRounded(b.left, b.bottom, w, h, radius) && insideRounded(b.right, b.bottom, w, h, radius)

    private fun boxDistance(a: Box, b: Box): Float {
        val dx = max(0f, max(a.left - b.right, b.left - a.right))
        val dy = max(0f, max(a.top - b.bottom, b.top - a.bottom))
        return hypot(dx, dy)
    }

    private fun hintBox(key: HintRowKey, size: Float, top: Float, end: Float): Box {
        // TextView wraps the actual text advance; the key's ink bounds are relative to the text origin.
        val viewWidth = ceil(key.hint.drawAdvance * size - 1e-4f).coerceAtLeast(0f)
        val left = key.width - end - viewWidth
        val baseline = top + key.hint.ascent * size
        return Box(
            left + key.hint.inkLeft * size,
            baseline + key.hint.inkTop * size,
            left + key.hint.inkRight * size,
            baseline + key.hint.inkBottom * size,
        )
    }

    private fun labelBox(label: TextShape, labelPx: Float, width: Float, height: Float, shift: Float): Box {
        val origin = (width - label.drawAdvance * labelPx) / 2f
        val baseline = height / 2f + ((label.ascent - label.descent) / 2f) * labelPx + shift
        return Box(
            origin + label.inkLeft * labelPx,
            baseline + label.inkTop * labelPx,
            origin + label.inkRight * labelPx,
            baseline + label.inkBottom * labelPx,
        )
    }

    private fun unionBox(boxes: List<Box>): Box = Box(
        boxes.minOf { it.left }, boxes.minOf { it.top },
        boxes.maxOf { it.right }, boxes.maxOf { it.bottom })

    private fun labelUnion(key: HintRowKey, shift: Float): Box {
        val shapes = key.labelCases.ifEmpty { listOf(key.label) }
        return unionBox(shapes.map { labelBox(it, key.labelPx, key.width, key.height, shift) })
    }

    private fun labelUnion(labelCases: List<TextShape>, labelPx: Float, width: Float, height: Float, shift: Float): Box =
        unionBox(labelCases.ifEmpty { emptyList<TextShape>() }.ifEmpty {
            // only reached if a caller passes no label case at all
            listOf(TextShape(0f, 0f, 0f, 0f))
        }.map { labelBox(it, labelPx, width, height, shift) })

    private fun legacyHint(width: Float, height: Float, density: Float, base: Float): KeyLabelSizes =
        KeyLabels.legacySizes(width, height, density, base, 26f, null, null)

    /** The row's common hint geometry for [fontScale] > 1, or null below/at 100%. */
    fun plan(keys: List<HintRowKey>, density: Float, base: Float, fontScale: Float): HintRowPlan? {
        if (keys.isEmpty() || fontScale <= 1f) return null
        val first = keys.first()
        val legacy = legacyHint(first.width, first.height, density, base)
        val top = legacy.hintTop.roundToInt().toFloat()
        val end = legacy.hintEnd.roundToInt().toFloat() + CORNER_INSET_PAD_PX
        val baseBaseline = top
        val lower = keys.maxOf { k -> legacyHint(k.width, k.height, density, base).hint * MIN_SCALE }
        val upper = keys.minOf { k -> legacyHint(k.width, k.height, density, base).hint * min(fontScale, MAX_SCALE) }
        fun hidden() = HintRowPlan(true, 0f, top, end, baseBaseline, 0f, 0f)
        if (lower > upper || upper <= 0f) return hidden()
        val clear = CLEARANCE_DP * density + DEVICE_ROUNDING_PAD_PX
        val maxShift = MAX_SHIFT_DP * density

        fun cornerOk(size: Float): Boolean = keys.all { k ->
            boxInsideRounded(hintBox(k, size, top, end), k.width, k.height, k.radius)
        }
        fun labelsOk(shift: Float): Boolean = keys.all { k ->
            boxInsideRounded(labelUnion(k, shift), k.width, k.height, k.radius)
        }
        fun clearanceAt(size: Float, shift: Float): Float? {
            if (!labelsOk(shift)) return null
            var minClear = Float.MAX_VALUE
            for (k in keys) {
                val h = hintBox(k, size, top, end)
                val l = labelUnion(k, shift)
                val dist = boxDistance(h, l)
                if (dist + 1e-4f < clear) return null
                if (dist < minClear) minClear = dist
            }
            return minClear
        }
        if (!cornerOk(upper)) return hidden()
        // Smaller hints improve clearances but move nearer the rounded corner; find the common range.
        val cornerMin = if (cornerOk(lower)) lower else {
            var lo = lower; var hi = upper
            repeat(18) {
                val mid = (lo + hi) / 2f
                if (cornerOk(mid)) hi = mid else lo = mid
            }
            hi
        }
        fun maxClearSize(shift: Float): Float? {
            if (!labelsOk(shift)) return null
            if (clearanceAt(upper, shift) != null) return upper
            if (clearanceAt(0f, shift) == null) return null
            var lo = 0f; var hi = upper
            repeat(20) {
                val mid = (lo + hi) / 2f
                if (clearanceAt(mid, shift) != null) lo = mid else hi = mid
            }
            return lo
        }
        val shiftCap = when {
            !labelsOk(0f) -> return hidden()
            labelsOk(maxShift) -> maxShift
            else -> {
                var lo = 0f; var hi = maxShift
                repeat(18) {
                    val mid = (lo + hi) / 2f
                    if (labelsOk(mid)) lo = mid else hi = mid
                }
                lo
            }
        }
        val maxSize = maxClearSize(shiftCap) ?: return hidden()
        val best = min(upper, maxSize)
        if (best + 1e-4f < lower || best + 1e-4f < cornerMin) return hidden()
        val chosenSize = best.coerceIn(max(lower, cornerMin), upper)
        if (!cornerOk(chosenSize)) return hidden()
        // Use the least letter shift that still clears the letter at the chosen size.
        var shift = shiftCap
        if (clearanceAt(chosenSize, 0f) != null) {
            shift = 0f
        } else if (clearanceAt(chosenSize, shiftCap) == null) {
            return hidden()
        } else {
            var lo = 0f; var hi = shiftCap
            repeat(18) {
                val mid = (lo + hi) / 2f
                if (clearanceAt(chosenSize, mid) != null) hi = mid else lo = mid
            }
            shift = hi
        }
        val clearance = clearanceAt(chosenSize, shift) ?: return hidden()
        val baseline = top + first.hint.ascent * chosenSize
        return HintRowPlan(false, chosenSize, top, end, baseline, shift, clearance)
    }

    /** The comma key's corner icon (emoji mark): same rounded-corner and ink-clearance rules. */
    fun iconPlan(
        width: Float, height: Float, radius: Float,
        label: TextShape, labelPx: Float,
        baseSize: Float, baseTop: Float, baseEnd: Float,
        density: Float,
        labelCases: List<TextShape> = listOf(label),
    ): HintIconPlan? {
        if (baseSize <= 0f) return null
        val baseT = baseTop.roundToInt().toFloat()
        val baseE = baseEnd.roundToInt().toFloat()
        val maxTop = height - baseSize
        val maxEnd = width - baseSize
        if (maxTop < 0f || maxEnd < 0f) return HintIconPlan(true, 0f, baseT, baseE, 0f)
        fun box(size: Float, top: Float, end: Float) = Box(width - end - size, top, width - end, top + size)
        fun inside(size: Float, top: Float, end: Float) =
            boxInsideRounded(box(size, top, end), width, height, radius)
        val basePlacement = run {
            if (inside(baseSize, baseT, baseE)) baseT to baseE
            else {
                var t = baseT
                while (t <= maxTop + EPS && !inside(baseSize, t, baseE)) t += 1f
                if (inside(baseSize, t, baseE)) t to baseE
                else {
                    var e = baseE
                    while (e <= maxEnd + EPS && !inside(baseSize, baseT, e)) e += 1f
                    if (inside(baseSize, baseT, e)) baseT to e
                    else {
                        var found: Pair<Float, Float>? = null
                        var tt = baseT
                        while (tt <= maxTop + EPS && found == null) {
                            var ee = baseE
                            while (ee <= maxEnd + EPS && found == null) {
                                if (inside(baseSize, tt, ee)) found = tt to ee
                                ee += 1f
                            }
                            tt += 1f
                        }
                        found
                    }
                }
            }
        }
        val clear = CLEARANCE_DP * density + DEVICE_ROUNDING_PAD_PX
        val minSize = baseSize * MIN_SCALE
        val clearPx = clear
        fun clearanceAt(size: Float, shift: Float, top: Float, end: Float): Float? {
            val l = labelUnion(labelCases.ifEmpty { listOf(label) }, labelPx, width, height, shift)
            if (!boxInsideRounded(l, width, height, radius)) return null
            val b = box(size, top, end)
            if (box(size, top, end).left < -EPS || b.right > width + EPS || b.top < -EPS || b.bottom > height + EPS) return null
            if (!boxInsideRounded(b, width, height, radius)) return null
            val dist = boxDistance(b, l)
            return if (dist + 1e-4f < clearPx) null else dist
        }
        val baseClear = basePlacement?.let { (t, e) -> clearanceAt(baseSize, 0f, t, e) }
        // Standard comma keys already have plenty of room; find a safe placement that preserves the base
        // top/end when it fits, and otherwise lets it shrink down to 85% before hiding.
        if (basePlacement != null && baseClear != null) {
            return HintIconPlan(false, baseSize, basePlacement.first, basePlacement.second, baseClear)
        }
        if (basePlacement == null) return HintIconPlan(true, 0f, baseT, baseE, 0f)
        var shift = 0f
        val maxShift = MAX_SHIFT_DP * density
        if (clearanceAt(baseSize, maxShift, basePlacement.first, basePlacement.second) != null) {
            var lo = 0f; var hi = maxShift
            repeat(18) {
                val mid = (lo + hi) / 2f
                if (clearanceAt(baseSize, mid, basePlacement.first, basePlacement.second) != null) hi = mid else lo = mid
            }
            shift = hi
            val c = clearanceAt(baseSize, shift, basePlacement.first, basePlacement.second)!!
            return HintIconPlan(false, baseSize, basePlacement.first, basePlacement.second, c, shift)
        }
        // Shrinking the corner icon raises its bottom and moves its left edge away from the label.
        if (clearanceAt(minSize, maxShift, basePlacement.first, basePlacement.second) == null) {
            return HintIconPlan(true, 0f, baseT, baseE, 0f)
        }
        var lo = minSize; var hi = baseSize
        repeat(18) {
            val mid = (lo + hi) / 2f
            if (clearanceAt(mid, maxShift, basePlacement.first, basePlacement.second) != null) lo = mid else hi = mid
        }
        val size = lo
        var shiftLo = 0f; var shiftHi = maxShift
        repeat(18) {
            val mid = (shiftLo + shiftHi) / 2f
            if (clearanceAt(size, mid, basePlacement.first, basePlacement.second) != null) shiftHi = mid else shiftLo = mid
        }
        shift = shiftHi
        val c = clearanceAt(size, shift, basePlacement.first, basePlacement.second) ?: return HintIconPlan(true, 0f, baseT, baseE, 0f)
        return HintIconPlan(false, size, basePlacement.first, basePlacement.second, c, shift)
    }
}
