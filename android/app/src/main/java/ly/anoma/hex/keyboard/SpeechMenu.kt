package ly.anoma.hex.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import ly.anoma.hex.R
import ly.anoma.hex.useInter
import kotlin.math.roundToInt

/** The held key's accent choices, in the keys' place: the one part of the old in-keyboard menu that
 * remains, because accent holds (a long press, and TalkBack's long click) need a list to pick from.
 * There is no menu button and no slide to it any more: the choices open from the held key itself,
 * and picking one (or going back) returns to the keys. */
internal class SpeechMenu(context: Context, private val ime: HexKeyboard,
                          private val title: (String) -> Unit, private val close: () -> Unit) : ScrollView(context) {
    private val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val fadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var fadeGradient: LinearGradient? = null
    private var fadeHeight = 0
    init { addView(body); isFillViewport = true }
    private fun dp(n: Int) = (resources.displayMetrics.density * n).roundToInt()
    private fun s(id: Int) = context.getString(id)

    fun accents(values: List<String>, pick: (String) -> Unit) {
        title(s(R.string.keyboard_menu_accents)); body.removeAllViews(); scrollTo(0, 0)
        values.forEach { v -> row(v, "") { pick(v) } }
    }
    /** Going back from the accent choices leaves the list, as picking one does. */
    fun back() { close() }

    /** A bottom fade while more rows lie below, so a long list reads as scrollable at a glance. */
    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val fade = dp(24)
        if (height == 0 || fade <= 0) return
        if (scrollY >= body.height - height) return
        if (fadeHeight != height) {
            fadeHeight = height
            fadeGradient = LinearGradient(0f, (height - fade).toFloat(), 0f, height.toFloat(),
                intArrayOf(0x00000000, context.getColor(R.color.keyboard)), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
        }
        fadePaint.shader = fadeGradient
        canvas.drawRect(0f, (height - fade).toFloat(), width.toFloat(), height.toFloat(), fadePaint)
    }

    private fun row(label: String, value: String, click: () -> Unit) {
        val line = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(4))
            minimumHeight = dp(48); isFocusable = true
            contentDescription = label
            setOnClickListener { click() }
        }
        fun text(s: String, weight: Int, color: Int) = TextView(context).apply {
            text = s; setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f); useInter(weight); includeFontPadding = false
            setTextColor(context.getColor(color)); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        line.addView(text(label, 500, R.color.ink), LinearLayout.LayoutParams(0, -2, 1f))
        if (value.isNotEmpty()) line.addView(text(value, 450, R.color.quiet))
        body.addView(line)
    }
}
