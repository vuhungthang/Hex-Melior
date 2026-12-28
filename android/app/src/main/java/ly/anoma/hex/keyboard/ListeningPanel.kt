package ly.anoma.hex.keyboard

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import ly.anoma.hex.R
import ly.anoma.hex.useInter
import kotlin.math.roundToInt

/** The 60% screen ceiling and the keyboard's own height floor. */
internal const val LISTENING_PANEL_MAX_SCREEN_FRACTION = 0.6f
internal const val LISTENING_PANEL_PADDING_DP = 16f
internal const val LISTENING_TEXT_PADDING_DP = 10f
internal const val LISTENING_GESTURE_GAP_DP = 6f
internal const val LISTENING_WAVEFORM_TARGET_DP = 96f
internal const val LISTENING_WAVEFORM_LANDSCAPE_DP = 64f
internal const val LISTENING_DETAIL_SP = 14f
internal const val LISTENING_DETAIL_WEIGHT = 500
internal const val LISTENING_DETAIL_LINE_HEIGHT = 1.2f

internal fun listeningTextInsetPx(density: Float): Int =
    (KeyboardMetrics.SIDE * density).roundToInt() + (LISTENING_TEXT_PADDING_DP * density).roundToInt()

/** Text measurement for the listening panel's pure geometry. Android supplies Paint widths and line
 * heights; tests supply a scaled model at 1.0, 1.3 and 2.0. */
internal interface ListeningTextMeasure {
    fun widthPx(text: String, sizeSp: Float, weight: Int, fontScale: Float): Float
    fun lineHeightPx(sizeSp: Float, weight: Int, fontScale: Float): Float
}

internal data class ListeningTextHeights(val detailPx: Float, val gesturePx: Float)

/** A panel's measured geometry: the panel is exactly the keyboard's height; destination and release
 * text are reserved before the single waveform, which shrinks from its target before disappearing. */
internal data class ListeningPanelGeometry(
    val heightPx: Int,
    val waveformHeightPx: Int,
    val waveformTopPx: Int,
    val textViewportHeightPx: Int,
    val textHeightPx: Int,
    val bottomTopPx: Int,
    val scrolls: Boolean,
)

/** About 60% of the screen height. Pure. */
internal fun listeningPanelMaxHeightPx(screenHeightPx: Int): Int =
    (screenHeightPx * LISTENING_PANEL_MAX_SCREEN_FRACTION).roundToInt()

/** The keyboard's own idle height is the floor even where it exceeds 60% of the screen height; the
 * whole keyboard may not go beyond max(idle keyboard height, 60% screen height). Pure. */
internal fun listeningPanelMaxTotalHeightPx(keyboardIdleHeightPx: Int, screenHeightPx: Int): Int =
    maxOf(keyboardIdleHeightPx, listeningPanelMaxHeightPx(screenHeightPx))

/** The panel's maximum height after the strip and root padding; the keys height is always its floor. Pure. */
internal fun listeningPanelMaxAllowedHeightPx(keysHeightPx: Int, keyboardIdleHeightPx: Int,
                                              overheadPx: Int, screenHeightPx: Int): Int {
    val maxTotal = listeningPanelMaxTotalHeightPx(keyboardIdleHeightPx, screenHeightPx)
    return maxOf(keysHeightPx, maxTotal - overheadPx)
}

private fun listeningLines(text: String, maxWidthPx: Float, widthOf: (String) -> Float): Int {
    if (text.isEmpty()) return 1
    var lines = 0
    for (paragraph in text.split('\n')) {
        if (paragraph.isEmpty()) { lines++; continue }
        var line = ""
        for (word in paragraph.split(' ').filter { it.isNotEmpty() }) {
            var rest = word
            if (line.isNotEmpty()) {
                val candidate = "$line $rest"
                if (widthOf(candidate) <= maxWidthPx) {
                    line = candidate
                    continue
                }
                lines++
                line = ""
            }
            while (rest.isNotEmpty() && widthOf(rest) > maxWidthPx) {
                var cut = rest.length - 1
                while (cut > 1 && widthOf(rest.substring(0, cut)) > maxWidthPx) cut--
                lines++
                rest = rest.substring(cut)
            }
            line = rest
        }
        lines++
    }
    return lines.coerceAtLeast(1)
}

internal fun listeningTextHeightPx(text: String, availableWidthPx: Float, sizeSp: Float, weight: Int,
                                   fontScale: Float, measure: ListeningTextMeasure): Float {
    val lines = listeningLines(text, availableWidthPx.coerceAtLeast(1f)) {
        measure.widthPx(it, sizeSp, weight, fontScale)
    }
    return lines * measure.lineHeightPx(sizeSp, weight, fontScale)
}

internal fun listeningTextHeightsPx(availableWidthPx: Float, fontScale: Float,
                                    detail: String, gesture: String,
                                    measure: ListeningTextMeasure): ListeningTextHeights =
    ListeningTextHeights(
        listeningTextHeightPx(detail, availableWidthPx, LISTENING_DETAIL_SP, LISTENING_DETAIL_WEIGHT, fontScale, measure),
        listeningTextHeightPx(gesture, availableWidthPx, LISTENING_DETAIL_SP, LISTENING_DETAIL_WEIGHT, fontScale, measure))

private fun panelHeightPx(keysHeightPx: Int, panelCapHeightPx: Int, parentMaxHeightPx: Int?): Int {
    val allowedMax = minOf(panelCapHeightPx, parentMaxHeightPx ?: panelCapHeightPx)
    return minOf(keysHeightPx, allowedMax).coerceAtLeast(0)
}

/** The panel holds the keyboard's height; the destination and optional held release are reserved
 * before the single waveform. When the text cannot fit, the waveform yields all its space and the
 * text viewport scrolls, never silently clipping lines. Pure. */
internal fun listeningPanelGeometry(
    keysHeightPx: Int,
    panelCapHeightPx: Int,
    parentMaxHeightPx: Int?,
    paddingPx: Int,
    detailHeightPx: Int,
    gestureHeightPx: Int,
    waveformTargetPx: Int,
    gestureGapPx: Int = 0,
): ListeningPanelGeometry {
    val height = panelHeightPx(keysHeightPx, panelCapHeightPx, parentMaxHeightPx)
    val topPad = paddingPx / 2
    val bottomPad = paddingPx - topPad
    val innerBottom = (height - bottomPad).coerceAtLeast(topPad)
    val inner = (innerBottom - topPad).coerceAtLeast(0)
    val finish = gestureHeightPx.coerceIn(0, inner)
    val gap = if (finish > 0) gestureGapPx.coerceIn(0, (inner - finish).coerceAtLeast(0)) else 0
    val textAvailable = (inner - finish - gap).coerceAtLeast(0)
    val detail = detailHeightPx.coerceAtLeast(0)
    val textViewport = minOf(detail, textAvailable)
    val scrolls = detail > textViewport
    val bottomTop = innerBottom - finish - gap - textViewport
    val free = (bottomTop - topPad).coerceAtLeast(0)
    val waveform = minOf(waveformTargetPx.coerceAtLeast(0), free)
    val waveformTop = topPad + ((free - waveform) / 2)
    return ListeningPanelGeometry(
        heightPx = height,
        waveformHeightPx = waveform,
        waveformTopPx = waveformTop,
        textViewportHeightPx = textViewport,
        textHeightPx = detail + gestureHeightPx.coerceAtLeast(0),
        bottomTopPx = bottomTop,
        scrolls = scrolls,
    )
}

/** While listening, the letters give way to this full-width panel: the single large waveform in the
 * free middle space and the quiet destination block at the bottom (plus "Release to insert text"
 * while push-to-talk is held, because no button says it). The talk row above shows "Listening", ✕
 * and the main finish ✓ or, while held, keeps the Hex key under the finger; it never has a second
 * waveform. The strip's live region announces the full destination and finish action; the panel is
 * hidden from accessibility so route and gesture are not read twice. The panel is the keyboard's
 * height in every state, so recording and the states after it never jump. With reduced motion the
 * waveform is still. Text is never shrunk: destination and held release are reserved before the
 * waveform; the waveform shrinks from its 96 dp (64 dp landscape) target and disappears only when
 * nothing else fits, and overflow scrolls visibly. */
internal class ListeningPanel(context: Context) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private val fontScale = resources.configuration.fontScale
    private fun dp(value: Int) = (value * density).roundToInt()
    private val scope = DotScopeView(context)
    private val detailText = TextView(context)
    private val gestureText = TextView(context)
    private val textColumn = LinearLayout(context)
    private val scroll = ScrollView(context)
    private val gestureGapPx = (LISTENING_GESTURE_GAP_DP * density).roundToInt()
    private var keysHeightPx = 0
    private var overheadPx = 0
    private var disclosure: DictationRouteDisclosure? = null
    private var held = false
    private var normalGeometry: ListeningPanelGeometry? = null

    init {
        orientation = VERTICAL
        gravity = Gravity.TOP or Gravity.START
        setPadding(listeningTextInsetPx(density), dp(16), dp(16), dp(16))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        scope.reducedMotion = !ValueAnimator.areAnimatorsEnabled()
        detailText.apply {
            useInter(LISTENING_DETAIL_WEIGHT); setTextSize(TypedValue.COMPLEX_UNIT_SP, LISTENING_DETAIL_SP)
            setTextColor(context.getColor(R.color.quiet)); gravity = Gravity.START
            maxLines = Int.MAX_VALUE; includeFontPadding = false
            setLineSpacing(0f, LISTENING_DETAIL_LINE_HEIGHT)
        }
        gestureText.apply {
            useInter(LISTENING_DETAIL_WEIGHT); setTextSize(TypedValue.COMPLEX_UNIT_SP, LISTENING_DETAIL_SP)
            setTextColor(context.getColor(R.color.quiet)); gravity = Gravity.START
            maxLines = Int.MAX_VALUE; includeFontPadding = false
            setLineSpacing(0f, LISTENING_DETAIL_LINE_HEIGHT)
        }
        textColumn.orientation = VERTICAL
        textColumn.addView(detailText, LinearLayout.LayoutParams(-1, -2))
        scroll.isFillViewport = false
        scroll.addView(textColumn, FrameLayout.LayoutParams(-1, -2))
        addView(scope, LayoutParams(-1, -2))
        addView(scroll, LayoutParams(-1, -2))
        addView(gestureText, LayoutParams(-1, -2))
    }

    /** The keys' height and the strip/root padding above and below the panel for this keyboard view. */
    fun configureHeight(keysHeightPx: Int, overheadPx: Int) {
        if (this.keysHeightPx != keysHeightPx || this.overheadPx != overheadPx) {
            this.keysHeightPx = keysHeightPx
            this.overheadPx = overheadPx
            requestLayout()
        }
    }

    /** [disclosure] is where the speech, and any dictated text, really go for this recording (the
     * exact field and routes captured at its start). Hands-free shows only that destination; held
     * push-to-talk keeps "Release to insert text" because the Hex key is not a visible ✓ button. */
    fun bind(disclosure: DictationRouteDisclosure, held: Boolean) {
        this.disclosure = disclosure
        this.held = held
        detailText.text = context.listeningRouteText(disclosure)
        gestureText.text = context.listeningVisibleFinishText(held).orEmpty()
        scope.clear()
        scroll.scrollTo(0, 0)
        requestLayout()
    }

    private fun show(view: View, visible: Boolean) {
        val wanted = if (visible) VISIBLE else GONE
        if (view.visibility != wanted) view.visibility = wanted
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.UNSPECIFIED -> resources.displayMetrics.widthPixels
            else -> MeasureSpec.getSize(widthMeasureSpec)
        }
        val available = (width - paddingLeft - paddingRight).coerceAtLeast(1)
        val textSpec = MeasureSpec.makeMeasureSpec(available, MeasureSpec.EXACTLY)
        val heightUnspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        detailText.measure(textSpec, heightUnspecified)
        gestureText.measure(textSpec, heightUnspecified)
        val screenHeight = resources.displayMetrics.heightPixels
        val idleKeyboardHeight = overheadPx + keysHeightPx
        val panelCap = listeningPanelMaxAllowedHeightPx(keysHeightPx, idleKeyboardHeight, overheadPx, screenHeight)
        val parentMax = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.UNSPECIFIED -> null
            else -> MeasureSpec.getSize(heightMeasureSpec)
        }
        val target = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
            LISTENING_WAVEFORM_LANDSCAPE_DP else LISTENING_WAVEFORM_TARGET_DP
        val targetPx = (target * density).roundToInt()
        val gestureHeight = if (held) gestureText.measuredHeight else 0
        val normal = listeningPanelGeometry(
            keysHeightPx = keysHeightPx,
            panelCapHeightPx = panelCap,
            parentMaxHeightPx = parentMax,
            paddingPx = paddingTop + paddingBottom,
            detailHeightPx = detailText.measuredHeight,
            gestureHeightPx = gestureHeight,
            waveformTargetPx = targetPx,
            gestureGapPx = gestureGapPx)
        normalGeometry = normal
        show(detailText, true)
        show(scroll, true)
        show(gestureText, held)
        val overflow = normal.scrolls
        scroll.isVerticalScrollBarEnabled = overflow
        scroll.isScrollbarFadingEnabled = !overflow
        scroll.isVerticalFadingEdgeEnabled = overflow
        scroll.setFadingEdgeLength(if (overflow) (LISTENING_PANEL_PADDING_DP * density / 2f).roundToInt() else 0)
        scope.measure(MeasureSpec.makeMeasureSpec(available, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(normal.waveformHeightPx, MeasureSpec.EXACTLY))
        show(scope, normal.waveformHeightPx > 0)
        scroll.measure(MeasureSpec.makeMeasureSpec(available, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(normal.textViewportHeightPx, MeasureSpec.EXACTLY))
        setMeasuredDimension(width, normal.heightPx)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val left = paddingLeft
        val right = (r - l) - paddingRight
        val innerBottom = (b - t) - paddingBottom
        val normal = normalGeometry ?: return
        if (scope.visibility == VISIBLE) {
            scope.layout(left, normal.waveformTopPx, right, normal.waveformTopPx + normal.waveformHeightPx)
        }
        scroll.layout(left, normal.bottomTopPx, right, normal.bottomTopPx + normal.textViewportHeightPx)
        if (held && gestureText.visibility == VISIBLE) {
            gestureText.layout(left, innerBottom - gestureText.measuredHeight, right, innerBottom)
        }
    }

    fun setLevel(value: Float) = scope.push(value)
}

/** The destination lines the panel paints. Two different services name each one; the same service
 * names it once. A host is never shortened or split. Pure. */
internal fun listeningRouteLines(disclosure: DictationRouteDisclosure,
                                 lookup: (Int, List<String>) -> String): List<String> = when (disclosure) {
    DictationRouteDisclosure.Phone -> listOf(lookup(R.string.keyboard_route_phone, emptyList()))
    is DictationRouteDisclosure.Recording -> listOf(lookup(R.string.keyboard_route_recording, listOf(disclosure.host)))
    is DictationRouteDisclosure.Text -> listOf(lookup(R.string.keyboard_route_text, listOf(disclosure.host)))
    is DictationRouteDisclosure.Both -> if (disclosure.sameService) {
        listOf(lookup(R.string.privacy_sent_to, listOf(disclosure.recordingHost)))
    } else listOf(
        lookup(R.string.keyboard_route_recording, listOf(disclosure.recordingHost)),
        lookup(R.string.keyboard_route_text, listOf(disclosure.textHost)))
}

internal fun listeningRouteText(disclosure: DictationRouteDisclosure,
                                lookup: (Int, List<String>) -> String): String =
    listeningRouteLines(disclosure, lookup).joinToString("\n")

/** The live-region routing sentence: always names voice and text and each full host. Pure. */
internal fun listeningRouteAnnouncement(disclosure: DictationRouteDisclosure,
                                        lookup: (Int, List<String>) -> String): String = when {
    disclosure is DictationRouteDisclosure.Both && disclosure.sameService ->
        lookup(R.string.keyboard_route_both_sent, listOf(disclosure.recordingHost))
    else -> listeningRouteLines(disclosure, lookup).joinToString(". ")
}

/** The finish action text for [held]: lift for push-to-talk, tap ✓ for hands-free. Pure. */
internal fun listeningFinishText(held: Boolean, lookup: (Int, List<String>) -> String): String =
    lookup(if (held) R.string.keyboard_release_insert else R.string.keyboard_tap_insert, emptyList())

/** The finish line the panel paints: only push-to-talk needs a visible "Release to insert text";
 * hands-free has the visible ✓ button and shows destination only. Pure. */
internal fun listeningVisibleFinishText(held: Boolean, lookup: (Int, List<String>) -> String): String? =
    if (held) lookup(R.string.keyboard_release_insert, emptyList()) else null

/** The one live-region announcement: the full recording/text destinations followed by the finish action. */
internal fun listeningAnnouncement(disclosure: DictationRouteDisclosure, held: Boolean,
                                   lookup: (Int, List<String>) -> String): String =
    listeningRouteAnnouncement(disclosure, lookup) + ". " + listeningFinishText(held, lookup)

private fun Context.phrase(res: Int, args: List<String>): String =
    if (args.isEmpty()) getString(res) else getString(res, *args.toTypedArray())

internal fun Context.listeningRouteText(disclosure: DictationRouteDisclosure): String =
    listeningRouteText(disclosure) { res, args -> phrase(res, args) }

internal fun Context.listeningFinishText(held: Boolean): String =
    listeningFinishText(held) { res, args -> phrase(res, args) }

internal fun Context.listeningVisibleFinishText(held: Boolean): String? =
    listeningVisibleFinishText(held) { res, args -> phrase(res, args) }

internal fun Context.listeningAnnouncement(disclosure: DictationRouteDisclosure, held: Boolean): String =
    listeningAnnouncement(disclosure, held) { res, args -> phrase(res, args) }
