package ly.anoma.hex.keyboard

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.media.AudioManager
import android.graphics.Rect
import android.text.TextPaint
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import ly.anoma.hex.useInter
import ly.anoma.hex.speech.LetterCase
import kotlin.math.roundToInt

/** One key. The whole view is its touch target; its padding places the drawn keycap (KeyRowLayout sets it). */
internal class KeyCap(context: Context, fill: Int, private val paints: KeyPaints, description: String,
                      private val haptics: () -> Boolean, private val clickPercent: () -> Int?,
                      private val vibrationPercent: () -> Int?, click: () -> Unit) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    var label: TextView? = null
    /** The label's size in dp at Gboard's letter keycap; the drawn size follows this key's keycap ([KeyLabels]). */
    var labelSize = 26f
        set(value) { if (field != value) { field = value; requestLayout() } }
    /** The keycap height, in dp, this screen's keys are drawn for ([KeyRows.labelBase]). */
    var labelBase = KeyLabels.REF_HEIGHT
    var fontScale = 1f
    var labelSizeCap = Float.MAX_VALUE
    val face = FrameLayout(context)
    /** The system's key click this key plays as it goes down, when the system's Touch sounds are on. */
    var sound = AudioManager.FX_KEYPRESS_STANDARD
    private var hint: TextView? = null
    private var hintText: String? = null
    private var hintIconRes: Int? = null
    internal var hintPlan: HintRowPlan? = null
    internal var hintIconPlan: HintIconPlan? = null
    internal var rowShift: Float = 0f
    /** The labels this key can draw (all cases, in its row's locale), so Shift never changes a hint plan. */
    internal var labelCases: List<String> = emptyList()
    internal var labelLocale: String? = null
    private fun activeHint(): TextView? = hint?.takeIf { hintText != null }
    private fun labelCaseTexts(): List<String> {
        val current = label?.text?.toString().orEmpty()
        val declared = labelCases.filter { it.isNotEmpty() }
        if (declared.isNotEmpty()) {
            val out = LinkedHashSet<String>(declared)
            if (current.isNotEmpty()) out.add(current)
            return out.toList()
        }
        if (current.isEmpty()) return emptyList()
        val locale = LetterCase.locale(labelLocale)
        return listOf(current, current.lowercase(locale), current.uppercase(locale)).distinct()
    }
    /** TalkBack types a text entry key as the finger lifts from it (its Typing preference, as for Gboard's
     * keys); switches and enter take a double tap. */
    var textEntry = true
    /** What TalkBack names the key's long press, when it has one. */
    var longClickLabel: String? = null
    private var downAt = 0L
    private var liftAt = 0L
    private companion object { const val ICON_SCALE = 1.15f }
    init {
        contentDescription = description
        // The key click below replaces View's own, which would sound again as performClick runs on lifting.
        isFocusable = true; isSoundEffectsEnabled = false; setOnClickListener { click() }
        face.isDuplicateParentStateEnabled = true
        face.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        fill(fill)
        addView(face, LayoutParams(-1, -1))
    }
    /** The keycap's colour, and its colour pressed: enter takes a theme's action colour in an action field. */
    private var lastFill: Int? = null
    private var lastPressed: Int? = null
    private var lastRadius = -1f
    /** The shared corner radius, never more than half this key's height. */
    private fun cornerRadius(): Float {
        val full = KeyboardMetrics.CORNER * resources.displayMetrics.density
        return if (height > 0) minOf(full, height / 2f) else full
    }
    fun fill(fill: Int, pressed: Int = paints.pressed) {
        lastFill = fill; lastPressed = pressed
        val radius = cornerRadius(); lastRadius = radius
        fun shape(c: Int) = GradientDrawable().apply { cornerRadius = radius; setColor(c) }
        face.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(pressed))
            addState(intArrayOf(), shape(fill))
        }
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // The radius cap only binds once the key has a height: redraw at the capped radius then.
        val fill = lastFill ?: return
        if (cornerRadius() != lastRadius) fill(fill, lastPressed ?: paints.pressed)
    }
    // A tap as each key goes down, as on Gboard. The click is the system's own, so it follows Touch
    // sounds as iPhone Hex's follows Keyboard clicks; Labs › Keyboard › Key click volume sets its level ([KeyClick]).
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            downAt = event.eventTime
            tap(context, haptics(), Tap.Press, vibrationPercent())
            KeyClick.play(context, sound, clickPercent())
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_POINTER_UP) liftAt = event.eventTime
        return super.dispatchTouchEvent(event)
    }
    /** A key that acts as it lifts lifted: Gboard's second, lighter tick, only after a press of
     * [KeyboardMetrics.RELEASE_TICK_MS] or more (Gboard: none at 190 ms, one at 200 ms). */
    fun typedOnLift() {
        if (liftAt - downAt >= KeyboardMetrics.RELEASE_TICK_MS) tap(context, haptics(), Tap.Release, vibrationPercent())
    }
    /** Row 1's digit, small in the corner, quiet enough that the key still reads as its letter. */
    fun hint(text: String?) {
        hintText = text
        if (text == null) { if (hint?.visibility != GONE) { hint?.visibility = GONE; requestLayout() }; return }
        val h = hint ?: TextView(context).apply {
            useInter(500); includeFontPadding = false; setTextColor(paints.quiet)
            face.addView(this, LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        }.also { hint = it }
        if (h.text != text || h.visibility != VISIBLE) requestLayout()
        h.text = text; h.visibility = VISIBLE
    }

    private var hintImage: ImageView? = null
    /** A small icon in the corner where [hint]'s text goes, in the same quiet colour (SwiftKey layout's microphone on
     * the comma), or none for null. */
    fun hintIcon(res: Int?) {
        hintIconRes = res
        if (res == null) { if (hintImage?.visibility == VISIBLE) { hintImage?.visibility = GONE; requestLayout() }; return }
        val image = hintImage ?: ImageView(context).apply {
            imageTintList = ColorStateList.valueOf(paints.quiet)
            face.addView(this, LayoutParams(0, 0, Gravity.TOP or Gravity.END))
        }.also { hintImage = it }
        image.setImageResource(res)
        if (image.visibility != VISIBLE) { image.visibility = VISIBLE; requestLayout() }
    }

    // The label and hint are sized for the keycap here, before they are measured: KeyRowLayout has set the
    // padding that places the keycap inside the touch target.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        fit(MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight, MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
    internal fun legacyLabelPx(width: Float, height: Float): Float {
        if (width <= 0f || height <= 0f) return 0f
        val label = label ?: return 0f
        val shown = activeHint()
        return KeyLabels.legacySizes(width, height, resources.displayMetrics.density, labelBase, labelSize,
            labelAdvanceShape(label),
            shown?.let { shape(it, hintText.orEmpty()) }).label
    }
    internal fun labelLimitPx(width: Float, height: Float): Float {
        if (width <= 0f || height <= 0f) return 0f
        val label = label ?: return Float.MAX_VALUE
        val shown = activeHint()
        return KeyLabels.labelLimit(width, height, resources.displayMetrics.density, labelBase, labelSize,
            labelAdvanceShape(label),
            shown?.let { shape(it, hintText.orEmpty()) })
    }
    private fun labelPxFor(width: Float, height: Float, labelShape: TextShape?, hintShape: TextShape?): Float {
        if (label == null || labelShape == null || width <= 0f || height <= 0f) return 0f
        return KeyLabels.labelPx(width, height, resources.displayMetrics.density, labelBase, labelSize,
            labelShape, hintShape, fontScale, labelSizeCap)
    }
    internal fun hintRowKey(width: Float, height: Float): HintRowKey? {
        val label = label ?: return null
        val shown = activeHint() ?: return null
        if (width <= 0f || height <= 0f) return null
        val density = resources.displayMetrics.density
        val labelShape = labelAdvanceShape(label)
        val hintShape = shape(shown, hintText.orEmpty())
        val labelPx = labelPxFor(width, height, labelShape, hintShape)
        val cases = labelCaseShapes(label).ifEmpty { listOf(labelShape) }
        val radius = minOf(KeyboardMetrics.CORNER * density, height / 2f)
        return HintRowKey(width, height, radius, labelShape, hintShape, labelPx, cases)
    }
    internal fun iconPlanFor(width: Float, height: Float): HintIconPlan? {
        val label = label ?: return null
        if (hintIconRes == null || fontScale <= 1f || width <= 0f || height <= 0f) return null
        val density = resources.displayMetrics.density
        val labelShape = labelAdvanceShape(label)
        val labelPx = KeyLabels.labelPx(width, height, density, labelBase, labelSize, labelShape, null,
            fontScale, labelSizeCap)
        val legacy = KeyLabels.legacySizes(width, height, density, labelBase, labelSize, null, null)
        val baseSize = maxOf((legacy.hint * ICON_SCALE).roundToInt(), (14f * density).roundToInt()).toFloat()
        val radius = minOf(KeyboardMetrics.CORNER * density, height / 2f)
        return HintRow.iconPlan(width, height, radius, labelShape, labelPx, baseSize, legacy.hintTop,
            legacy.hintEnd, density, labelCaseShapes(label).ifEmpty { listOf(labelShape) })
    }
    internal fun refreshHintGeometry() {
        val w = width - paddingLeft - paddingRight
        val h = height - paddingTop - paddingBottom
        if (w > 0 && h > 0) fit(w, h)
    }
    private val probe = TextPaint()
    private fun shape(view: TextView, text: String): TextShape {
        probe.set(view.paint); probe.textSize = 1000f
        val metrics = probe.fontMetrics
        val hBounds = Rect().also { probe.getTextBounds("H", 0, 1, it) }
        val bounds = Rect().also { if (text.isNotEmpty()) probe.getTextBounds(text, 0, text.length, it) }
        val advance = if (text.isEmpty()) 0f else maxOf(probe.measureText(text.uppercase()), probe.measureText(text.lowercase()))
        val drawAdvance = if (text.isEmpty()) 0f else probe.measureText(text)
        return TextShape(advance / 1000f, -metrics.ascent / 1000f, metrics.descent / 1000f, hBounds.height() / 1000f,
            drawAdvance = drawAdvance / 1000f,
            inkLeft = bounds.left / 1000f, inkTop = bounds.top / 1000f,
            inkRight = bounds.right / 1000f, inkBottom = bounds.bottom / 1000f)
    }
    /** One case's real drawn advance and ink, without the other case's advance folded in. */
    private fun inkShape(view: TextView, text: String): TextShape {
        probe.set(view.paint); probe.textSize = 1000f
        val metrics = probe.fontMetrics
        val hBounds = Rect().also { probe.getTextBounds("H", 0, 1, it) }
        val bounds = Rect().also { if (text.isNotEmpty()) probe.getTextBounds(text, 0, text.length, it) }
        val advance = if (text.isEmpty()) 0f else probe.measureText(text)
        return TextShape(advance / 1000f, -metrics.ascent / 1000f, metrics.descent / 1000f, hBounds.height() / 1000f,
            drawAdvance = advance / 1000f,
            inkLeft = bounds.left / 1000f, inkTop = bounds.top / 1000f,
            inkRight = bounds.right / 1000f, inkBottom = bounds.bottom / 1000f)
    }
    private fun labelCaseShapes(label: TextView): List<TextShape> =
        labelCaseTexts().map { inkShape(label, it) }
    /** Above 100%, label sizing uses the union of both case advances so Shift never resizes a key; at
     * 100% and below it keeps rc5's exact shape. */
    private fun labelAdvanceShape(label: TextView): TextShape {
        val current = shape(label, label.text?.toString().orEmpty())
        if (fontScale <= 1f) return current
        val advance = labelCaseShapes(label).maxOfOrNull { it.advance } ?: current.advance
        return current.copy(advance = advance)
    }
    private fun fit(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val density = resources.displayMetrics.density
        val label = label
        val shownHint = activeHint()
        val labelShape = label?.let { labelAdvanceShape(it) }
        val hintShape = shownHint?.let { shape(it, hintText.orEmpty()) }
        if (label != null) {
            val labelPx = labelPxFor(width.toFloat(), height.toFloat(), labelShape, hintShape)
            if (label.textSize != labelPx) label.setTextSize(TypedValue.COMPLEX_UNIT_PX, labelPx)
            label.translationY = rowShift
        }
        shownHint?.let { h ->
            val plan = hintPlan
            if (plan != null) {
                if (plan.hidden) {
                    if (h.visibility != INVISIBLE) h.visibility = INVISIBLE
                } else {
                    if (h.visibility != VISIBLE) h.visibility = VISIBLE
                    if (h.textSize != plan.size) h.setTextSize(TypedValue.COMPLEX_UNIT_PX, plan.size)
                    val params = h.layoutParams as LayoutParams
                    val top = plan.top.roundToInt(); val end = plan.end.roundToInt()
                    if (params.topMargin != top || params.marginEnd != end) {
                        params.topMargin = top; params.marginEnd = end; h.layoutParams = params
                    }
                }
            } else {
                val sizes = KeyLabels.sizes(width.toFloat(), height.toFloat(), density, labelBase, labelSize,
                    labelShape, hintShape, fontScale, labelSizeCap)
                if (sizes.hintHidden) {
                    if (h.visibility != INVISIBLE) h.visibility = INVISIBLE
                } else {
                    if (h.visibility != VISIBLE) h.visibility = VISIBLE
                    if (h.textSize != sizes.hint) h.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizes.hint)
                    val params = h.layoutParams as LayoutParams
                    val top = sizes.hintTop.roundToInt(); val end = sizes.hintEnd.roundToInt()
                    if (params.topMargin != top || params.marginEnd != end) {
                        params.topMargin = top; params.marginEnd = end; h.layoutParams = params
                    }
                }
            }
        }
        hintImage?.takeIf { hintIconRes != null }?.let { image ->
            val plan = hintIconPlan
            if (plan != null) {
                if (plan.hidden) {
                    if (image.visibility != INVISIBLE) image.visibility = INVISIBLE
                } else {
                    if (image.visibility != VISIBLE) image.visibility = VISIBLE
                    val side = plan.size.roundToInt(); val top = plan.top.roundToInt(); val end = plan.end.roundToInt()
                    val params = image.layoutParams as LayoutParams
                    if (params.width != side || params.topMargin != top || params.marginEnd != end) {
                        params.width = side; params.height = side; params.topMargin = top; params.marginEnd = end
                        image.layoutParams = params
                    }
                }
            } else {
                // At 100% and below (or standalone), keep the original icon geometry.
                val sizes = KeyLabels.sizes(width.toFloat(), height.toFloat(), density, labelBase, labelSize,
                    labelShape, hintShape, fontScale, labelSizeCap)
                val baseHint = KeyLabels.sizes(width.toFloat(), height.toFloat(), density, labelBase, labelSize,
                    null, null).hint
                val side = maxOf((baseHint * ICON_SCALE).roundToInt(), (14f * density).roundToInt())
                val top = sizes.hintTop.roundToInt(); val end = sizes.hintEnd.roundToInt()
                val params = image.layoutParams as LayoutParams
                if (image.visibility != VISIBLE) image.visibility = VISIBLE
                if (params.width != side || params.topMargin != top || params.marginEnd != end) {
                    params.width = side; params.height = side; params.topMargin = top; params.marginEnd = end
                    image.layoutParams = params
                }
            }
        }
    }
    // View normally posts its click after UP. Letter gestures commit on UP itself;
    // posting space or shift behind the next letter can reorder fast input.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> isPressed = true
            MotionEvent.ACTION_MOVE -> if (event.x < -slop || event.x > width + slop ||
                event.y < -slop || event.y > height + slop) isPressed = false
            MotionEvent.ACTION_UP -> { val click = isPressed; isPressed = false; if (click) performClick() }
            MotionEvent.ACTION_CANCEL -> isPressed = false
        }
        return true
    }
    // No "Button" after every key, as Gboard's keys say nothing but their names.
    override fun getAccessibilityClassName(): CharSequence = View::class.java.name
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isTextEntryKey = textEntry
        val label = longClickLabel
        if (label != null && isLongClickable) info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, label))
    }
}

/** Builds keys with the keyboard's colours and haptics setting. */
internal class KeyCaps(private val context: Context, val paints: KeyPaints, private val labelBase: Float,
                       private val haptics: () -> Boolean, private val clickPercent: () -> Int? = { null },
                       private val vibrationPercent: () -> Int? = { null },
                       private val fontScale: Float = 1f) {
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    val ink = paints.ink
    val key = paints.key
    val modifier = paints.modifier

    /** Letters are Gboard's size (19.4 dp capitals) on its Pixel 8 keycap; labels such as ?123 are smaller. [size]
     * is in dp at that keycap: the drawn size follows each key's own ([KeyLabels]). */
    fun cap(s: String, desc: String, fill: Int = key, size: Float = 26f, click: () -> Unit): KeyCap {
        val c = KeyCap(context, fill, paints, desc, haptics, clickPercent, vibrationPercent, click)
        c.labelSize = size; c.labelBase = labelBase; c.fontScale = fontScale
        c.label = TextView(context).apply {
            text = s; useInter(if (size >= 20f) 400 else 500)
            gravity = Gravity.CENTER; includeFontPadding = false
            maxLines = 1; setTextColor(ink)
            c.face.addView(this, FrameLayout.LayoutParams(-1, -1))
        }
        return c
    }
    fun icon(res: Int, desc: String, fill: Int, click: () -> Unit, tint: Int = ink, size: Int = 24): KeyCap {
        val c = KeyCap(context, fill, paints, desc, haptics, clickPercent, vibrationPercent, click)
        val image = ImageView(context).apply {
            setImageResource(res); imageTintList = ColorStateList.valueOf(tint)
        }
        c.face.addView(image, FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER))
        return c
    }
}
