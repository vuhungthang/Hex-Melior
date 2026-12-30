package ly.anoma.hex.keyboard

import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.text.TextPaint
import android.text.TextUtils
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import ly.anoma.hex.R
import ly.anoma.hex.speech.SpeechPhase
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.useInter
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt

/** The strip above the keys, with the Hex mark at its trailing end where Gboard has its mic (its leading end
 * with Labs › Keyboard › Hex key on the left).
 * Idle it shows three suggestions (the likeliest, or the autocorrection in a small chip, in the
 * middle) or a hint and the Hex menu button. Dictating, it becomes the talk row: "Listening" at
 * the left and ✓/✕ at the right (or the Hex key held for push-to-talk); the one waveform lives in
 * the panel below, never here.
 * [compact] is Labs › Keyboard › Hardware keyboard's strip without keys: no Hex menu key, and no tools or emoji
 * panel whose page the keys are needed for. */
internal class StripView(context: Context, private val ime: HexKeyboard, private val host: KeyboardView,
                         private val compact: Boolean = false) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private val fontScale = ime.feedback.keyboardFontShare
    private fun dp(value: Int) = (value * density).roundToInt()
    private fun px(value: Float) = (value * density).roundToInt()
    private fun color(id: Int) = context.getColor(id)
    private val ink = color(R.color.ink)
    private val page = color(R.color.page)
    private val quiet = color(R.color.quiet)
    private val key = color(R.color.key)
    private val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val stripHeight = px(if (landscape) KeyboardMetrics.STRIP_LANDSCAPE else KeyboardMetrics.STRIP)
    private val centre = px(if (landscape) KeyboardMetrics.STRIP_CENTER_LANDSCAPE else KeyboardMetrics.STRIP_CENTER)
    private val side = px(KeyboardMetrics.SIDE)
    private val hexWidth = px(KeyboardMetrics.HEX_KEY)
    private val pill = px(KeyboardMetrics.PILL)
    private val cancelWidth = dp(40)

    private val idleRow = LinearLayout(context)
    // While dictating (hands-free or held), the strip is the talk row: "Listening" at the left
    // (or the transcribing status), with the finish/cancel actions at the right. No waveform.
    private val listeningRow = LinearLayout(context)
    private val listeningText = TextView(context)
    private var calm = false
    private var processing = false
    private val statusText = TextView(context)
    private val slotRow = LinearLayout(context)
    // Android's inline autofill suggestions (Labs › Keyboard › Password manager suggestions), in the
    // slots' place while the service has any: its own chips, which Hex lays out and never reads.
    private val inlineArea = LinearLayout(context)
    private val inlineRow = HorizontalScrollView(context)
    private val inlineChips = LinearLayout(context)
    // Pinned suggestions may not scroll (Android's inline contract), so they sit at the area's edge.
    private val inlinePinned = LinearLayout(context)
    // Four slots are built; a swipe's readings with Words in the strip on 4 shows the fourth, every
    // other strip lays out three and hides it (its divider with it).
    private val slotViews = List(Suggestion.MAX_SLOTS) { FrameLayout(context) }
    private val words = List(Suggestion.MAX_SLOTS) { Word(context, fontScale) }
    private val measurePaint = TextPaint()
    private val dividers = List(Suggestion.MAX_SLOTS - 1) { View(context) }
    private var offered = arrayOfNulls<String>(Suggestion.MAX_SLOTS)
    /** How many slots the strip laid out last: the placed list's size ([Suggestion.place]). */
    private var slotCount = Suggestion.SLOTS
    // The tools in the hint's place while the strip has nothing else to show (Labs › Keyboard ›
    // Keyboard tools): emoji, paste, Hex's Keyboard settings and undo of the last autocorrection.
    private val toolsRow = LinearLayout(context)
    private val toolEmoji = toolButton(R.drawable.ic_emoji, R.string.keyboard_emoji) { host.openEmoji() }
    private val toolPaste = toolButton(R.drawable.ic_paste, R.string.keyboard_tool_paste) { ime.pasteClipboard() }
    private val toolClipboard = toolButton(R.drawable.ic_clipboard, R.string.keyboard_menu_clipboard) { host.openClipboard() }
    private val toolSettings = toolButton(R.drawable.ic_settings, R.string.keyboard_tool_settings) { ime.openKeyboardSettings() }
    private val toolUndo = toolButton(R.drawable.ic_undo, R.string.keyboard_tool_undo) { ime.engine.undoAutocorrection() }
    private val clipboard = context.getSystemService(ClipboardManager::class.java)
    // Labs › Keyboard › Keyboard tools between words: a key at the line's start that swaps the suggestions for the
    // tools and back. The tools stay until the suggestions change (typing, a pick, another field).
    private val toolsKey = toolButton(R.drawable.ic_tools, R.string.keyboard_tools_show) { toolsPinned = !toolsPinned; update() }
    private var toolsPinned = false
    // Labs › Keyboard › Clipboard keys: Copy, Paste, Clipboard and Settings right beside the Hex key while the strip is idle.
    private val clipKeysRow = LinearLayout(context)
    private val clipCopy = toolButton(R.drawable.ic_copy, R.string.keyboard_tool_copy) { ime.copyField() }
    private val clipPaste = toolButton(R.drawable.ic_paste, R.string.keyboard_tool_paste) { ime.pasteClipboard() }
    private val clipHistory = toolButton(R.drawable.ic_clipboard, R.string.keyboard_menu_clipboard) { host.openClipboard() }
    private val clipSettings = toolButton(R.drawable.ic_settings, R.string.keyboard_tool_settings) { ime.openKeyboardSettings() }
    // Undo dictation, in the slots' place after a dictation (iPhone Hex's chip).
    private val undoChip = TextView(context)
    private val undoBox = FrameLayout(context)
    private var undoing = false
    // After a clean-up that changed the text: "Cleaned up" and Undo (puts the original back).
    private val cleanedRow = LinearLayout(context)
    private val cleanedText = TextView(context)
    private val cleanedUndo = TextView(context)
    private var cleanedShown = false
    private var cleanedAction: (() -> Unit)? = null
    /** The hint line holds a dictation's note ("No speech heard", "Stopped at 1 minute"), not the idle hint. */
    private var noting = false
    // A dismissible line in the hint's place (Hex Preview's update): it goes for this field once typing starts.
    private val noticeRow = LinearLayout(context)
    private val noticeText = TextView(context)
    private val noticeClose = FrameLayout(context)
    private var notice: StripNotice? = null
    // Labs › Keyboard › Offer what I just copied: the text copied in the last 2 minutes, once, in the tools' place.
    private val copyRow = LinearLayout(context)
    private val copyChip = TextView(context)
    private val copyClose = FrameLayout(context)
    private var copy: CopiedText? = null
    private val copyExpired = Runnable { update() }

    private val liveRegion = View(context)
    private var announced = ""
    private val publish = Runnable { if (!idle) liveRegion.contentDescription = announced }
    private val cancelKey = FrameLayout(context)
    private val hexKey = FrameLayout(context)
    private val hexFace = View(context)
    private val mark = ImageView(context)
    private val check = ImageView(context)
    private val spinner = ProgressBar(context, null, 0, android.R.style.Widget_Material_ProgressBar_Small)

    private var idle = true
    /** Labs › Keyboard › Hex key on the left, as [placeHexKey] last laid the strip out. */
    private var hexKeyLeft = false
    private val holdHint = context.getString(R.string.keyboard_hint_hold)
    var hint = holdHint
        private set
    /** The Hex menu replaces the keys. */
    var choosing = false
    val recording get() = !idle

    // The Hex key: a tap dictates (✓ then finishes), a still hold of 350 ms is push to talk, and
    // a slide of 10 dp opens the menu, as on iPhone. It stays mounted while it turns into ✓, so
    // a hold's own finger-up finishes the dictation it started.
    private var held = false
    private var tracking = false
    private var originX = 0f
    private var originY = 0f
    private val slide = 10 * density
    private val hold = Runnable {
        if (tracking) { ime.pushToTalk = true; held = ime.beginSpeech(); if (!held) ime.pushToTalk = false }
    }

    init {
        // Everything centres on the line Gboard's toolbar icons sit on, a little above the middle.
        setPadding(0, 0, 0, (stripHeight - 2 * centre).coerceAtLeast(0))
        clipChildren = false

        statusText.apply {
            useInter(500); setTextColor(quiet); setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), 0, dp(4), 0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener { if (choosing) host.backInMenu() }
        }
        toolsKey.visibility = GONE
        idleRow.addView(toolsKey, LinearLayout.LayoutParams(dp(40), -1))
        idleRow.addView(statusText, LinearLayout.LayoutParams(0, -1, 1f))
        noticeText.apply {
            // Two lines when it must, shrinking from 14 dp down to 10 only as far as it must, as a dictation's note beside
            // the ↶ chip does: "Swipe typing isn’t available in Nederlands yet" names its language even at 360 dp.
            useInter(500); setTextColor(ink); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false; setLineSpacing(0f, 0.85f)
            setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, TypedValue.COMPLEX_UNIT_DIP)
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), 0, dp(4), 0); isFocusable = true
            setOnClickListener { notice?.let { notice = null; update(); it.tap() } }
        }
        noticeClose.apply {
            isFocusable = true
            addView(icon(R.drawable.ic_cancel), LayoutParams(dp(16), dp(16), Gravity.CENTER))
            setOnClickListener { notice?.let { notice = null; update(); it.dismiss() } }
        }
        noticeRow.addView(noticeText, LinearLayout.LayoutParams(0, -1, 1f))
        noticeRow.addView(noticeClose, LinearLayout.LayoutParams(dp(40), -1))
        noticeRow.visibility = GONE
        idleRow.addView(noticeRow, LinearLayout.LayoutParams(0, -1, 1f))
        for (i in 0 until Suggestion.MAX_SLOTS) {
            if (i > 0) slotRow.addView(dividers[i - 1].apply { setBackgroundColor(color(R.color.rule)) },
                LinearLayout.LayoutParams(maxOf(1, dp(1) / 2 + 1), dp(20)).apply { gravity = Gravity.CENTER_VERTICAL })
            words[i].apply {
                useInter(450); gravity = Gravity.CENTER; setTextColor(ink); setTextSize(TypedValue.COMPLEX_UNIT_DIP, StripText.SIZE * fontScale)
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END; includeFontPadding = false
                setPadding(dp(10), 0, dp(10), 0); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            slotViews[i].apply {
                isFocusable = true
                setOnClickListener { host.flushRollover(); offered[i]?.let(ime.engine::pickSuggestion) }
                addView(words[i], LayoutParams(LayoutParams.WRAP_CONTENT, dp(30), Gravity.CENTER))
            }
            slotRow.addView(slotViews[i], LinearLayout.LayoutParams(0, -1, 1f))
        }
        idleRow.addView(slotRow, LinearLayout.LayoutParams(0, -1, 1f))
        inlineArea.orientation = LinearLayout.HORIZONTAL
        inlineArea.gravity = Gravity.CENTER_VERTICAL
        inlineChips.gravity = Gravity.CENTER_VERTICAL
        inlineRow.isHorizontalScrollBarEnabled = false
        inlineRow.addView(inlineChips, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, -1))
        inlineArea.addView(inlineRow, LinearLayout.LayoutParams(0, -1, 1f))
        inlinePinned.gravity = Gravity.CENTER_VERTICAL
        inlineArea.addView(inlinePinned, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, -1))
        inlineArea.visibility = GONE
        idleRow.addView(inlineArea, LinearLayout.LayoutParams(0, -1, 1f))
        toolsRow.gravity = Gravity.CENTER_VERTICAL
        listOf(toolEmoji, toolPaste, toolClipboard, toolSettings, toolUndo).forEach {
            toolsRow.addView(it, LinearLayout.LayoutParams(dp(40), -1))
        }
        toolsRow.visibility = GONE
        idleRow.addView(toolsRow, LinearLayout.LayoutParams(0, -1, 1f))
        undoBox.apply {
            undoChip.apply {
                text = context.getString(R.string.keyboard_undo_dictation); useInter(500); setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f); setTextColor(ink)
                gravity = Gravity.CENTER; includeFontPadding = false; isFocusable = true
                background = shape(key, dp(15).toFloat()); setPadding(dp(12), 0, dp(14), 0)
                compoundDrawablePadding = dp(6)
                setCompoundDrawablesRelativeWithIntrinsicBounds(context.getDrawable(R.drawable.ic_undo)?.mutate()?.apply {
                    setTint(ink); setBounds(0, 0, dp(16), dp(16))
                }, null, null, null)
                setOnClickListener { host.flushRollover(); ime.engine.undoDictation() }
            }
            addView(undoChip, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30), Gravity.CENTER))
            visibility = GONE
        }
        idleRow.addView(undoBox, LinearLayout.LayoutParams(0, -1, 1f))
        copyChip.apply {
            useInter(500); setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f); setTextColor(ink)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL; includeFontPadding = false; isFocusable = true
            background = shape(key, dp(15).toFloat()); setPadding(dp(12), 0, dp(14), 0)
            compoundDrawablePadding = dp(6)
            setCompoundDrawablesRelativeWithIntrinsicBounds(context.getDrawable(R.drawable.ic_clipboard)?.mutate()?.apply {
                setTint(ink); setBounds(0, 0, dp(16), dp(16))
            }, null, null, null)
            setOnClickListener { host.flushRollover(); copy?.let { ClipboardHistory.offered(it.copiedAt); copy = null; ime.pasteCopied(it.text); update() } }
        }
        copyClose.apply {
            isFocusable = true; contentDescription = context.getString(R.string.keyboard_note_dismiss)
            addView(icon(R.drawable.ic_cancel), LayoutParams(dp(16), dp(16), Gravity.CENTER))
            setOnClickListener { copy?.let { ClipboardHistory.offered(it.copiedAt); copy = null; update() } }
        }
        copyRow.gravity = Gravity.CENTER_VERTICAL
        copyRow.addView(copyChip, LinearLayout.LayoutParams(0, dp(30), 1f).apply {
            marginStart = dp(4)
        })
        copyRow.addView(copyClose, LinearLayout.LayoutParams(dp(40), -1))
        copyRow.visibility = GONE
        idleRow.addView(copyRow, LinearLayout.LayoutParams(0, -1, 1f))
        cleanedText.apply {
            text = context.getString(R.string.keyboard_cleaned); useInter(500)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f); setTextColor(ink)
            gravity = Gravity.CENTER_VERTICAL; includeFontPadding = false
            setPadding(dp(10), 0, dp(4), 0)
        }
        cleanedUndo.apply {
            text = context.getString(R.string.keyboard_undo_short); useInter(600)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f); setTextColor(color(R.color.ink))
            gravity = Gravity.CENTER; includeFontPadding = false; isFocusable = true
            setPadding(dp(16), 0, dp(16), 0); minimumWidth = dp(48)
            setOnClickListener { host.flushRollover(); cleanedAction?.invoke() }
        }
        cleanedRow.gravity = Gravity.CENTER_VERTICAL
        cleanedRow.addView(cleanedText, LinearLayout.LayoutParams(0, -1, 1f))
        cleanedRow.addView(cleanedUndo, LinearLayout.LayoutParams(-2, -1))
        cleanedRow.visibility = GONE
        idleRow.addView(cleanedRow, LinearLayout.LayoutParams(0, -1, 1f))
        clipKeysRow.gravity = Gravity.CENTER_VERTICAL
        listOf(clipCopy, clipPaste, clipHistory, clipSettings).forEach { clipKeysRow.addView(it, LinearLayout.LayoutParams(dp(36), -1)) }
        clipKeysRow.visibility = GONE
        idleRow.addView(clipKeysRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, -1))
        listeningText.apply {
            useInter(500); setTextColor(ink); setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL; setPadding(px(LISTENING_TEXT_PADDING_DP), 0, dp(4), 0)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        listeningRow.addView(listeningText, LinearLayout.LayoutParams(0, -1, 1f))
        listeningRow.visibility = GONE
        addView(listeningRow, LayoutParams(-1, -1))
        addView(idleRow, LayoutParams(-1, -1))

        // The live region is a tiny visible view directly in the strip, so the full destination
        // and finish announcement is read in both hands-free and push-to-talk modes.
        liveRegion.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        liveRegion.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        addView(liveRegion, LayoutParams(dp(1), dp(1)))

        cancelKey.apply {
            contentDescription = context.getString(R.string.keyboard_cancel_dictation); isFocusable = true
            setOnClickListener { ime.cancelSpeech() }
            addView(View(context).apply { isDuplicateParentStateEnabled = true; background = pressable(color(R.color.modifier)) },
                LayoutParams(pill, pill, Gravity.CENTER))
            addView(icon(R.drawable.ic_cancel), LayoutParams(dp(19), dp(19), Gravity.CENTER))
        }
        addView(cancelKey, LayoutParams(cancelWidth, -1))

        hexKey.apply {
            isFocusable = true
            hexFace.isDuplicateParentStateEnabled = true
            addView(hexFace, LayoutParams(pill, pill, Gravity.CENTER))
            mark.setImageResource(R.drawable.hex_mark); mark.imageTintList = ColorStateList.valueOf(ink)
            addView(mark, LayoutParams(px(KeyboardMetrics.MARK), px(KeyboardMetrics.MARK), Gravity.CENTER))
            check.setImageResource(R.drawable.ic_check); check.imageTintList = ColorStateList.valueOf(page)
            addView(check, LayoutParams(dp(19), dp(19), Gravity.CENTER))
            spinner.isIndeterminate = true
            spinner.indeterminateTintList = ColorStateList.valueOf(ink)
            spinner.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(spinner, LayoutParams(dp(18), dp(18), Gravity.CENTER))
            setOnClickListener { ime.toggleSpeech() }
            setOnTouchListener { v, e -> hexTouch(v, e) }
        }
        addView(hexKey, LayoutParams(hexWidth, -1))
        placeHexKey()
        showState()
    }

    /** The Hex key's end of the strip: the right, where Gboard has its mic, or the left with Labs › Keyboard ›
     * Hex key on the left. ✕ sits beside it and the talk row keeps "Listening" clear of both; the
     * idle row (hint, suggestions, menu key) keeps its order in the rest. The keyboard is always laid out
     * left to right, so start is the left. */
    fun placeHexKey() {
        val left = ime.feedback.hexKeyLeft
        hexKeyLeft = left
        val edge = if (left) Gravity.START else Gravity.END
        fun FrameLayout.LayoutParams.ends(hexEnd: Int, otherEnd: Int) = apply {
            marginStart = if (left) hexEnd else otherEnd; marginEnd = if (left) otherEnd else hexEnd
        }
        idleRow.layoutParams = (idleRow.layoutParams as LayoutParams).ends(side + hexWidth, side)
        listeningRow.layoutParams = (listeningRow.layoutParams as LayoutParams).ends(side + hexWidth + cancelWidth, side)
        cancelKey.layoutParams = (cancelKey.layoutParams as LayoutParams).apply { gravity = edge }.ends(side + hexWidth, 0)
        hexKey.layoutParams = (hexKey.layoutParams as LayoutParams).apply { gravity = edge }.ends(side, 0)
        // Labs › Keyboard › Clipboard keys sit next to the Hex key: the idle row's end, or its start with the key on the left.
        val params = clipKeysRow.layoutParams
        idleRow.removeView(clipKeysRow)
        if (left) idleRow.addView(clipKeysRow, 0, params) else idleRow.addView(clipKeysRow, params)
    }

    private fun hexTouch(v: View, e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                host.flushRollover()
                held = false; tracking = true; originX = e.x; originY = e.y; v.isPressed = true
                if (!recording) postDelayed(hold, 350)
            }
            MotionEvent.ACTION_MOVE -> if (tracking) {
                if (recording) {
                    val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
                    if (e.x < -slop || e.x > v.width + slop || e.y < -slop || e.y > v.height + slop) {
                        tracking = false; v.isPressed = false
                    }
                } else if (!held && hypot(originX - e.x, originY - e.y) > slide) {
                    // No menu to slide to any more: the would-be click is cancelled, nothing opens.
                    removeCallbacks(hold)
                    tracking = false; v.isPressed = false
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(hold); v.isPressed = false
                if (held) { ime.pushToTalk = false; ime.finishSpeech() } else if (tracking) v.performClick()
                held = false; tracking = false
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold)
                // A cancelled hold that discards plays Labs › Dictation sounds' cancel sound, as ✕ does: it is a discard.
                if (held) { ime.pushToTalk = false; if (DictationField.cancelledHoldFinishes(ime.isInputViewShown && isShown)) ime.finishSpeech() else ime.cancelSpeech() }
                held = false; tracking = false; v.isPressed = false
            }
        }
        return true
    }

    /** The slots left to right, as placed ([Suggestion.place], [SteadyStrip]): with what was typed among
     * them, typed in quotes on the left then the fix (in a chip) or the likeliest word in the middle;
     * otherwise the likeliest word in the middle and the next on the left, as Gboard and iPhone place
     * them. The emoji always keeps the last slot (Labs › Keyboard › Emoji suggestions). */
    fun suggestions(slots: List<Suggestion?>) {
        // Typing or swiping started: the suggestions (a swipe's word so far) matter more than the notice, which comes
        // back in the next field.
        if (slots.any { it?.kind == Suggestion.Kind.Typed } || ime.engine.swiping) notice = null
        // The placed list's size is how many slots this strip lays out (four only for a swipe's
        // readings with Words in the strip on 4); slots past it, and their dividers, hide.
        slotCount = slots.size.coerceIn(1, Suggestion.MAX_SLOTS)
        val shown = slots
        val next = Array(Suggestion.MAX_SLOTS) { shown.getOrNull(it)?.text }
        // New suggestions (a letter typed, a word picked, another field) bring them back from the tools key's swap.
        if (!next.contentEquals(offered)) toolsPinned = false
        offered = next
        var chip = -1
        for (i in 0 until slotCount) {
            val slot = shown[i]
            val s = slot?.text.orEmpty()
            val typed = slot?.kind == Suggestion.Kind.Typed
            val fix = slot?.kind == Suggestion.Kind.Fix
            val emoji = slot?.kind == Suggestion.Kind.Emoji
            if (fix) chip = i
            this.words[i].text = if (typed) context.getString(R.string.keyboard_literal, s) else s
            this.words[i].background = if (fix) shape(key, dp(15).toFloat()) else null
            slotViews[i].contentDescription = when {
                s.isEmpty() -> null
                typed -> context.getString(R.string.keyboard_keep, s)
                fix -> context.getString(R.string.keyboard_correction, s)
                emoji -> context.getString(R.string.keyboard_suggest_emoji, s)
                else -> context.getString(R.string.keyboard_suggest, s)
            }
            slotViews[i].isEnabled = s.isNotEmpty()
        }
        for (i in slotCount until Suggestion.MAX_SLOTS) {
            words[i].text = ""; slotViews[i].isEnabled = false; slotViews[i].contentDescription = null
        }
        for (i in 0 until Suggestion.MAX_SLOTS) slotViews[i].visibility = if (i < slotCount) VISIBLE else GONE
        // A divider only between two filled slots, and never beside the chip; past the last slot it hides.
        val filled = (0 until slotCount).map { words[it].text.isNotEmpty() }
        for (d in dividers.indices) dividers[d].visibility = when {
            d >= slotCount - 1 -> GONE
            chip == d || chip == d + 1 || !filled[d] || !filled[d + 1] -> INVISIBLE
            else -> VISIBLE
        }
        weigh()
        update()
    }
    /** Each slot's share of the row follows its word's width, so a short word leaves the room a long
     * one needs; a word still wider than its share shrinks ([Word]) before it is ellipsized. A slot
     * never falls below a tappable width. */
    private fun weigh() {
        for (i in 0 until slotCount) {
            val word = words[i]
            val params = slotViews[i].layoutParams as LinearLayout.LayoutParams
            val weight = if (word.text.isEmpty()) 0f else maxOf(
                naturalWidth(word) + word.paddingLeft + word.paddingRight, dp(56).toFloat())
            if (params.weight == weight) continue
            params.weight = weight; slotViews[i].layoutParams = params
        }
    }
    /** [word]'s width at the strip's own size, whatever size it shrank to for its last slot. */
    private fun naturalWidth(word: TextView): Float {
        measurePaint.set(word.paint)
        measurePaint.textSize = dpToPx(StripText.SIZE * fontScale, resources.displayMetrics)
        return measurePaint.measureText(word.text, 0, word.text.length)
    }
    /** Undo dictation shows in the slots' place, or goes. */
    fun undo(shown: Boolean) { undoing = shown; update() }
    /** "Cleaned up" + Undo shows in the hint's place, or goes. */
    fun cleanedUp(shown: Boolean, undo: (() -> Unit)?) {
        cleanedShown = shown && undo != null; cleanedAction = undo; update()
    }
    /** Push-to-talk calm: the Hex key stays under the holding finger; "Listening" stays at the left. */
    fun setCalm(calm: Boolean) {
        this.calm = calm
        showState()
    }
    /** The notice showing now, if any. */
    val shownNotice get() = notice
    /** Shows [notice] (or none) in the hint's place until typing starts, a tap or its ✕. */
    fun notice(notice: StripNotice?) {
        this.notice = notice
        noticeText.text = notice?.text; noticeText.contentDescription = notice?.text
        noticeClose.contentDescription = notice?.dismissLabel
        update()
    }
    /** Android's inline autofill suggestions in the slots' place: the service's own views, in its
     * order, which Hex lays out and never reads. [unpinned] scroll and [pinned] stay at their edge.
     * Two empty lists bring the slots and their words back; a note or notice still has the line to
     * itself, and the chips return after it. */
    fun inlineSuggestions(unpinned: List<View>, pinned: List<View>) {
        fillInline(inlineChips, unpinned)
        fillInline(inlinePinned, pinned)
        update()
    }
    /** A chip keeps the size Android inflated it at: InlineContentView has no onMeasure, so its
     * content would measure nothing if this row wrapped it. */
    private fun fillInline(row: LinearLayout, views: List<View>) {
        row.removeAllViews()
        for (view in views) {
            val params = LinearLayout.LayoutParams(view.layoutParams
                ?: ViewGroup.LayoutParams(dp(56), dp(30)))
            params.marginEnd = dp(6)
            row.addView(view, params)
        }
    }
    fun update() {
        // A dictation's note wins over the notice (Hex Preview's update line), which returns with the idle hint:
        // after typing, a tap or the next dictation.
        val spoken = idle && !choosing && noting
        val noted = idle && !choosing && notice != null && !spoken
        val cleaned = idle && !choosing && cleanedShown && !noted && !spoken
        val undo = idle && !choosing && undoing && !noted && !cleaned
        // The service's own chips take the slots' place while it has any, and the strip shows nothing
        // else beside them.
        val chips = idle && !choosing && !spoken && !noted && !undo &&
            (inlineChips.childCount > 0 || inlinePinned.childCount > 0)
        val line = idle && !choosing && !chips && !undo && !noted && offered.any { it != null }
        val swap = line && ime.feedback.toolsBetweenWords && ime.feedback.keyboardTools && !ime.engine.secure && !compact
        val pinned = swap && toolsPinned
        val show = line && !pinned
        val busy = !idle || choosing || show || chips || undo || noted || hint != holdHint
        // Suggestions taking the line (typing started) use up the copy it offered, as a tap or its ✕ does.
        if (show) copy?.let { ClipboardHistory.offered(it.copiedAt) }
        val fresh = JustCopied.offer(enabled = ime.feedback.offerCopied, history = ime.feedback.clipboardHistory,
            tools = ime.feedback.keyboardTools, busy = busy, secure = { ime.engine.secure }, fresh = { ClipboardHistory.fresh(context) })
        showCopy(fresh)
        val tools = if (fresh != null) emptyList() else KeyboardTools.tools(enabled = ime.feedback.keyboardTools,
            busy = busy, secure = { ime.engine.secure },
            emoji = { !compact && ime.engine.emojiAvailable }, canUndo = { ime.engine.canUndoAutocorrection },
            clipboard = { ime.hasClipboard() }, history = { ime.feedback.clipboardHistory })
            // The strip without keys has no page for the clipboard history (it opens the Hex menu's page).
            .filter { !compact || it != StripTool.Clipboard }
        // Labs › Keyboard › Clipboard keys: only beside the hint, suggestions or Undo dictation, never doubling Keyboard
        // tools or the copy chip, nor squeezing a note, a notice or the password manager's chips; the strip without keys
        // has none.
        val clipKeys = ClipboardKeys.keys(enabled = ime.feedback.clipboardKeys && !compact,
            free = idle && !choosing && !spoken && !noted && !chips && tools.isEmpty() && fresh == null,
            secure = { ime.engine.secure }, history = { ime.feedback.clipboardHistory })
        clipKeysRow.visibility = if (clipKeys.isNotEmpty()) VISIBLE else GONE
        clipCopy.visibility = if (ClipKey.Copy in clipKeys) VISIBLE else GONE
        clipPaste.visibility = if (ClipKey.Paste in clipKeys) VISIBLE else GONE
        clipHistory.visibility = if (ClipKey.Clipboard in clipKeys) VISIBLE else GONE
        clipSettings.visibility = if (ClipKey.Settings in clipKeys) VISIBLE else GONE
        noticeRow.visibility = if (noted) VISIBLE else GONE
        undoBox.visibility = if (undo) VISIBLE else GONE
        cleanedRow.visibility = if (cleaned) VISIBLE else GONE
        // A note that came with text ("Stopped at 1 minute") shares the line with Undo, which then takes only its width,
        // and the menu key shrinks to ⋯ as it does beside suggestions, so the note isn't cut short.
        val shared = undo && spoken
        (undoBox.layoutParams as LinearLayout.LayoutParams).apply {
            if ((weight == 0f) != shared) { width = if (shared) LinearLayout.LayoutParams.WRAP_CONTENT else 0; weight = if (shared) 0f else 1f; undoBox.layoutParams = this }
        }
        // Beside a note, Undo is its ↶ alone, named for TalkBack, so the note can be read whole (on two lines if it
        // needs them) at 360 dp and large text; once the note goes, the chip has its words again.
        // A dictation note always gets two full lines (matters most for the muted-microphone
        // recovery instruction), never truncated to one.
        val look = if (spoken && !undo) UndoLook(label = false, noteLines = 2) else undoLook(shared)
        if (undoChip.text.isEmpty() == look.label) {
            undoChip.text = if (look.label) context.getString(R.string.keyboard_undo_dictation) else ""
            undoChip.contentDescription = if (look.label) null else context.getString(R.string.keyboard_undo_dictation)
            undoChip.compoundDrawablePadding = if (look.label) dp(6) else 0
            undoChip.setPadding(dp(if (look.label) 12 else 13), 0, dp(if (look.label) 14 else 13), 0)
        }
        if (statusText.maxLines != look.noteLines) {
            // Two lines of 14 dp fit the strip's 44 dp only set close together, and Chinese's taller lines only a little
            // smaller: the note shrinks, down to 10 dp, only as far as it must. In dp as the strip's other words.
            statusText.maxLines = look.noteLines
            statusText.includeFontPadding = look.noteLines == 1
            statusText.setLineSpacing(0f, if (look.noteLines == 1) 1f else 0.85f)
            if (look.noteLines == 1) {
                statusText.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE)
                statusText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            } else statusText.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, TypedValue.COMPLEX_UNIT_DIP)
        }
        inlineArea.visibility = if (chips) VISIBLE else GONE
        toolsKey.visibility = if (swap) VISIBLE else GONE
        toolsKey.isActivated = pinned
        toolsKey.contentDescription = context.getString(if (pinned) R.string.keyboard_tools_hide else R.string.keyboard_tools_show)
        slotRow.visibility = if (show) VISIBLE else GONE
        toolsRow.visibility = if (tools.isNotEmpty()) VISIBLE else GONE
        toolEmoji.visibility = if (StripTool.Emoji in tools) VISIBLE else GONE
        toolPaste.visibility = if (StripTool.Paste in tools) VISIBLE else GONE
        toolClipboard.visibility = if (StripTool.Clipboard in tools) VISIBLE else GONE
        toolUndo.visibility = if (StripTool.Undo in tools) VISIBLE else GONE
        statusText.visibility = if (idle && !show && !chips && (!undo || spoken) && !cleaned && !noted && tools.isEmpty() && fresh == null) VISIBLE else GONE
    }
    /** The copy chip shows [fresh] (or goes), and goes by itself once the copy is 2 minutes old. */
    private fun showCopy(fresh: CopiedText?) {
        if (fresh != copy) {
            removeCallbacks(copyExpired)
            copy = fresh
            if (fresh != null) {
                val label = JustCopied.label(fresh.text)
                copyChip.text = label
                copyChip.contentDescription = context.getString(R.string.keyboard_paste_copied, label)
                postDelayed(copyExpired, (fresh.copiedAt + JustCopied.FRESH_MS - System.currentTimeMillis()).coerceAtLeast(0) + 1)
            }
        }
        copyRow.visibility = if (fresh != null) VISIBLE else GONE
    }
    /** The menu opened: the hint line shows its page's title and goes back a page when tapped. */
    fun menuOpened() { statusText.isClickable = true }
    fun menuClosed() { statusText.isClickable = false; statusText.text = hint }
    fun title(text: String) { statusText.text = text }

    /** Shows [phase]'s strip; [note] says [hint] is a dictation's note. The caller has already closed the menu if
     * dictation is running. */
    fun status(phase: SpeechPhase, hint: String, menuVisible: Boolean, note: Boolean = false) {
        this.hint = hint
        noting = note && phase == SpeechPhase.Idle
        idle = phase == SpeechPhase.Idle
        processing = phase == SpeechPhase.Transcribing
        if (!menuVisible) { statusText.isClickable = false; statusText.text = hint }
        showState()
        hexKey.contentDescription = context.getString(when {
            idle -> R.string.keyboard_hex
            processing -> R.string.keyboard_transcribing
            else -> R.string.keyboard_finish_dictation
        })
        // Set just after the bar shows, so the always-visible live region announces the destination and finish action.
        val announcement = when {
            processing -> context.getString(R.string.keyboard_transcribing)
            else -> context.listeningAnnouncement(ime.dictationRoute().disclosure(), ime.pushToTalk)
        }
        liveRegion.removeCallbacks(publish)
        if (idle) liveRegion.contentDescription = null else {
            announced = announcement
            liveRegion.postDelayed(publish, 200)
        }
    }
    /** Before [status]: this phase's hint, idle and processing state, so the caller can close the menu first. */
    fun prepare(phase: SpeechPhase, hint: String) {
        this.hint = hint
        idle = phase == SpeechPhase.Idle
        processing = phase == SpeechPhase.Transcribing
    }

    /** Idle: suggestions and the Hex mark. Recording: the talk row with "Listening" and the main ✓ (or
     * the held Hex key); transcribing: one spinner at the right, never a second waveform or progress sign. */
    private fun showState() {
        val recording = !idle && !processing
        idleRow.visibility = if (idle && !calm) VISIBLE else GONE
        listeningRow.visibility = if (!idle) VISIBLE else GONE
        listeningText.text = context.getString(if (processing) R.string.keyboard_transcribing else R.string.keyboard_recording)
        cancelKey.visibility = if (!idle && !calm) VISIBLE else GONE
        cancelKey.alpha = 1f
        mark.visibility = if (idle || (recording && calm)) VISIBLE else GONE
        check.visibility = if (recording && !calm) VISIBLE else GONE
        spinner.visibility = if (processing && !calm) VISIBLE else GONE
        hexFace.background = when {
            recording && !calm -> pressable(color(R.color.ink))
            idle || processing -> pressable(android.graphics.Color.TRANSPARENT)
            else -> pressable(key)
        }
    }

    fun cancelGestures() {
        removeCallbacks(hold)
        held = false; tracking = false
        hexKey.isPressed = false
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(copyExpired)
        cancelGestures()
        super.onDetachedFromWindow()
    }

    /** A slot's word: [StripText.SIZE] when it fits, smaller (down to [StripText.MIN]) before the
     * strip ellipsizes it. The slot's width arrives as the measure spec, so nothing waits for layout. */
    private class Word(context: Context, private val fontScale: Float) : TextView(context) {
        private val measure = TextPaint()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                val available = MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight
                measure.set(paint)
                val fitted = fitTextSize(available.toFloat(), StripText.SIZE * fontScale, StripText.MIN) { sp ->
                    measure.textSize = dpToPx(sp, resources.displayMetrics)
                    ceil(measure.measureText(text, 0, text.length))
                }
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, fitted)
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    /** One of the strip's tools: its icon on the strip's line, with the cancel key's round press. */
    private fun toolButton(res: Int, label: Int, action: () -> Unit) = FrameLayout(context).apply {
        isFocusable = true; contentDescription = context.getString(label)
        addView(View(context).apply { isDuplicateParentStateEnabled = true; background = pressable(android.graphics.Color.TRANSPARENT) },
            LayoutParams(pill, pill, Gravity.CENTER))
        addView(icon(res), LayoutParams(dp(19), dp(19), Gravity.CENTER))
        setOnClickListener { host.flushRollover(); action() }
    }
    private fun icon(res: Int) = ImageView(context).apply { setImageResource(res); imageTintList = ColorStateList.valueOf(ink) }
    private fun shape(fill: Int, radius: Float) = GradientDrawable().apply { setColor(fill); cornerRadius = radius }
    private fun pressable(fill: Int) = android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color(R.color.pressed)) })
        addState(intArrayOf(), GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) })
    }
}

/** [size] in dp as pixels. The strip's words are in dp, not sp: as Gboard's suggestions (Gboard 15.1, emulator),
 * they keep their size whatever the system font size, so a larger font never crowds the strip. */
private fun dpToPx(size: Float, metrics: DisplayMetrics): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, size, metrics)

/** How Undo dictation looks beside the hint line: while a dictation's note shares the line ([shared]) the chip is its
 * ↶ alone and the note may take two lines; otherwise the chip says "Undo dictation" and the line is one. */
internal data class UndoLook(val label: Boolean, val noteLines: Int)
internal fun undoLook(shared: Boolean) = if (shared) UndoLook(label = false, noteLines = 2) else UndoLook(label = true, noteLines = 1)
