package ly.anoma.hex.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import ly.anoma.hex.R
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The recording bar's dot waveform: the latest levels, scrolling right to left. */
internal class DotScopeView(context: Context) : View(context) {
    private val levels = FloatArray(66)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = context.getColor(R.color.ink)
    private var tick = 0
    /** Reduced motion: still dots at the latest level, no travelling wave. */
    var reducedMotion = false
    fun clear() { tick = 0; levels.fill(0f); invalidate() }
    fun push(rms: Float) {
        levels.copyInto(levels, 0, 1, levels.size)
        levels[levels.lastIndex] = (sqrt(rms.coerceAtLeast(0f)) * 3.2f).coerceIn(0f, 1f)
        tick++; invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val density = resources.displayMetrics.density
        val step = density * 5f
        val verticalStep = step * .72f
        val columns = (width / step).toInt().coerceAtLeast(1)
        val radius = density * .95f
        // Fill the view's height with the same dot rows: a 24 dp bar keeps today's seven rows,
        // while the panel's 96 dp wave is proportionally taller with the same dot style.
        val halfRows = (((height / verticalStep - 1f) / 2f).roundToInt()).coerceAtLeast(1)
        val amplitude = halfRows * .88f // 2.64 rows at 24 dp, matching today's 2.65 wave.
        paint.color = ink
        for (x in 0 until columns) {
            val level = levels[(x * levels.size / columns).coerceAtMost(levels.lastIndex)]
            val wave = if (reducedMotion) level * amplitude
                else level * kotlin.math.sin((x + tick) * .55f) * amplitude
            for (row in -halfRows..halfRows) {
                val edge = (1f - abs(row - wave)).coerceIn(0f, 1f)
                paint.alpha = (26 + 220 * edge).toInt()
                canvas.drawCircle((x + .5f) * width / columns, height / 2f + row * verticalStep, radius, paint)
            }
        }
    }
}
