package ly.anoma.hex.keyboard

import android.content.Context
import android.view.View
import android.view.ViewGroup
import kotlin.math.roundToInt

/** One row of keys on a grid of cells. Each key's keycap spans its cells less half the gap on each
 * side; its touch target runs to the middle of the gaps around it, and the first and last keys'
 * reach the row's ends, so every point of the row types a key. A key's padding is its keycap's
 * place inside its target. Keys are read left to right by where they start, and a gone key takes no
 * room, so [place] can move a key in place without taking it out of the row (a finger already on
 * another key keeps its press). */
internal class KeyRowLayout(context: Context, private val cells: Float, private val side: Float,
                            private val gap: Float, private val insetTop: Int, private val insetBottom: Int) : ViewGroup(context) {
    private class Span(val start: Float, val width: Float) : LayoutParams(MATCH_PARENT, MATCH_PARENT)

    fun add(view: View, start: Float, width: Float) = addView(view, Span(start, width))

    /** Moves [view], already in the row, to [start] and [width] cells. */
    fun place(view: View, start: Float, width: Float) {
        val span = view.layoutParams as Span
        if (span.start != start || span.width != width) view.layoutParams = Span(start, width)
    }

    private fun span(v: View) = v.layoutParams as Span
    private fun shown(): List<View> {
        val out = ArrayList<View>(childCount)
        for (i in 0 until childCount) getChildAt(i).takeIf { it.visibility != GONE }?.let(out::add)
        out.sortBy { span(it).start }
        return out
    }
    private fun capLeft(v: View, cell: Float): Int = (side + span(v).start * cell + gap / 2).roundToInt()
    private fun capRight(v: View, cell: Float): Int = span(v).let { (side + (it.start + it.width) * cell - gap / 2).roundToInt() }
    private fun hitLeft(keys: List<View>, i: Int, cell: Float) = if (i == 0) 0 else (capRight(keys[i - 1], cell) + capLeft(keys[i], cell)) / 2
    private fun hitRight(keys: List<View>, i: Int, cell: Float, width: Int) =
        if (i == keys.lastIndex) width else (capRight(keys[i], cell) + capLeft(keys[i + 1], cell)) / 2
    private fun cell(width: Int) = (width - 2 * side) / cells

    private data class Fitted(val child: View, val left: Int, val right: Int, val width: Float, val height: Float)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)
        val cell = cell(width)
        val keys = shown()
        val fitted = ArrayList<Fitted>(keys.size)
        for ((i, child) in keys.withIndex()) {
            val left = hitLeft(keys, i, cell); val right = hitRight(keys, i, cell, width)
            val capL = capLeft(child, cell); val capR = capRight(child, cell)
            child.setPadding(capL - left, insetTop, right - capR, insetBottom)
            val capHeight = (height - insetTop - insetBottom).toFloat()
            fitted.add(Fitted(child, left, right, (capR - capL).toFloat(), capHeight))
        }
        applyHintPlans(fitted)
        for (f in fitted) {
            f.child.measure(MeasureSpec.makeMeasureSpec(f.right - f.left, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        }
    }

    /** A real change of labels/page/font/height must replan the row's hinted geometry explicitly, not wait for a
     * TextView relayout. Shift-only label changes need no call: plans use the union of both label cases. */
    fun replanHints() {
        val measuredW = width
        val measuredH = height
        if (measuredW > 0 && measuredH > 0 && childCount > 0) {
            val fitted = shown().map { child ->
                val capW = (child.width - child.paddingLeft - child.paddingRight).toFloat()
                val capH = (child.height - child.paddingTop - child.paddingBottom).toFloat()
                Fitted(child, child.left, child.right, capW, capH)
            }
            applyHintPlans(fitted)
            for (f in fitted) (f.child as? KeyCap)?.refreshHintGeometry()
        }
        requestLayout()
    }

    private fun applyHintPlans(fitted: List<Fitted>) {
        val caps = fitted.mapNotNull { f -> (f.child as? KeyCap)?.let { cap -> cap to f } }
        for ((cap, _) in caps) { cap.hintPlan = null; cap.hintIconPlan = null; cap.rowShift = 0f }
        if (caps.any { it.first.fontScale > 1f } && caps.isNotEmpty()) {
            val density = resources.displayMetrics.density
            val first = caps.first().first
            val keyed = caps.mapNotNull { (cap, f) ->
                cap.hintRowKey(f.width, f.height)?.let { key -> Triple(cap, f, key) }
            }
            if (keyed.isNotEmpty()) {
                val plan = HintRow.plan(keyed.map { it.third }, density, first.labelBase, first.fontScale)
                if (plan != null) {
                    for ((cap, _, _) in keyed) cap.hintPlan = plan
                    val shift = if (plan.hidden) 0f else plan.letterShift
                    for ((cap, _) in caps) if (cap.label != null) cap.rowShift = shift
                }
            }
            for ((cap, f) in caps) {
                val icon = cap.iconPlanFor(f.width, f.height) ?: continue
                cap.hintIconPlan = icon
                if (!icon.hidden && icon.letterShift > 0f) {
                    for ((c, _) in caps) if (c.label != null) c.rowShift = maxOf(c.rowShift, icon.letterShift)
                }
            }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cell = cell(r - l)
        val keys = shown()
        for ((i, child) in keys.withIndex()) child.layout(hitLeft(keys, i, cell), 0, hitRight(keys, i, cell, r - l), b - t)
    }
}
