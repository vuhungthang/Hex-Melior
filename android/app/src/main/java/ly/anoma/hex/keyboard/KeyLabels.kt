package ly.anoma.hex.keyboard

import kotlin.math.max
import kotlin.math.min

/** A label's shape per pixel of text size, read from its paint: [advance] is how wide its text runs (the wider of
 * its upper and lower case, so shift never makes it overflow), [ascent] and [descent] its line box above and below
 * the baseline, [cap] its capitals' height. */
internal data class TextShape(
    val advance: Float,
    val ascent: Float,
    val descent: Float,
    val cap: Float,
    val drawAdvance: Float = advance,
    val inkLeft: Float = 0f,
    val inkTop: Float = -cap,
    val inkRight: Float = advance,
    val inkBottom: Float = 0f,
)

/** One keycap's label and corner hint, in px: their text sizes and the hint's distance from the top and end. */
internal data class KeyLabelSizes(
    val label: Float,
    val hint: Float,
    val hintTop: Float,
    val hintEnd: Float,
    val hintHidden: Boolean = false,
)

/** How big a key's label and corner hint are drawn. As Gboard's (Gboard 15.1, Pixel 8 emulator, black box): they
 * follow the keyboard, never the system's font size, which Gboard ignores at 1.3 and 2.0 alike. Every size is
 * given for Gboard's letter keycap on a Pixel 8, [REF_WIDTH] by [REF_HEIGHT] dp, and scales by the smallest of
 * three: the keycap's width against [REF_WIDTH]; the screen's own keycap height ([KeyRows], its "base") against
 * [REF_HEIGHT], so a 360 dp phone's letters are its 40.3 dp keys' share (Gboard's capitals are 0.41 of its keycap on
 * every screen); and, when Settings makes the rows shorter, [STRETCH] times the keycap's height against
 * [REF_HEIGHT] (Gboard's capitals never pass 0.48 of a shortened key, and never grow on a taller one). A label
 * never runs past its keycap's sides, and a letter never touches its corner hint: it shrinks until one clears the
 * other, sideways or below. */
internal object KeyLabels {
    const val REF_WIDTH = 35.43f
    const val REF_HEIGHT = 47f
    const val STRETCH = 1.17f
    /** Hex's row-1 digit and symbol hint at the reference keycap, and its distance from the top and end. */
    const val HINT = 9.5f
    const val HINT_TOP = 3f
    const val HINT_END = 4.5f
    /** Room kept clear at each side of a label, and between a letter and its hint. */
    const val SIDE = 3f
    const val CLEAR = 1f

    /** The exact 0.3.0 sizes: the unchanged default at font size 100%. */
    fun legacySizes(width: Float, height: Float, density: Float, base: Float, nominal: Float,
                    label: TextShape?, hint: TextShape?): KeyLabelSizes {
        val scale = min(min(width / (REF_WIDTH * density), base / REF_HEIGHT), STRETCH * height / (REF_HEIGHT * density))
        val hintSize = HINT * density * scale
        val hintTop = HINT_TOP * density * scale
        val hintEnd = HINT_END * density * scale
        var size = nominal * density * scale
        if (label != null && label.advance > 0f) {
            size = min(size, (width - 2 * SIDE * density * scale) / label.advance)
            if (hint != null) {
                val clear = CLEAR * density * scale
                val beside = (width - 2 * (hintEnd + hint.advance * hintSize + clear)) / label.advance
                val hintBottom = hintTop + hint.ascent * hintSize + clear
                val lift = label.cap - (label.ascent - label.descent) / 2
                val under = if (lift > 0f) (height / 2 - hintBottom) / lift else Float.MAX_VALUE
                size = min(size, max(beside, under))
            }
        }
        return KeyLabelSizes(max(size, 0f), hintSize, hintTop, hintEnd)
    }

    /** The largest label px this keycap can hold with the hint at its present size in the corner. */
    fun labelLimit(width: Float, height: Float, density: Float, base: Float, nominal: Float,
                   label: TextShape?, hint: TextShape?): Float {
        if (label == null || label.advance <= 0f) return Float.MAX_VALUE
        val scale = min(min(width / (REF_WIDTH * density), base / REF_HEIGHT), STRETCH * height / (REF_HEIGHT * density))
        val legacy = legacySizes(width, height, density, base, nominal, label, hint)
        var limit = minOf(
            (width - SIDE * density * scale) / label.advance,
            if (label.ascent + label.descent > 0f) height / (label.ascent + label.descent) else Float.MAX_VALUE)
        if (hint != null) {
            val hintSize = HINT * density * scale
            val clear = CLEAR * density * scale
            val beside = (width - 2 * (hint.advance * hintSize + clear)) / label.advance
            val hintBottom = hint.ascent * hintSize + clear
            val lift = label.cap - (label.ascent - label.descent) / 2
            val under = if (lift > 0f) (height / 2 - hintBottom) / lift else Float.MAX_VALUE
            limit = min(limit, max(beside, under))
        }
        return max(limit, legacy.label)
    }

    /** One page's common font size: below 100% scale the smallest default; above 100% grow to the
     * tallest default and the tightest room, never falling below any default. Null at exact 100%. */
    fun pageLabelCap(legacies: List<Float>, limits: List<Float>, fontScale: Float): Float? {
        if (fontScale == 1f || legacies.isEmpty() || limits.isEmpty()) return null
        return if (fontScale < 1f) {
            legacies.min() * fontScale
        } else {
            val maxLegacy = legacies.max()
            val minLimit = limits.min()
            if (minLimit < maxLegacy) null else min(maxLegacy * fontScale, minLimit)
        }
    }

    /** The label's final px, without touching the hint plan (used by row layout before it plans). */
    fun labelPx(width: Float, height: Float, density: Float, base: Float, nominal: Float, label: TextShape?, hint: TextShape?,
                fontScale: Float = 1f, labelCap: Float = Float.MAX_VALUE): Float {
        val legacy = legacySizes(width, height, density, base, nominal, label, hint)
        if (fontScale == 1f || label == null || label.advance <= 0f) return legacy.label
        if (fontScale < 1f) {
            val scaled = legacy.label * fontScale
            return max(min(scaled, labelCap), 0f)
        }
        val limit = labelLimit(width, height, density, base, nominal, label, hint)
        val size = if (labelCap != Float.MAX_VALUE) min(labelCap, limit) else min(legacy.label * fontScale, limit)
        return max(size, 0f)
    }

    /** Sizes for a keycap [width] by [height] px at [density] on a screen whose keycaps are [base] dp tall, for a
     * label [nominal] dp at the reference keycap and shaped [label]; [hint] is the corner hint's shape, or null.
     * At 100% this is exactly [legacySizes]; below 100% both scale down as rc4 did; above 100% the label keeps
     * its scale while the hint follows the row planner (old positioning is not used per key anymore). */
    fun sizes(width: Float, height: Float, density: Float, base: Float, nominal: Float, label: TextShape?, hint: TextShape?,
              fontScale: Float = 1f, labelCap: Float = Float.MAX_VALUE): KeyLabelSizes {
        if (fontScale == 1f) return legacySizes(width, height, density, base, nominal, label, hint)
        val legacy = legacySizes(width, height, density, base, nominal, label, hint)
        if (label == null || label.advance <= 0f) return legacy
        val size = labelPx(width, height, density, base, nominal, label, hint, fontScale, labelCap)
        if (fontScale < 1f) {
            return KeyLabelSizes(size, legacy.hint * fontScale, legacy.hintTop, legacy.hintEnd)
        }
        if (hint == null || legacy.hint <= 0f) {
            return KeyLabelSizes(size, legacy.hint * min(fontScale, 1.15f), legacy.hintTop, legacy.hintEnd)
        }
        val radius = min(KeyboardMetrics.CORNER * density, height / 2f)
        val plan = HintRow.plan(listOf(HintRowKey(width, height, radius, label, hint, size)), density, base, fontScale)
        return if (plan == null || plan.hidden) {
            KeyLabelSizes(size, 0f, plan?.top ?: legacy.hintTop, plan?.end ?: legacy.hintEnd, hintHidden = true)
        } else {
            KeyLabelSizes(size, plan.size, plan.top, plan.end)
        }
    }
}
