package ly.anoma.hex.keyboard

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import java.util.concurrent.Executor
import ly.anoma.hex.language.PackedLayout
import ly.anoma.hex.speech.DictationEdit
import ly.anoma.hex.speech.DictationEdits
import ly.anoma.hex.speech.DictationText
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.speech.SpokenText
import ly.anoma.hex.typing.AdaptiveTouch
import ly.anoma.hex.typing.Correction
import ly.anoma.hex.typing.FastTaps
import ly.anoma.hex.typing.KeyGrid
import ly.anoma.hex.typing.KeyPoint
import ly.anoma.hex.typing.LearnedWords
import ly.anoma.hex.typing.PendingKeep
import ly.anoma.hex.typing.PersonalWords
import ly.anoma.hex.typing.SmartQuotes
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.typing.SwipeReader
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingPreferences
import ly.anoma.hex.typing.TypingWord

/** Keys in, text out: the current word, autocorrection and its undo, spaces, shift and the key pages.
 * It talks to the editor only through [KeyboardTextTarget] and to the views through [KeyboardSurface]. */
internal class KeyboardEngine(
    private val target: KeyboardTextTarget,
    private val feedback: TypingPreferences,
    private val layoutLanguage: () -> Spoken,
    /** The typing model's language, or null when the keys are only English's stand-in for a dictation language
     * with no layout: they keep English's keys and accents, but must not suggest or correct English words. */
    private val typingLanguage: () -> String?,
    private val loadDecoder: (String) -> SpatialDecoder,
    /** Reads Android's personal dictionary for a model; runs on [background]. */
    private val readPersonal: ((TypingModel) -> PersonalWords)? = null,
    private val background: Executor = Executor { it.run() },
    /** The bundled emoji words (Labs › Keyboard › Emoji suggestions), read lazily. */
    private val emoji: EmojiWords? = null,
    /** A swipe that can't be read ([swipeUnreadable]) went down: the strip says why, the first time in a field. */
    private val swipeUnavailable: () -> Unit = {},
    private val clock: () -> Long = { SystemClock.uptimeMillis() },
    private val main: Handler? = runCatching { Handler(Looper.getMainLooper()) }.getOrNull(),
    /** Labs › Learn from my fixes: what became of a tracked dictation. Null reports nothing; the tracker
     * only follows a dictation when [insertDictation] is told to learn. */
    private val learned: ((DictationEdit) -> Unit)? = null,
    /** Labs › Keyboard › Adaptive touch while it is on, else null. */
    private val adaptiveTouch: () -> AdaptiveTouch? = { null },
    /** Labs › Keyboard › Looser fast taps while it is on, else null. */
    private val fastTaps: () -> FastTaps? = { null },
    /** Labs › Keyboard › Learn new words: adds a spelling (and its model's language) to Android's personal dictionary. */
    private val learnWord: ((String, String) -> Unit)? = null,
    /** An installed language pack's layout while it supplies the typing model; null for built-in languages. */
    private val packLayout: () -> PackedLayout? = { null },
    /** Whether a typing language may autocorrect (built-ins always follow the user's toggle; packs use their manifest). */
    private val allowsAutocorrect: (String) -> Boolean = { true },
) {
    private companion object {
        /** The fix and the decoder's readings wait for this pause in typing: working them out costs a
         * search (2 ms median, 16 ms p95 per letter on the API 31 emulator), which shouldn't delay keys. */
        const val CHIP_PAUSE_MS = 100L
        /** Undo dictation stays this long unless something else happens first (iPhone Hex: 12 s). */
        const val UNDO_MS = 12_000L
    }
    private var pendingChip: Runnable? = null
    private val steady = SteadyStrip()
    var surface: KeyboardSurface? = null
    private val models = object : LinkedHashMap<String, SpatialDecoder>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SpatialDecoder>?): Boolean = size > 3
    }
    private val pendingPackChanges = HashSet<String>()
    private var word: TypingWord? = null
    private var editor: EditorInfo? = null
    // Whether the field reads words at all (suggestions, next words, swipes, tap correction) and whether it
    // also autocorrects on space and punctuation: a field asking for no suggestions keeps the words, not the fix.
    private var wordField = false
    private var correctingField = false
    // A URL or web search field (FieldTyping.exact): no double-space period, text replacement or nearby letter, and
    // a picked word's space gives way to any joining mark ("github." and "github/").
    private var exactField = false
    // A pack's autocorrect capability: false keeps Polish autocorrect off by default (suggestions still show);
    // built-in languages keep their value true and follow Settings › Autocorrect.
    private var autocorrectCapable = true
    private val autocorrectOn get() = feedback.autocorrect && autocorrectCapable
    // A field that keeps its own text (TYPE_NULL, a terminal's): nothing can be read back or edited as text, so
    // delete, the cursor and Enter go in as key events.
    private var keyEventEditor = false
    // A field that asks not to be learned from (IME_FLAG_NO_PERSONALIZED_LEARNING): suggestions stay, but
    // nothing typed there is remembered (an undone correction, an emoji pick).
    var learnsTyping = true
        private set
    private var prefix = ""
    private var expectedCaret = -1
    private val pendingCarets = ArrayDeque<Int>()
    private var selectionSeq = 0
    internal val selectionStart get() = selStart
    internal val selectionEnd get() = selEnd
    // [speed]: how fast the corrected word was typed (Labs › Keyboard › Looser fast taps).
    private data class Undo(
        val language: String,
        val original: String,
        val replacement: String,
        val speed: Double = 0.0,
        val trailing: String = " ",
    ) {
        val committed get() = replacement + trailing
    }
    private var undo: Undo? = null
    // Labs › Keyboard › Learn new words: the spelling an undone autocorrection put back, the text before it then
    // ([before]) and right after it ([anchor]). It is learned only once that same word ends unchanged (space or a
    // closing mark); any delete, letter or other edit drops it, so holding Delete never teaches a typo.
    private val kept = PendingKeep()
    private val shift = ShiftState()
    private var symbols = false
    private var more = false
    // A number, phone or date field's pad, or the number pad the symbol page's 1234 key opens.
    private var pad: Pad? = null
    // Whether the keys' emoji key was on the page the strip's Emoji tool mirrors (the letters).
    private var lastEmojiAvailable = true
    private var selStart = -1
    private var selEnd = -1
    // Labs › Keyboard › Hardware keyboard: the word a physical keyboard is typing is the editor's composing text,
    // replaced whole at each letter ([composeToTarget]), from [composingStart] in the field.
    private var composing = false
    private var composingStart = -1
    // Labs › Keyboard › Korean layout: the jamo typed since the last commit, shown as composing text from [composingStart].
    private val hangul = HangulComposer()
    // Hex Melior's Tiếng Việt layout: the Telex keys typed since the last commit, shown as composing text from
    // [composingStart] until space, a mark, Enter or a cursor move finishes the syllable.
    private val telex = TelexComposer()
    private var regionEnded = false
    private val ADDRESS_MARKS = "./:"
    private val addressRun = AddressRun()
    /** An address mark just committed after a Telex word in an exact field, whose keys an address continuation
     * (a letter or digit straight after the mark: "docs" in "docs.com") would put back. The decision waits for
     * that next key: at the mark itself a sentence search ("…đoạn dài.") is indistinguishable from a domain,
     * and rewriting at the mark left every such final word raw. Space, Enter or Delete clears it, keeping the
     * converted word. */
    private var addressPendingMark: Char? = null
    /** The caret of the editor's last selection report, or where the field started. */
    private var reportedCaret = -1
    private var reportedRegion = false

    private fun recordExpectedCaret(caret: Int) {
        expectedCaret = caret
        if (caret < 0) { pendingCarets.clear(); return }
        if (pendingCarets.size >= 16) pendingCarets.removeFirst()
        pendingCarets.addLast(caret)
    }

    private fun advanceBefore(before: String, deleted: Int, inserted: String): String =
        (before.dropLast(deleted.coerceIn(0, before.length)) + inserted).takeLast(96)

    private fun sameAnchor(anchor: String?, current: String): Boolean {
        if (anchor == null) return false
        return if (anchor.length >= 64 && current.length >= 64) anchor.takeLast(64) == current.takeLast(64)
        else anchor == current
    }

    private fun wordBeforeCursorMatches(w: TypingWord, before: String? = null): Boolean {
        val token = w.token
        if (token.isEmpty() || secure) return false
        // A text the caller already read is used when it ends with the word: reading the field again waits on the app's
        // main thread for what the caller has. One that no longer does is a field that changed under it, read afresh.
        val window = before?.takeIf { it.endsWith(token) } ?: target.before(token.length + 16) ?: return false
        if (!window.endsWith(token)) return false
        if (window.length == token.length) return true
        return w.startsWord(window.dropLast(token.length))
    }

    private fun commitToTarget(text: String): Boolean {
        val seq = selectionSeq
        val hadKnown = selStart >= 0 && selEnd >= 0
        val base = minOf(selStart, selEnd)
        if (!target.commit(text)) return false
        if (selectionSeq == seq && hadKnown) {
            val caret = base + text.length
            selStart = caret; selEnd = caret
        }
        return true
    }

    private fun deleteBeforeTarget(length: Int, codePoints: Boolean = false): Boolean {
        val seq = selectionSeq
        val hadKnown = selStart >= 0 && selEnd >= 0 && selStart == selEnd
        val beforeCaret = selStart
        val ok = if (codePoints) target.deleteCodePointsBefore(length) else target.deleteBefore(length)
        if (!ok) return false
        if (selectionSeq == seq && hadKnown) {
            val delta = if (codePoints) 1 else length
            val caret = (beforeCaret - delta).coerceAtLeast(0)
            selStart = caret; selEnd = caret
        }
        return true
    }

    /** Sets [text] as the editor's composing text from [at] on: the word a physical keyboard is typing, which each letter
     * replaces whole and space or a mark replaces with what it spells. */
    private fun composeToTarget(text: String, at: Int): Boolean {
        val seq = selectionSeq
        if (!target.compose(text)) return false
        if (selectionSeq == seq) { selStart = at + text.length; selEnd = selStart }
        return true
    }

    /** The word a physical keyboard was composing is done: the editor keeps it as text, never as a stale region. */
    private fun endComposing() {
        if (!composing) return
        val at = composingStart
        composing = false; composingStart = -1
        // Hex Melior: a Telex run a stop coda leaves unfinished (deep, book) goes back to its keys as typed
        // before the composing text is finished, so the word ends exactly as typed. The caret moves with
        // the restored length, recorded like any other compose, so a late echo of it is not foreign text.
        val finish = telex.finishText()
        if (exactField && !telex.isEmpty) addressRun.add(if (regionEnded) telex.text else finish, telex.typedText())
        if (finish != telex.text && !regionEnded) {
            val ok = if (at >= 0) composeToTarget(finish, at) else target.compose(finish)
            if (ok && at >= 0) recordExpectedCaret(at + finish.length)
        }
        hangul.reset(); telex.reset(); regionEnded = false; reportedRegion = false
        target.finishComposing()
    }

    /** Labs › Keyboard › Korean layout: [jamo] joins the syllables being composed (null takes the last jamo back), which
     * the editor shows as its composing text until space, a mark, Enter or a cursor move finishes them. */
    private fun composeHangul(jamo: Char?): Boolean {
        if (jamo == null && (!composing || hangul.isEmpty || hasSelection())) return false
        keyIn(); edited(); kept.drop(); undo = null; clearSpaces()
        if (hangul.isEmpty) { endComposing(); composing = true; composingStart = minOf(selStart, selEnd) }
        val shown = if (jamo != null) hangul.type(jamo) else hangul.backspace().orEmpty()
        val at = composingStart
        if (if (at >= 0) !composeToTarget(shown, at) else !target.compose(shown)) { resetTyping(); return true }
        recordExpectedCaret(if (at >= 0) at + shown.length else -1)
        if (shown.isEmpty()) endComposing()
        inputDone()
        return true
    }
    private fun hangulKey(text: String) = !symbols && !secure && !keyEventEditor && text.length == 1 &&
        HangulComposer.isJamo(text[0]) && layoutLanguage() == Spoken.Korean

    /** Hex Melior's Tiếng Việt layout: a plain ASCII letter on the letters page of a word field types through
     * [TelexComposer]. A password field ([secure]) and an email field (no [wordField] words to
     * read) keep their keys literal, as does a terminal's key-event editor and every symbol page. A browser's
     * address bar is where people search, so it composes, and [AddressRun] keeps addresses as typed. */
    private fun telexEnabled() = !symbols && pad == null && !secure && !keyEventEditor &&
        wordField && layoutLanguage() == Spoken.Vietnamese

    private fun vietnameseKey(text: String): Boolean {
        if (text.length != 1) return false
        val c = text[0]
        return (c in 'a'..'z' || c in 'A'..'Z') && telexEnabled() && !insideAddress()
    }
    /** The word an address mark follows goes back to its keys, if it is still what stands before the cursor.
     * With [mark] already committed after it, the word and the mark are replaced together. */
    private fun restoreAddress(mark: String? = null) {
        val (shown, keys) = addressRun.change() ?: return
        // A browser's inline completion is selected after the cursor; the mark would replace it anyway.
        if (hasSelection()) commitToTarget("")
        val old = if (mark == null) shown else shown + mark
        val new = if (mark == null) keys else keys + mark
        if (replace(old, new) && selStart >= 0) recordExpectedCaret(selStart)
    }

    /** A letter or digit straight after the mark: the run is an address after all, so its keys go back before
     * the key is typed. The run only matches read past the mark ([AddressRun.sync] excluding it). */
    private fun pendingAddressRestore(mark: Char? = addressPendingMark) {
        val text = mark?.toString() ?: return
        addressPendingMark = null
        addressRun.sync(target, text)
        restoreAddress(text)
    }

    /** An insertion that is not a typed key (dictation, a swipe, a picked suggestion) meets a pending address
     * mark the same way a letter does: text whose first word character is a letter or digit continues the
     * address, so the word before the mark goes back to its keys first; anything else (a leading space is
     * read past, as dictation and swipes add one) just clears the pending restore, keeping the converted word. */
    private fun consumePendingAddress(inserted: String) {
        val mark = addressPendingMark ?: return
        addressPendingMark = null
        if (inserted.trimStart().firstOrNull()?.isLetterOrDigit() == true) pendingAddressRestore(mark)
    }
    /** An address bar's cursor stands in something already an address (docs.google, https://x): its keys stay literal. */
    private fun insideAddress(): Boolean {
        if (!exactField || !telex.isEmpty) return false
        val before = target.before(96) ?: return true
        return before.takeLastWhile { !it.isWhitespace() }.any { it in ADDRESS_MARKS } ||
            target.after(96).orEmpty().takeWhile { !it.isWhitespace() }.any { it in ADDRESS_MARKS }
    }

    /** Hex Melior's Tiếng Việt layout: [key] joins the syllable being composed (null takes one visible character
     * back), which the editor shows as its composing text until space, a mark, Enter or a cursor move finishes
     * it. An editor that takes no composing text loses nothing: the key goes in literally instead. */
    private fun composeTelex(key: Char?): Boolean {
        if (key == null && (!composing || telex.isEmpty || hasSelection())) return false
        keyIn(); edited(); kept.drop(); undo = null; clearSpaces()
        if (regionEnded && !telex.isEmpty) {
            // Some editors finish composition independently. Reclaim only our verified suffix,
            // never an arbitrary range after a cursor move, a field change or a stale read.
            regionEnded = false
            if (composingStart < 0 || selStart != composingStart + telex.text.length ||
                !endsWith(telex.text) || !target.composingRegion(composingStart, selStart)) {
                telex.reset(); composing = false; composingStart = -1
                if (key == null) return false
            }
        }
        if (telex.isEmpty) {
            if (exactField) addressRun.sync(target)
            endComposing(); composing = true; composingStart = minOf(selStart, selEnd)
            regionEnded = false; reportedRegion = false
        }
        reportedRegion = false
        val shown = if (key != null) telex.type(key) else telex.backspace().orEmpty()
        val at = composingStart
        // Register before compose: an in-process editor can echo its selection synchronously.
        recordExpectedCaret(if (at >= 0) at + shown.length else -1)
        if (if (at >= 0) !composeToTarget(shown, at) else !target.compose(shown)) {
            recordExpectedCaret(-1)
            telex.reset(); composing = false; composingStart = -1; target.finishComposing()
            if (key != null) type(key.toString()) else delete()
            return true
        }
        if (shown.isEmpty()) endComposing() else showStrip(emptyList())
        inputDone()
        return true
    }
    // Spaces, each remembered with the text before the cursor it left, so anything else in between
    // (another key, a tap in the text) cancels it: a space for double-space, a picked suggestion's
    // own space, and a space a pick held because the text after the cursor already separates it.
    private var spaceAnchor: String? = null
    private var spaceAt = 0L
    private var pickedAnchor: String? = null
    // With Labs › Keyboard › Punctuation after autocorrect on, the space an autocorrection or a text replacement typed
    // with its fix on space: a clause mark takes it as it takes a pick's ("keyboadr", space, "." gives "keyboard.").
    // A space typed after an unchanged word keeps it. Off, it is never set, so nothing changes.
    private var fixedAnchor: String? = null
    private var heldAnchor: String? = null
    var secure = true
        private set
    // Undo dictation, as iPhone Hex's: the dictation just inserted and the text after it then, offered
    // back until the next edit, 12 s, or the cursor leaving its end, so the chip never does nothing.
    private data class Dictated(val text: String, val after: String, val standalone: Boolean = false)
    private var dictated: Dictated? = null
    private val dropDictation = Runnable { offerUndo(null) }
    private val continuation = DictationContinuation()
    // Labs › Learn from my fixes: the dictation just inserted, followed by anchors until it settles (60 s, a new
    // dictation, or leaving the field). It holds text only in memory and reports only what it saw in place.
    private val tracker = DictationTracker(target, clock) { learned?.invoke(it) }
    private val checkDictation = object : Runnable {
        override fun run() {
            tracker.observe()
            if (tracker.isTracking) main?.postDelayed(this, DictationTracker.checkInterval)
        }
    }
    // Keyboard › Swipe typing (SwipeTyping.kt). The word a swipe just typed, until anything else changes the text:
    // the strip offers its other readings, any of which takes its place, and delete takes it back.
    private data class Swiped(val word: String, val alternatives: List<String>)
    private var swiped: Swiped? = null
    // The text before the cursor right after a swiped word: a letter, digit or opening mark tapped next goes in after
    // a space, as Gboard keeps one pending; closing marks go against the word (SpaceRules.JOINERS).
    private var swipeAnchor: String? = null
    // The word delete just took back and the text before the cursor then: the strip offers it again (Gboard).
    private var takenBack: Pair<String, String>? = null
    private val retries = SwipeRetries()
    /** A swipe is under way: from the touch becoming one until it ends. */
    var swiping = false
        private set
    /** The strip already said, in this field, that its swipes can't be read. */
    private var toldSwipe = false

    @JvmOverloads
    fun startInput(attribute: EditorInfo, keepState: Boolean = false) {
        if (keepState) {
            editor = attribute
            selStart = attribute.initialSelStart; selEnd = attribute.initialSelEnd; reportedCaret = selStart
            return
        }
        tracker.finish()
        edited()
        // The previous field's word, composing region and all, is gone with it.
        composing = false; composingStart = -1; hangul.reset(); telex.reset(); addressRun.reset(); addressPendingMark = null
        editor = attribute
        val field = FieldTyping.of(attribute.inputType, attribute.imeOptions)
        secure = field.secure
        wordField = field.words
        correctingField = field.corrects
        exactField = field.exact
        keyEventEditor = field.keyEvents
        learnsTyping = field.learns
        resetTyping(); word = null; clearSpaces(); forgetSwipe(); toldSwipe = false
        adaptive = adaptiveTouch(); adaptive?.beginSession()
        fast = fastTaps()
        pad = Pad.of(attribute.inputType)
        symbols = pad != null
        more = false; shift.reset()
        selStart = attribute.initialSelStart; selEnd = attribute.initialSelEnd; reportedCaret = selStart
        refreshCaps(force = true)
    }

    fun updateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
                        candidatesStart: Int = -1, candidatesEnd: Int = -1) {
        val reportedBefore = reportedCaret
        reportedCaret = newSelStart
        if (!telex.isEmpty && newSelStart == newSelEnd && expectedCaret >= 0) {
            // A consumed echo can point back inside this run. An identical syllable elsewhere
            // is a real move. Even inside the run, require the editor to still have the full
            // syllable at its cursor. Outstanding echoes across separators are handled below.
            if (newSelStart > composingStart && newSelStart < expectedCaret &&
                (oldSelStart == expectedCaret || newSelStart !in pendingCarets) && endsWith(telex.text)) return
            // A missing span by itself is normal in web editors. Only a previously
            // confirmed span disappearing at an unchanged caret means it was closed.
            if (newSelStart == expectedCaret) {
                if (candidatesStart == composingStart && candidatesEnd == expectedCaret) {
                    reportedRegion = true; regionEnded = false
                } else if (reportedRegion && oldSelStart == expectedCaret && candidatesStart < 0) {
                    regionEnded = true; reportedRegion = false
                }
            }
        }
        tracker.observe()
        // A late report that only the composing span changed (the word a space just finished) carries a caret
        // from before the keys typed since. It is no move, so it must not rewind where the next Telex word starts.
        val lateSpanReport = oldSelStart == newSelStart && oldSelEnd == newSelEnd && newSelStart == newSelEnd &&
            expectedCaret >= 0 && newSelStart != expectedCaret && selStart == expectedCaret && selEnd == expectedCaret &&
            telexEnabled()
        selectionSeq++
        if (!lateSpanReport) { selStart = newSelStart; selEnd = newSelEnd }
        dictated?.let { if (!undoable(it)) offerUndo(null) }
        if (oldSelStart != newSelStart || oldSelEnd != newSelEnd) {
            if (expectedCaret >= 0) {
                // After a delete the caret passes the same place twice, so a report of it may be the earlier pass with
                // more still to come. Those are ours while the syllable is still whole before the real cursor.
                // One that does not go on from the last report skipped some, so what still waits here proves nothing.
                val passing = telexEnabled() && oldSelStart == reportedBefore && newSelStart == newSelEnd && newSelStart in pendingCarets &&
                    (telex.isEmpty || endsWith(telex.text))
                if (newSelStart == expectedCaret && newSelEnd == expectedCaret) {
                    if (passing) repeat(pendingCarets.indexOf(newSelStart) + 1) { pendingCarets.removeFirst() }
                    else pendingCarets.clear()
                } else if (newSelStart != newSelEnd || oldSelStart == expectedCaret && !passing) {
                    adaptive?.forget(); resetTyping(); showStrip(emptyList())
                } else {
                    val idx = pendingCarets.indexOf(newSelStart)
                    if (idx >= 0) {
                        repeat(idx + 1) { pendingCarets.removeFirst() }
                        // A delayed echo must not rewind the next Telex composing region.
                        if (telexEnabled()) {
                            selStart = expectedCaret; selEnd = expectedCaret
                        }
                    } else {
                        val lastUndo = undo
                        val activeWord = word?.takeIf { it.token.isNotEmpty() }
                        val matchesHost = when {
                            lastUndo != null -> endsWith(lastUndo.committed)
                            activeWord != null -> wordBeforeCursorMatches(activeWord)
                            else -> false
                        }
                        if (!matchesHost) {
                            adaptive?.forget(); resetTyping(); showStrip(emptyList())
                        } else {
                            expectedCaret = newSelStart
                            pendingCarets.clear()
                        }
                    }
                }
            }
            // The cursor left the word a swipe typed (or the place delete took it back from): its strip goes.
            val s = swiped; val back = takenBack
            if (!swiping && ((s != null && (newSelStart != newSelEnd || !endsWith(s.word))) ||
                    (back != null && (newSelStart != newSelEnd || !sameAnchor(back.second, before()))))) {
                forgetSwipe(); retries.forget(); showStrip(emptyList())
            }
            // A report of our own typing, late, must not undo a shift tapped since (Google Drive, not drive).
            val stillChosen = shift.chosen && shiftEdits == edits && shiftCaret == expectedCaret
            if (!(stillChosen && expectedCaret >= 0 && telexEnabled())) refreshCaps()
            // The strip's Undo tool follows the autocorrection still being right before the cursor.
            if (feedback.keyboardTools && undo != null) surface?.toolsChanged()
        }
    }

    /** The number row changed (Labs › Keyboard › Number row): the keys redraw with it at once. */
    fun numberRowChanged() { showPlane() }

    /** Labs › Keyboard › SwiftKey layout changed: the keys redraw with it, or without it, at once. */
    fun swiftKeyLayoutChanged() { showPlane() }

    /** Labs › Keyboard › Compact German layout changed: German's keys redraw with or without their umlaut keys. */
    fun compactGermanChanged() { showPlane() }
    fun hungarianQwertyChanged() { showPlane() }

    /** The local currency changed (Labs › Keyboard › Local currency): the ?123 page and d's held symbol
     * redraw with the phone's own. */
    fun localCurrencyChanged() { showPlane() }

    /** Suggest swear words changed: the current word's suggestions follow at once. */
    fun swearWordsChanged() {
        word?.let {
            it.suggestSwearWords = feedback.suggestSwearWords
            showSuggestions(it)
        }
    }

    fun letterSpacesChanged() {
        word?.let {
            it.letterSpaces = feedback.letterSpaces
            showSuggestions(it)
        }
    }

    fun shiftedWordsChanged() {
        word?.let {
            it.shiftedWords = feedback.shiftedWords
            showSuggestions(it)
        }
    }

    /** Labs › Keyboard › Emoji suggestions changed: the current word's strip follows at once,
     * reading the bundled list then if it was never read. */
    fun emojiSuggestionsChanged() { word?.let { showSuggestions(it) } }

    /** Labs › Keyboard › Keyboard tools (or Keyboard tools between words) changed: the strip's tools follow at once,
     * and a field with nothing before the cursor or a sentence's end before it asks for its predictions again
     * because its sentence starters depend on the labs. A word being typed, a swipe's readings and a word Delete
     * took back own the strip, so they are left alone. */
    fun keyboardToolsChanged() {
        val w = word
        if (w != null && w.token.isEmpty() && !secure && !symbols && !swiping &&
            swiped == null && takenBack == null && selStart == selEnd) {
            val b = before()
            if (b.isEmpty() || TypingWord.startsSentence(b)) showPredictions(b)
        }
        surface?.toolsChanged()
    }

    /** The clipboard changed: the strip's Paste tool comes or goes at once. */
    fun clipboardChanged() { surface?.toolsChanged() }

    /** Android's personal dictionary changed: every loaded language reads it again, off the main thread. */
    fun personalWordsChanged() { for (decoder in models.values) loadPersonal(decoder) }
    private fun loadPersonal(decoder: SpatialDecoder) {
        val read = readPersonal ?: return
        background.execute { decoder.personal = read(decoder.model) }
    }

    // The caps mode the field last answered, for this cursor, this mask and this edit: a space asks for the next words it
    // offers and again when the app reports the space, and getCursorCapsMode waits on the app's main thread like every
    // other call. Any edit of ours asks again ([edits]).
    private var capsCaret = -2
    private var capsMask = -1
    private var capsEdits = -1
    private var capsAnswer = false
    private var edits = 0
    // The edit and our own caret when shift was last tapped: anything put in or taken out since ends that choice.
    private var shiftEdits = -1
    private var shiftCaret = -1
    /** Whether the field asks for a capital here (with Auto-capitalisation on), or caps lock is on: what shift would show. */
    private fun capsWanted(): Boolean {
        if (shift.locked) return true
        // Korean has no capitals: its shift doubles a consonant, so it never comes on by itself.
        if (!feedback.autoCapitalize || layoutLanguage() == Spoken.Korean) return false
        val mask = (editor?.inputType ?: 0) and
            (InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        if (emojiQuery != null || secure || mask == 0) return false
        // A field that never told us where its cursor is has no "same cursor" to keep: ask it every time.
        if (selStart < 0) return target.capsMode(mask) != 0
        if (capsCaret == selStart && capsMask == mask && capsEdits == edits) return capsAnswer
        capsAnswer = target.capsMode(mask) != 0
        capsCaret = selStart; capsMask = mask; capsEdits = edits
        return capsAnswer
    }
    private fun refreshCaps(force: Boolean = false) {
        val was = shift.uppercase
        shift.auto(capsWanted())
        if (force || was != shift.uppercase) showPlane()
    }
    private fun showPlane() {
        // A number, phone or date pad never draws a currency, so it never reads the phone's. The letters
        // page reads it for d's held symbol, as the ?123 page does for its $.
        surface?.showPage(KeyboardPage(layoutLanguage(), symbols, more, shift.uppercase, shift.locked, EnterKey.from(editor),
            FieldKind.of(editor?.inputType ?: 0), pad, feedback.numberRow,
            if (feedback.localCurrency && pad == null) LocalCurrency.local() else null, feedback.swiftKeyLayout,
            feedback.compactGerman, feedback.hungarianQwerty,
            pack = if (pad == null && !symbols) packLayout() else null, secure = secure))
        // The strip's Emoji tool follows the page (Labs › Keyboard › Keyboard tools): the keys' emoji key is
        // on the letters only, never on a symbol page or a pad.
        val emoji = emojiAvailable
        val changed = emoji != lastEmojiAvailable
        lastEmojiAvailable = emoji
        if (changed && feedback.keyboardTools) surface?.toolsChanged()
    }
    /** Shift went down: it acts at once, so a held shift and a letter type a capital. */
    fun shiftDown() {
        if (symbols) return
        shift.down(clock()); showPlane()
        shiftEdits = edits; shiftCaret = expectedCaret
    }
    /** Shift lifted: releases a held shift or tap, never toggling symbol pages. */
    fun shiftUp() {
        val was = shift.uppercase
        shift.up()
        if (!symbols && was != shift.uppercase) showPlane()
    }
    /** Symbol page switch (=< and ?123 on row 3 of the symbol pages). */
    fun moreSymbols() {
        if (!symbols) return
        more = !more
        showPlane()
    }
    /** Cancels a held shift without locking or toggling symbol pages. */
    fun cancelShift() {
        if (!shift.held) return
        val was = shift.uppercase
        shift.typed()
        shift.up()
        if (!shift.locked) shift.auto(capsWanted())
        if (!symbols && was != shift.uppercase) showPlane()
    }
    /** ?123 and ABC. A word being typed goes along, as on Gboard and iPhone Hex: its strip stays, a mark on the
     * symbol page ends it as on the letters ("teh" ?123 "?" is "the?"), and back on the letters it goes on. */
    fun mode() {
        if (shift.held) {
            shift.typed()
            shift.up()
            if (!shift.locked) shift.auto(capsWanted())
        }
        symbols = !symbols; more = false; shift.forgetTap(); showPlane()
        val w = word
        if (w != null && w.token.isNotEmpty() && wordBeforeCursorMatches(w)) { showSuggestions(w); return }
        resetTyping(); clearSpaces(); showStrip(emptyList())
    }
    /** Back to the letters page from wherever (the emoji panel's and the symbol pad's ABC). */
    fun letters() {
        if (pad == null && !symbols) return
        adaptive?.forget(); resetTyping(); clearSpaces(); showStrip(emptyList())
        pad = null; symbols = false; more = false; shift.forgetTap(); showPlane()
    }
    /** A pad's own switches: the phone pad's symbols and back, the symbol page's 1234 key. */
    fun pad(next: Pad) { adaptive?.forget(); resetTyping(); clearSpaces(); showStrip(emptyList()); pad = next; symbols = true; more = false; showPlane() }
    /** The symbol pad's !?#: back to the symbol page. */
    fun symbolsPage() { adaptive?.forget(); resetTyping(); pad = null; symbols = true; more = false; showPlane() }
    private fun resetTyping(keepCarets: Boolean = false) {
        endComposing()
        cancelChip(); word?.reset(); undo = null; prefix = ""; kept.drop()
        if (!keepCarets) { expectedCaret = -1; pendingCarets.clear() }
    }

    // The editor may acknowledge a space or punctuation after the next syllable has
    // already started. Track it with the previous word until that echo arrives.
    private fun commitSeparator(value: String): Boolean {
        val track = telexEnabled() && !hasSelection() && selStart >= 0
        resetTyping(keepCarets = track)
        val ok = commitToTarget(value)
        if (track) recordExpectedCaret(if (ok) selStart else -1)
        return ok
    }
    private fun clearSpaces() { spaceAnchor = null; pickedAnchor = null; fixedAnchor = null; heldAnchor = null; swipeAnchor = null }

    // Labs › Keyboard › Adaptive touch while it is on: the word reads your own key centres once it has them.
    private var adaptive: AdaptiveTouch? = null
    // It learns only where autocorrect reads words: a field that takes corrections and lets Hex learn, never a password
    // or a terminal, with Autocorrect and Spatial autocorrect on and a typing model of the layout's own.
    private val teacher get() = adaptive?.takeIf {
        correctingField && learnsTyping && !secure && !keyEventEditor && autocorrectOn && feedback.spatial &&
            word?.standIn == false
    }
    /** Labs › Keyboard › Adaptive touch was turned on or off: the word in progress reads with it, or without it, now. */
    fun adaptiveTouchChanged() {
        adaptive?.save(); adaptive?.forget()
        adaptive = adaptiveTouch()
        word?.adaptive = adaptive
    }
    // What a space, mark or Return tells Adaptive touch about the word it ends, [before] the text still ending in it: the
    // word as typed, or what autocorrect made of it ([fix]). Two words joined teach nothing, and neither does a word the
    // keys lost track of or, left as typed, one no dictionary has.
    private fun teachEnd(before: String, fix: Correction? = null) {
        val t = teacher ?: return
        val token = word?.token.orEmpty()
        if (token.isNotEmpty() && !before.endsWith(token)) return t.forget()
        // A word left as typed teaches only when a dictionary has it: a typo left in place would teach its misses.
        val known = token.isNotEmpty() && word?.knows(token) == true
        if (fix == null) return t.finish(token.ifEmpty { null }, before, known = known)
        if (' ' in fix.original && ' ' !in fix.replacement) return t.forget()
        val kept = fix.replacement == token || fix.replacement.endsWith(" $token")
        t.finish(token.ifEmpty { null }, before, if (kept) null else fix.replacement, ' ' in fix.original, known)
    }
    // Labs › Keyboard › Looser fast taps while it is on: fast taps read looser, tuned only where Adaptive touch learns.
    private var fast: FastTaps? = null
    private val tuner get() = fast?.takeIf {
        correctingField && learnsTyping && !secure && !keyEventEditor && autocorrectOn && feedback.spatial &&
            word?.standIn == false
    }
    /** Labs › Keyboard › Looser fast taps was turned on or off: the next taps read with it, or without it. */
    fun fastTapsChanged() { fast = fastTaps(); word?.fastTaps = fast }
    /** Looser fast taps' saved gain changed (reset in Settings, or its own step): the keys read with [saved] now. */
    fun fastTapsGainChanged(saved: Double) { fast?.retune(saved) }
    // A key went in now: how fast it came after the last one (0 with Looser fast taps off).
    private fun keyIn(): Double = fast?.key(clock()) ?: 0.0
    private fun forgetSwipe() { swiped = null; takenBack = null }
    private fun cancelChip() { pendingChip?.let { main?.removeCallbacks(it) }; pendingChip = null }
    fun configureTyping(keepWord: Boolean = false, beforeText: String? = null) {
        val typing = typingLanguage()
        // No model of its own: English's word list still gives the keys their geometry and your personal
        // dictionary, marked as a stand-in so none of English's words reach the strip or autocorrect. A layout
        // with keys of its own but no model yet (Русский) reads no words: its letters type as tapped.
        val layout = layoutLanguage()
        val language = typing ?: layout.layoutCode
        val standIn = typing == null
        literalLayout = typing == null && !layout.hasModel
        val active = word
        val pendingPack = pendingPackChanges.isNotEmpty()
        if (wordField && keepWord && active != null &&
            active.spatial == feedback.spatial && active.token.isNotEmpty() && wordBeforeCursorMatches(active) &&
            (pendingPack || (active.standIn == standIn && active.decoder.model.language == language))) {
            active.addsCapitals = feedback.autoCapitalize
            active.correctionStrength = feedback.correctionStrength
            showPlane(); showSuggestions(active); return
        }
        autocorrectCapable = allowsAutocorrect(language)
        pendingPackChanges.clear()
        resetTyping()
        word = if (wordField && !literalLayout) {
            try {
                TypingWord(models.getOrPut(language) { loadDecoder(language).also(::loadPersonal) }, feedback.spatial)
                    .also {
                        it.standIn = standIn
                        it.suggestSwearWords = feedback.suggestSwearWords
                        it.letterSpaces = feedback.letterSpaces
                        it.shiftedWords = feedback.shiftedWords
                        it.correctionStrength = feedback.correctionStrength
                        it.addsCapitals = feedback.autoCapitalize
                        it.adaptive = adaptive
                        it.fastTaps = fast
                    }
            } catch (_: Exception) { null } // The editor can still type if a pack/built-in model cannot be read.
        } else null
        showPlane()
        showSuggestions(word, beforeText)
    }

    /** Compatibility entry for callers that used the old global invalidation: scope it to the language of
     * the current word/typing choice instead of clearing every cached decoder. Ongoing input and undo survive. */
    fun languagePacksChanged() {
        val language = word?.decoder?.model?.language ?: runCatching { typingLanguage() }.getOrNull()
            ?: layoutLanguage().layoutCode
        languagePackChanged(language)
    }

    private fun hasOngoingInputOrUndo(): Boolean =
        word?.token?.isNotEmpty() == true || composing || !telex.isEmpty || !hangul.isEmpty || undo != null

    private data class BeforeRead(val read: Boolean, val text: String?)

    /** Whether a field read still shows the remembered word: a full read must end with it at a word start;
     * a short read may lag or be partial, but only when its end is a non-empty beginning of the word at a
     * word start. Empty, space/punctuation-ended, or different-word reads show the word is gone. */
    private fun readKeepsWord(active: TypingWord, before: String, asked: Int): Boolean {
        val token = active.token
        if (before.isEmpty() || token.isEmpty()) return false
        if (before.length >= asked) {
            return before.endsWith(token) &&
                (before.length == token.length || active.startsWord(before.dropLast(token.length)))
        }
        val maxLen = minOf(token.length, before.length)
        for (len in maxLen downTo 1) {
            if (before.endsWith(token.substring(0, len)) && active.startsWord(before.dropLast(len))) return true
        }
        return false
    }

    private fun applyDeferredPackChanges(knownBefore: String? = null): BeforeRead {
        if (pendingPackChanges.isEmpty()) return BeforeRead(false, null)
        val active = word
        var probe = BeforeRead(false, null)
        if (active != null && active.token.isNotEmpty()) {
            val token = active.token
            val asked = maxOf(96, token.length + 16)
            val before = if (knownBefore != null) knownBefore.takeLast(asked) else target.before(asked)
            probe = BeforeRead(true, before)
            val keep = when {
                before == null -> true
                else -> readKeepsWord(active, before, asked)
            }
            if (keep) return probe
            resetTyping()
            showStrip(emptyList())
        }
        if (composing || !telex.isEmpty || !hangul.isEmpty) return probe
        val before = when {
            knownBefore != null -> knownBefore
            probe.read -> probe.text
            secure -> ""
            else -> target.before(96)
        }
        probe = BeforeRead(true, before)
        pendingPackChanges.clear()
        configureTyping(beforeText = before.orEmpty())
        return probe
    }

    /** A finished pack install/removal invalidates ONLY that language's cached decoder. An ongoing word,
     * Telex/Hangul composition or autocorrection undo is never interrupted; the new decoder applies when a
     * new word starts. */
    fun languagePackChanged(language: String) {
        models.remove(language)
        val active = runCatching { typingLanguage() }.getOrNull() ?: layoutLanguage().layoutCode
        val relevant = active == language || word?.decoder?.model?.language == language
        if (!relevant) return
        if (hasOngoingInputOrUndo()) {
            pendingPackChanges.add(language)
            return
        }
        configureTyping()
    }

    // The strip while a word is typed: completions at once, then, after a pause, the model's whole
    // strip with what space will put in. A fix you turned down twice shows as a plain word. Words keep
    // their slots from one strip to the next while the same word is typed ([SteadyStrip]).
    private fun showSuggestions(w: TypingWord?, beforeText: String? = null) {
        cancelChip()
        if (w != null && w.token.isNotEmpty()) {
            // A stand-in's strip already is the finished one: nothing there changes after the pause.
            // A field that asked for no suggestions of its own gets no fix: space leaves its words alone.
            // With Keyboard › Autocorrect off the near words still come, as plain words space never puts in.
            val pause = correctingField && !w.standIn && canEndWord()
            val token = w.token
            val typed = shown(Suggestion(token, Suggestion.Kind.Typed))
            showWord(token, Suggestion.withEmoji(w.strip(autocorrect = false).map(::shown), emojiFor(w)),
                if (pause) typed else null, early = pause)
            if (!pause) return
            val fixes = autocorrectOn
            pendingChip = Runnable {
                pendingChip = null
                if (word === w && w.token == token) showWord(token, Suggestion.withEmoji(w.strip(fixes, nearWords = true).map {
                    if (it.kind == Suggestion.Kind.Fix && feedback.blocked(w.decoder.model.language, token, it.text))
                        Suggestion(it.text, Suggestion.Kind.Word) else it
                }.map(::shown), emojiFor(w)), typed)
            }.also { main?.postDelayed(it, CHIP_PAUSE_MS) ?: it.run() }
            return
        }
        val b = if (w != null && !symbols && selStart == selEnd) (beforeText ?: before()) else null
        showPredictions(if (b != null && w?.startsWord(b) == true && TypingWord.boundary(b.lastOrNull())) b else null)
    }
    /** The word being typed's strip, its words kept in their slots ([SteadyStrip]). */
    private fun showWord(token: String, slots: List<Suggestion>, typed: Suggestion?, early: Boolean = false) =
        surface?.shown(steady.arrange(token, slots, typed, early))
    /** Any other strip (next words, a swipe's, nothing): the next word's strip is laid out afresh.
     * [count] is how many slots it lays out: three, or four for a swipe's readings with Words in
     * the strip on 4. */
    private fun showStrip(slots: List<Suggestion>, count: Int = Suggestion.SLOTS) {
        steady.forget()
        surface?.suggestions(slots, count)
    }
    /** The current word's emoji when Labs › Keyboard › Emoji suggestions is on and the word names
     * one. The bundled list is read off the main thread the first time; once it is in memory this
     * word's strip is shown again. */
    private fun emojiFor(w: TypingWord): String? {
        if (w.standIn || !feedback.emojiSuggestions) return null
        val list = emoji ?: return null
        val hit = list.match(w.token, w.decoder.model.language)
        if (hit == null && !list.requested) list.load {
            // A pending autocorrect runnable draws this word again with the emoji when it fires.
            // Re-rendering now would cancel and restart its delay, flickering the Fix chip.
            val refresh = Runnable {
                if (pendingChip == null && word === w && w.token.isNotEmpty() && feedback.emojiSuggestions)
                    showSuggestions(w)
            }
            main?.post(refresh) ?: refresh.run()
        }
        return hit
    }

    /** Next words for the text before the cursor, capitalised as shift would be. An empty field with
     * Keyboard tools on leaves the strip's line to the tools instead of sentence starters, and so does a
     * sentence's end with Labs › Keyboard › Keyboard tools between words on too. */
    private fun showPredictions(before: String?) {
        val w = word
        showStrip(if (feedback.nextWordSuggestions && w != null && before != null && !symbols && canEndWord() &&
            !KeyboardTools.showsInEmptyField(feedback.keyboardTools, before) { afterOnce() } &&
            !KeyboardTools.showsAfterSentence(feedback.keyboardTools && feedback.toolsBetweenWords, before))
            w.predictions(before, capitalize = capsWanted()).map { shown(Suggestion(it, Suggestion.Kind.Next)) } else emptyList())
    }

    /** A slot as the strip shows it: with Labs › Keyboard › Smart quotes on, a word shows the ’ it
     * will insert ("I'm" shows "I’m"). A pick runs [smartWord] over this text again, which leaves a
     * curly apostrophe unchanged. */
    private fun shown(slot: Suggestion) =
        if (smartQuotesHere()) Suggestion(SmartQuotes.word(slot.text), slot.kind) else slot
    private fun before() = if (secure || (layoutLanguage() == Spoken.Vietnamese && (!wordField || exactField)))
        "" else target.before(96).orEmpty()
    private fun endsWith(suffix: String) = !secure && target.before(suffix.length) == suffix
    /** Whether text is selected, from the selection the field last reported ([updateSelection], or its own when the
     * keyboard started on it): getSelectedText waits on the app's main thread (up to 2 s), so it is asked only while
     * that selection is unknown, either end below 0. */
    private fun hasSelection() = if (selStart >= 0 && selEnd >= 0) selStart != selEnd
        else !secure && target.selected()?.isNotEmpty() == true
    // The text after the cursor for one key press: getTextAfterCursor waits on the app's main thread (up to 2 s),
    // and one press asked up to three times (canEndWord, then the strip's fix and its tools).
    private var afterRead = false
    private var afterText: String? = null
    private fun afterOnce(): String? {
        if (!afterRead) { afterRead = true; afterText = target.after(1) }
        return afterText
    }
    private fun canEndWord() = !secure && (afterOnce()?.firstOrNull()?.let {
        !it.isLetterOrDigit() && it !in "'’_/@#"
    } ?: true)
    private fun inputDone() {
        val was = shift.uppercase
        shift.typed()
        if (was != shift.uppercase) showPlane()
    }
    /** The letter a touch near a key's edge types: the key it landed on, or a neighbour within
     * TypingWord.REACH dp ([near], distances in dp) that the word list makes clearly likelier next. Only
     * while autocorrect is on in a word field on the letters page, never in a URL field, and never with caps lock. */
    fun likelierLetter(hit: Char, near: Map<Char, Double>, keys: Collection<Char>): Char {
        val w = word ?: return hit
        if (emojiQuery != null || w.standIn || exactField || near.isEmpty() || symbols || shift.locked || !autocorrectOn || !target.connected) return hit
        return w.likelierKey(hit, near, keys)
    }
    /** Shift as the keys show it: letters type capitals while it is on or held. */
    val uppercase get() = shift.uppercase

    /** Labs › Keyboard › Emoji search's query while its field is open: every key types into it instead of the app's
     * field, and nothing typed there is suggested, corrected, learned or remembered ([searchEmoji]). */
    var emojiQuery: EmojiQuery? = null
        private set

    /** The emoji search opened ([query]) or closed (null): the word in progress ends, and shift follows the search
     * (no capital to start it) or the field again. */
    fun searchEmoji(query: EmojiQuery?) {
        emojiQuery = query
        adaptive?.forget(); resetTyping(); clearSpaces(); showStrip(emptyList())
        refreshCaps(force = true)
    }

    /** A pick from the emoji search goes into the app's field, as a pick from the panel does. */
    fun typeIntoField(value: String) {
        val query = emojiQuery
        emojiQuery = null
        try { type(value) } finally { emojiQuery = query }
    }

    /** While the emoji search is open, [text] goes into its query: true when it did. */
    private fun searched(text: String): Boolean {
        val query = emojiQuery ?: return false
        query.type(text); inputDone()
        return true
    }

    /** Whether the keys' emoji key is there to open the panel: on the letters page only, never on the
     * symbol pages or a number, phone or date pad, where it is the pad key or absent. */
    val emojiAvailable get() = pad == null && !symbols

    /** A letter key typed [text] at (x, y) on [grid]'s keys; [explicit] when it was a held option, [aimed] false when the
     * touch slid onto the key, so where it went down says nothing of where you aim. */
    fun letter(text: String, x: Double, y: Double, grid: KeyGrid, explicit: Boolean = false, aimed: Boolean = true) {
        if (searched(text)) return
        if (!target.connected) return
        val probe = applyDeferredPackChanges()
        // A letter straight after an address mark continues the address: the word before the mark goes back
        // to its keys first (see [addressPendingMark]).
        if (addressPendingMark != null && text.length == 1 && text[0].isLetterOrDigit()) pendingAddressRestore()
        if (hangulKey(text) && composeHangul(text[0])) return
        if (vietnameseKey(text) && composeTelex(text[0])) return
        val speed = keyIn()
        edited(); kept.drop()
        val w = word
        if (w == null || symbols || !text.single().isLetter()) {
            type(text, reuseBefore = if (probe.read) probe.text.orEmpty() else null)
            return
        }
        undo = null
        if (w.token.isEmpty()) {
            val b = takeHeldSpace(if (probe.read) probe.text.orEmpty() else before())
            prefix = b.takeLast(40); w.reset(b)
            if (!w.startsWord(b) || !canEndWord()) { type(text, reuseBefore = b); return }
        }
        clearSpaces()
        if (w.token.length >= TypingWord.MAX_LENGTH) { type(text, reuseBefore = if (probe.read) probe.text.orEmpty() else null); return }
        val start = if (expectedCaret >= 0) expectedCaret else minOf(selStart, selEnd)
        recordExpectedCaret(if (start >= 0) start + text.length else -1)
        if (commitToTarget(text)) {
            if (explicit) { w.explicit(text); teacher?.untapped() }
            else { w.letter(text, x, y, grid, speed); teacher?.typed(text.single(), x, y, grid, aimed) }
            showSuggestions(w)
        } else resetTyping()
        inputDone()
    }
    /** Labs › Keyboard › Hardware keyboard: whether a physical keyboard's letters and spaces are typed through the word
     * model here — a plain word field whose language has a typing model of its own. A password field, an email, URL or
     * no-suggestion field, a terminal's own text, a number pad and a language English only stands in for all keep their
     * keys exactly as they were: Hex reads none of them. */
    val hardwareTyping get() = correctingField && !secure && !keyEventEditor && !symbols && !literalLayout &&
        word?.standIn == false && target.connected

    /** Labs › Keyboard › Hardware keyboard: [text] is one letter typed on a physical keyboard, as its layout made it (a
     * capital, an accent). It joins the word in progress as the editor's composing text, so the strip offers its fixes
     * and space or a mark puts one in. False when Hex must not type it — no model, no editor, or a caret inside a word
     * Hex didn't start — and the app's own key handling types it as it always did. */
    fun hardwareLetter(text: String): Boolean {
        if (!target.connected) return false
        val probe = applyDeferredPackChanges()
        if (!hardwareTyping || text.length != 1 || !text[0].isLetter()) return false
        val w = word ?: return false
        var b = ""
        if (w.token.isEmpty()) {
            b = if (probe.read) probe.text.orEmpty() else before()
            if (!w.startsWord(b) || !canEndWord()) { resetTyping(); return false }
        } else if (probe.read) {
            val before = probe.text ?: return false
            val asked = maxOf(96, w.token.length + 16)
            if (before.isEmpty()) { resetTyping(); return false }
            if (before.length < asked) {
                if (!before.endsWith(w.token)) return false
                if (before.length > w.token.length && !w.startsWord(before.dropLast(w.token.length))) return false
            } else if (!before.endsWith(w.token) ||
                (before.length > w.token.length && !w.startsWord(before.dropLast(w.token.length)))) {
                resetTyping(); return false
            }
        } else if (!wordBeforeCursorMatches(w)) {
            resetTyping(); return false
        }
        edited(); kept.drop(); undo = null
        if (w.token.isEmpty()) {
            b = takeHeldSpace(b)
            prefix = b.takeLast(40); w.reset(b)
        }
        clearSpaces()
        // Longer than the word the keys read: the letter goes in as text, and the word in progress is left as typed.
        if (w.token.length >= TypingWord.MAX_LENGTH) { type(text); return true }
        val at = when {
            composing && composingStart >= 0 -> composingStart
            expectedCaret >= 0 -> expectedCaret
            else -> minOf(selStart, selEnd)
        }
        // The editor never said where its cursor is: the letter is committed as text, and space still reads the spelling
        // from the text before it.
        if (at < 0) {
            if (!commitToTarget(text)) { resetTyping(); return false }
        } else if (composeToTarget(w.token + text, at)) {
            composing = true; composingStart = at
            recordExpectedCaret(at + w.token.length + text.length)
        } else {
            resetTyping(); return false
        }
        w.hardwareLetter(text)
        showSuggestions(w)
        inputDone()
        return true
    }

    /** Backspace on a physical keyboard: while a word is composing its last letter goes; otherwise it is the keys'
     * own Delete, which reverts a correction still right before the cursor first ("teh" comes back from "the "). */
    fun hardwareBackspace(): Boolean {
        if (!target.connected) return false
        applyDeferredPackChanges()
        if (!hardwareTyping) return false
        val w = word
        if (composing && w != null && w.token.isNotEmpty() && !hasSelection()) {
            edited(); kept.drop(); clearSpaces()
            w.pop()
            if (w.token.isEmpty()) {
                deleteBeforeTarget(1, codePoints = true)
                endComposing()
                showStrip(emptyList())
            } else {
                composeToTarget(w.token, composingStart)
                recordExpectedCaret(composingStart + w.token.length)
                showSuggestions(w)
            }
            return true
        }
        delete()
        return true
    }

    /** A key that ends the word in progress (Enter, Tab, an arrow, a shortcut): its composing text is finished as typed —
     * never corrected — and the app takes the key as its own. */
    fun hardwareFinish() {
        if (target.connected) applyDeferredPackChanges()
        if (!composing) return
        resetTyping(); clearSpaces(); showStrip(emptyList())
    }

    // A space a pick held goes in before the next word starts; returns the text before the cursor.
    private fun takeHeldSpace(before: String): String {
        val held = sameAnchor(heldAnchor, before)
        if (!held && !sameAnchor(swipeAnchor, before)) return before
        heldAnchor = null; swipeAnchor = null
        if (!commitToTarget(" ")) return before
        if (expectedCaret >= 0) recordExpectedCaret(expectedCaret + 1)
        return advanceBefore(before, 0, " ")
    }
    private fun replace(old: String, new: String): Boolean {
        if (secure || !target.connected) return false
        // A physical keyboard's word is composing text: it becomes plain text before it is replaced, so the delete and
        // the commit act on what the editor holds.
        endComposing()
        // With a non-empty selection deleteSurroundingText would remove text outside the selection.
        if (hasSelection() || (old.isNotEmpty() && !endsWith(old))) return false
        val seq = selectionSeq
        val hadKnown = selStart >= 0 && selEnd >= 0
        val base = selStart
        target.beginBatch()
        val ok = try {
            (old.isEmpty() || target.deleteBefore(old.length)) && target.commit(new)
        } finally { target.endBatch() }
        if (ok && selectionSeq == seq && hadKnown) {
            val caret = (base - old.length).coerceAtLeast(0) + new.length
            selStart = caret; selEnd = caret
        }
        return ok
    }

    /** A strip slot was tapped. What was typed, a fix or a word goes in with its space, unless the text
     * after the cursor already starts with a space or closing mark: then the space waits for the next
     * key that starts a word. A space right after a picked word is swallowed (it still counts towards
     * double-space), and a closing mark takes its place (in a URL field, also / and the other joiners).
     * A next word picked right after a word with no space yet ("up to‸ best") puts that space in first,
     * where the strip offers next words ([showPredictions]: nothing letter-like after the cursor, so never
     * inside a word); and a word being typed with a letter after the cursor (Gmail's Smart Compose text)
     * goes in with its space before that text rather than a tap that does nothing. */
    fun pickSuggestion(text: String) {
        val w = word ?: return
        if (pickSwiped(text)) return
        edited()
        if (secure || (symbols && w.token.isEmpty())) return
        val old = w.token
        val b = before()
        if (old.isNotEmpty() && !wordBeforeCursorMatches(w, b)) { resetTyping(); showStrip(emptyList()); return }
        val lead = old.isEmpty() && canEndWord() && !w.startsWord(b) && TypingWord.endsBareWord(b)
        // A next word goes in only where the strip offers next words: never before a letter, as inside a word.
        if (old.isEmpty() && (!canEndWord() || (!lead && !w.startsWord(b)))) return
        val holds = SpaceRules.separates(afterOnce())
        clearSpaces()
        val committed = smartWord(text)
        // Adaptive touch: a pick of the same length teaches the letters it changed, and tapping what was typed over the
        // fix space would make teaches all of them.
        teacher?.let { t ->
            if (old.isNotEmpty()) t.picked(old, text, overCorrection = text == old && autocorrectOn && correctingField &&
                w.replacement() != null, before = b)
        }
        // Labs › Keyboard › Learn new words: what was typed, tapped as typed, is a spelling you keep.
        val keptBefore = if (old.isNotEmpty() && sameSpelling(text, old)) b.dropLast(old.length) else null
        val inserted = (if (lead) " " else "") + (if (holds) committed else "$committed ")
        consumePendingAddress(inserted)
        if (replace(old, inserted)) {
            if (keptBefore != null) learn(w, old, keptBefore)
            // Looser fast taps: a correction picked for a fast word says its taps strayed further than they were read.
            if (old.isNotEmpty()) tuner?.picked(old, text, w.speed)
            resetTyping()
            val after = advanceBefore(b, old.length, inserted)
            if (holds) heldAnchor = after else pickedAnchor = after
            showPredictions(after)
            inputDone()
        }
    }

    private fun sameSpelling(a: String, b: String) = a.replace('\u2019', '\'') == b.replace('\u2019', '\'')

    /** Labs › Keyboard › Learn new words: the word an undone autocorrection put back ends unchanged here, [b] the text
     * before the cursor as it ends: it is a spelling you kept. */
    private fun learnKept(b: String) {
        val w = word
        val k = kept.ended(b, w?.token, w?.decoder?.model?.language) ?: return
        learn(w ?: return, k.word, k.before)
    }

    /** Labs › Keyboard › Learn new words: [typed], kept as typed after [before], joins the personal dictionary when no
     * dictionary knows it. Only in a field Hex may learn from that reads words with a model of its own: never a
     * password, URL or incognito field, nor a stand-in's keys. */
    private fun learn(w: TypingWord, typed: String, before: String) {
        val add = learnWord ?: return
        if (!LearnedWords.allowed(feedback.learnWords, secure, exactField, keyEventEditor, learnsTyping, w.standIn)) return
        val spelling = LearnedWords.candidate(typed, before, { w.decoder.model.code(it) != 0 }, w::knows,
            blocked = { w.decoder.model.neverSuggest.blocks(it, false, -1) }) ?: return
        add(spelling, w.decoder.model.language)
    }

    /** A word a pick, autocorrection or swipe commits: with Labs › Keyboard › Smart quotes on, its
     * straight apostrophes go in as ’ ("don't" becomes "don’t"). Off, it is exactly the text offered. */
    private fun smartWord(text: String) = if (smartQuotesHere()) SmartQuotes.word(text) else text

    /** Whether Labs › Keyboard › Smart quotes applies at the cursor: its toggle on, in a plain text
     * field, and not in a password, email, URL or TYPE_NULL field (a terminal), whose text must keep
     * the straight quotes it has always taken. */
    private fun smartQuotesHere(): Boolean = feedback.smartQuotes && plainTextField()

    /** Labs › Keyboard › Closing quotes take the space (#3001): a " or ” typed while a quote is open in the
     * paragraph replaces the one space before the cursor, whoever typed it ("see you soon " then " gives
     * "see you soon"), going in as ” with Smart quotes. It reads only the text, so the space survives the
     * switch to ?123. Off, or outside a plain text field, the quote goes in as before. */
    private fun closeQuote(mark: Char): Boolean {
        val b = before()
        if (!feedback.closingQuoteTakesSpace || exactField || !plainTextField() || !b.endsWith(" ")) return false
        if (!SpaceRules.closingQuoteTakesSpace(target.before(SpaceRules.QUOTE_LOOKBACK).orEmpty())) return false
        edited()
        val placed = (if (mark == '"' && smartQuotesHere()) SmartQuotes.CLOSING_DOUBLE else mark).toString()
        clearSpaces()
        if (!replace(" ", placed)) return false
        resetTyping(); showPredictions(advanceBefore(b, 1, placed)); inputDone()
        return true
    }

    /** A plain text field: not a password, email, URL or TYPE_NULL field (a terminal). */
    private fun plainTextField(): Boolean {
        if (secure) return false
        val type = FieldTyping.withTextClass(editor?.inputType ?: 0)
        return (type and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT && FieldKind.of(type) == FieldKind.Text
    }

    /** The space bar, tapped at [point] in [grid]'s coordinates (null off the letters page). */
    fun space(point: KeyPoint? = null, grid: KeyGrid? = null, reuseBefore: String? = null) {
        if (searched(" ")) return
        if (!target.connected) return
        keyIn()
        edited()
        addressPendingMark = null
        // The word a physical keyboard typed is composing text: a space replaces it, so it becomes plain text first.
        endComposing()
        val now = clock()
        val b = reuseBefore ?: before()
        when {
            // The text after the cursor already separates the picked word: the first space keeps the held
            // space for the next word, and a second one goes in.
            sameAnchor(heldAnchor, b) && !sameAnchor(spaceAnchor, b) -> {
                spaceAnchor = b; spaceAt = now; showPredictions(b); return
            }
            sameAnchor(heldAnchor, b) -> {
                clearSpaces(); resetTyping()
                if (commitToTarget(" ")) afterSpace(now, advanceBefore(b, 0, " "))
                return
            }
            sameAnchor(pickedAnchor, b) -> { clearSpaces(); spaceAnchor = b; spaceAt = now; showPredictions(b); return }
            (word != null || (wordField && literalLayout && !telexEnabled())) && !exactField && sameAnchor(spaceAnchor, b) &&
                feedback.doubleSpacePeriod &&
                now - spaceAt <= SpaceRules.DOUBLE_SPACE_MS && SpaceRules.periodFits(b) -> {
                clearSpaces()
                if (replace(" ", ". ")) { resetTyping(); showPredictions(advanceBefore(b, 1, ". ")); inputDone(); return }
            }
        }
        // Space never changes a swiped word: it is a reading, not a typo (iPhone Hex).
        val afterSwipe = sameAnchor(swipeAnchor, b)
        clearSpaces()
        val w = word
        if (w != null && !symbols && !exactField && canEndWord() && !afterSwipe) {
            val old = w.token; val lang = w.decoder.model.language
            // Your text replacements first, whatever autocorrect is set to; they never offer an undo.
            val swap = w.textReplacement(b)
            if (swap != null) {
                val inserted = smartWord(swap.replacement) + " "
                if (replace(swap.original, inserted)) {
                    teachEnd(b, swap); resetTyping()
                    afterSpace(now, advanceBefore(b, swap.original.length, inserted))
                    if (feedback.marksTakeFixSpace) fixedAnchor = spaceAnchor
                    return
                }
            }
            if (autocorrectOn && correctingField && old.isNotEmpty() && wordBeforeCursorMatches(w, b)) {
                val speed = w.speed
                val fix = w.finish(' ', point, grid, ::smartWord) { orig, repl -> feedback.blocked(lang, orig, repl) }
                if (fix != null && replace(fix.original, fix.replacement + " ")) {
                    cancelChip()
                    feedback.recordHeightOutcome(missed = true)
                    undo = Undo(lang, fix.original, fix.replacement, speed)
                    if (expectedCaret >= 0) recordExpectedCaret(expectedCaret + fix.replacement.length + 1 - fix.original.length)
                    teachEnd(b, fix); w.reset()
                    afterSpace(now, advanceBefore(b, fix.original.length, fix.replacement + " "))
                    if (feedback.marksTakeFixSpace) fixedAnchor = spaceAnchor
                    if (feedback.keyboardTools) surface?.toolsChanged()
                    return
                }
            }
        }
        if (w != null) feedback.recordHeightOutcome(missed = false)
        teachEnd(b); learnKept(b)
        val ok = commitSeparator(" ")
        if (ok) afterSpace(now, advanceBefore(b, 0, " ")) else inputDone()
    }
    private fun afterSpace(now: Long, after: String) {
        if (undo == null) applyDeferredPackChanges(knownBefore = after)
        spaceAnchor = after; spaceAt = now
        showPredictions(after); inputDone()
    }

    /** A quote key's own character (' or ") as it goes in: Labs › Keyboard › Smart quotes makes it
     * ’ or ‘ and “ or ” by the text before the cursor; off, and in a password field or an email or
     * URL field, it is exactly the key's character. The keys' long-press alternates never come here:
     * they type what they show. */
    fun quote(value: Char) {
        if (searched(value.toString())) return
        if (!target.connected) return
        if (value == '"' && closeQuote(value)) return
        val b = before()
        val placed = if (smartQuotesHere()) SmartQuotes.typed(value, b.lastOrNull()) else value
        val w = word
        if (value == '\'' && w != null && w.token.isNotEmpty() && wordBeforeCursorMatches(w, b) &&
            canEndWord() && !w.startsWord(b + placed)) {
            keyIn(); edited(); kept.drop(); undo = null; clearSpaces()
            val str = placed.toString()
            val start = if (expectedCaret >= 0) expectedCaret else minOf(selStart, selEnd)
            recordExpectedCaret(if (start >= 0) start + str.length else -1)
            if (commitToTarget(str)) {
                w.apostrophe(str)
                teacher?.untapped()
                showSuggestions(w)
            } else resetTyping()
            inputDone()
            return
        }
        type(placed.toString())
    }

    fun type(value: String, reuseBefore: String? = null) {
        if (searched(value)) return
        if (!target.connected) return
        val deferred = if (word?.token.isNullOrEmpty() && !composing && telex.isEmpty && hangul.isEmpty)
            applyDeferredPackChanges() else BeforeRead(false, null)
        val fieldBefore = reuseBefore ?: if (deferred.read) deferred.text.orEmpty() else null
        keyIn()
        edited()
        // A mark or digit committed over a physical keyboard's word would replace it, as commitText does.
        // In an address bar "docs.com" and "docs1.com" are addresses, never dóc: a letter or digit straight
        // after the mark puts the word's keys back (see [addressPendingMark]); the mark alone no longer does,
        // or a search sentence's last word would end raw ("…dài.").
        val inAddressBar = exactField && value.length == 1 && layoutLanguage() == Spoken.Vietnamese
        val addressMark = inAddressBar && value[0] in ADDRESS_MARKS
        val continuesAddress = addressPendingMark != null && value.length == 1 && value[0].isLetterOrDigit()
        val pendingMark = addressPendingMark
        addressPendingMark = null
        endComposing()
        if (continuesAddress) pendingAddressRestore(pendingMark)
        else if (inAddressBar && value != " ") addressRun.sync(target, pendingMark?.toString().orEmpty())
        if (value == " ") { space(reuseBefore = fieldBefore); return }
        if (value == SmartQuotes.CLOSING_DOUBLE.toString() && closeQuote(SmartQuotes.CLOSING_DOUBLE)) return
        val b = SmartQuotes.decade(value, fieldBefore ?: before()) { old, new -> smartQuotesHere() && replace(old, new) } // "anni ‘" + "8"
        val mark = value.length == 1 && TypingWord.endsWord(value[0])
        // A clause-ending mark takes the space a picked suggestion, an autocorrection or a text replacement typed
        // ("Hello,", or "Hello, " with Space after punctuation); in a URL field, so does any mark that joins a word
        // ("github." and "github/", never "github /").
        val typedSpace = sameAnchor(pickedAnchor, b) || sameAnchor(fixedAnchor, b)
        if (value.length == 1 && SpaceRules.takesPickedSpace(value[0], exactField) && typedSpace && b.endsWith(" ")) {
            clearSpaces()
            // Labs › Keyboard › Space after punctuation: the space goes after the mark instead ("here, "), and a space
            // typed next is swallowed as one after a pick is.
            val moves = (feedback.marksKeepSpace || feedback.autoSpaceAfterPunctuation) &&
                SpaceRules.movesPickedSpace(value[0], exactField)
            val inserted = if (moves) "$value " else value
            if (replace(" ", inserted)) {
                resetTyping()
                val after = advanceBefore(b, 1, inserted)
                if (moves) pickedAnchor = after
                showPredictions(after); inputDone(); return
            }
        }
        // Anything that starts another word puts a held space in first; marks go against the word.
        val afterSwipe = sameAnchor(swipeAnchor, b)
        val text = if (value.any { it in SpaceRules.JOINERS || it.isWhitespace() }) b else takeHeldSpace(b)
        clearSpaces()
        val w = word
        if (mark && w != null && pad == null && !exactField && canEndWord() && !afterSwipe) {
            val swap = w.textReplacement(text)
            if (swap != null) {
                val inserted = smartWord(swap.replacement) + value
                if (replace(swap.original, inserted)) {
                    teachEnd(text, swap); resetTyping()
                    showPredictions(advanceBefore(text, swap.original.length, inserted)); inputDone(); return
                }
            }
            if (autocorrectOn && correctingField && w.token.isNotEmpty() && wordBeforeCursorMatches(w, text)) {
                val lang = w.decoder.model.language
                val speed = w.speed
                val fix = w.finish(value[0], commit = ::smartWord) { orig, repl -> feedback.blocked(lang, orig, repl) }
                if (fix != null && replace(fix.original, fix.replacement + value)) {
                    cancelChip()
                    feedback.recordHeightOutcome(missed = true)
                    val caretBase = if (expectedCaret >= 0) expectedCaret else selStart
                    teachEnd(text, fix)
                    w.reset()
                    undo = Undo(lang, fix.original, fix.replacement, speed, trailing = value)
                    if (caretBase >= 0) recordExpectedCaret(caretBase + fix.replacement.length + value.length - fix.original.length)
                    showPredictions(advanceBefore(text, fix.original.length, fix.replacement + value))
                    if (feedback.keyboardTools) surface?.toolsChanged()
                    inputDone()
                    return
                }
            }
        }
        // A mark, digit or Return ends the word as typed; a letter outside a word, or an emoji, is nothing to follow.
        if (value.length == 1 && !value[0].isLetter()) teachEnd(text) else adaptive?.forget()
        if (mark) learnKept(b)
        val ok = commitSeparator(value)
        if (inAddressBar) {
            when {
                !ok -> { addressRun.reset(); addressPendingMark = null }
                addressMark -> addressPendingMark = value[0]
                continuesAddress -> addressRun.reset()
                else -> addressRun.add(value, value)
            }
        }
        showPredictions(if (w != null && ok) advanceBefore(text, 0, value) else null)
        inputDone()
    }
    fun delete() {
        emojiQuery?.let { it.delete(); return }
        if (!target.connected) return
        if (composeHangul(null)) return
        if (composeTelex(null)) return
        addressPendingMark = null
        endComposing()
        keyIn(); kept.drop()
        // Hex's own Delete is the person removing text, so a field that then empties was cleared by them.
        tracker.keyboardRemoved()
        // A TYPE_NULL field's text can't be read back, and its editor takes no surrounding-text delete: a
        // delete is the key press itself, one per call, and a held key repeats the call as Gboard's does.
        if (keyEventEditor) {
            edited(); clearSpaces(); resetTyping(); adaptive?.forget(); showStrip(emptyList())
            target.sendKey(KeyEvent.KEYCODE_DEL)
            return
        }
        if (deleteSwiped()) return
        edited()
        val b = before()
        // Right after a pick held its space, delete takes that space back and deletes nothing.
        if (sameAnchor(heldAnchor, b)) { clearSpaces(); showStrip(emptyList()); return }
        clearSpaces()
        val last = undo
        undo = null
        if (last != null && revert(last)) {
            if (feedback.keyboardTools) surface?.toolsChanged()
            showStrip(listOf(Suggestion(last.original.substringAfterLast(' '), Suggestion.Kind.Typed))); return
        }
        val w = word
        val track = w != null && w.token.isNotEmpty() && !hasSelection() && wordBeforeCursorMatches(w, b)
        if (hasSelection()) { adaptive?.forget(); commitToTarget(""); resetTyping() }
        else {
            // Adaptive touch: a letter erased and retyped at the same place teaches where the first tap meant to go.
            teacher?.willDelete(b)
            // A whole character as people see it: 👍🏽, a flag or a family is one, as on Gboard.
            val cluster = if (track || secure) 1 else DeleteSlide.lastCharacter(b.takeLast(32))
            // Drop the letter before the editor does: an editor in Hex's own process reports the new
            // selection during the delete call, and that report must find the word already shorter.
            if (track) { w!!.pop(); if (expectedCaret >= 0) recordExpectedCaret(expectedCaret - 1) }
            if (!(if (cluster > 1) deleteBeforeTarget(cluster) else deleteBeforeTarget(1, codePoints = true))) {
                target.sendKey(KeyEvent.KEYCODE_DEL)
            }
            if (!track) resetTyping()
        }
        if (w != null && w.token.isNotEmpty()) showSuggestions(w) else showStrip(emptyList())
    }
    /** Text went in through the editor's own paste (the strip's Paste tool): the word in progress is not
     * what is before the cursor any more. */
    fun pasted() { edited(); adaptive?.forget(); resetTyping(); clearSpaces(); showStrip(emptyList()) }

    fun enter() {
        emojiQuery?.let { it.enter(); return }
        edited()
        addressPendingMark = null
        endComposing()
        val b = if (keyEventEditor) "" else before()
        // A text replacement that ends the text goes in before the line break or the editor's action;
        // teach adaptive touch before resetting the word in progress.
        val swap = word?.takeIf { !keyEventEditor && canEndWord() }?.textReplacement(b)
        val afterSwap = if (swap != null && replace(swap.original, smartWord(swap.replacement))) {
            teachEnd(b, swap)
            advanceBefore(b, swap.original.length, smartWord(swap.replacement))
        } else {
            if (!keyEventEditor) teachEnd(b)
            b
        }
        resetTyping(); clearSpaces(); applyDeferredPackChanges(knownBefore = afterSwap); showStrip(emptyList())
        val info = editor
        // Only a multi-line field takes "\n" as text; a one-line field without an action gets the Enter key (#2864).
        when (EnterPress.run(target, info?.inputType ?: (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE),
            info?.imeOptions ?: 0, info?.actionLabel, info?.actionId ?: 0)) {
            EnterPress.Action -> tracker.sent()
            EnterPress.LineBreak -> {
                if (commitToTarget("\n") && word != null) showPredictions(advanceBefore(afterSwap, 0, "\n"))
                inputDone()
            }
            EnterPress.Key -> if (!keyEventEditor) {
                showPredictions(if (word != null) advanceBefore(afterSwap, 0, "\n") else null); inputDone()
            }
        }
    }

    /** A space-bar slide starts moving the cursor: the word in progress stays as typed. A field whose text
     * isn't there to read, a password or a TYPE_NULL editor, steps with arrow keys instead. */
    fun cursorSlide(): CursorSlide {
        adaptive?.forget(); resetTyping(); clearSpaces(); showStrip(emptyList())
        return CursorSlide(target, minOf(selStart, selEnd), maxOf(selStart, selEnd),
            readable = !secure && !keyEventEditor)
    }

    /** A slide left from delete: null where it can't run (a password or TYPE_NULL field, a selection, no known
     * cursor). */
    fun deleteSlide(): DeleteSlide? {
        if (emojiQuery != null || secure || keyEventEditor || selStart < 0 || selStart != selEnd || !target.connected) return null
        adaptive?.forget(); resetTyping(); clearSpaces(); showStrip(emptyList())
        return DeleteSlide(target, selStart, target.before(2000).orEmpty())
    }
    /** Labs › Keyboard › Delete words when held: a held Delete takes the word before the cursor (what a delete slide
     * would select first). Returns the UTF-16 length removed, 0 with nothing before the cursor, or -1 where words
     * can't be read (the lab off, a password or TYPE_NULL field, a selection, no known cursor), so the held key
     * repeats letters as before. */
    fun deleteWord(): Int {
        if (emojiQuery != null || !feedback.deleteWords || secure || keyEventEditor || selStart < 0 || selStart != selEnd || !target.connected) return -1
        val before = target.before(2000) ?: return -1
        val length = DeleteSlide.wordLengths(before).firstOrNull() ?: return 0
        tracker.keyboardRemoved()
        edited(); adaptive?.forget(); resetTyping(); clearSpaces(); showStrip(emptyList())
        return if (deleteBeforeTarget(length)) length else -1
    }
    /** The delete slide lifted with words selected: they go. */
    fun deleteSelection() {
        if (emojiQuery != null || !target.connected) return
        tracker.keyboardRemoved()
        edited(); adaptive?.forget()
        commitToTarget(""); resetTyping(); showStrip(emptyList())
    }

    /** Dictation starts: the word in progress is left as typed. The signed dictation before still makes this
     * one stand alone, so its continuation is kept. The dictation before is judged now, before this one's text
     * reaches the field. */
    fun clearForDictation() {
        tracker.settle(); scheduleDictationCheck()
        offerUndo(null); adaptive?.forget(); resetTyping(); clearSpaces(); showStrip(emptyList())
    }

    /** The editor or the keyboard went away: forget the word, never carry it to the next field. */
    fun leave() {
        tracker.finish(); main?.removeCallbacks(checkDictation)
        adaptive?.forget(); adaptive?.save()
        shift.reset()
        edited(); resetTyping(); clearSpaces(); word = null; showStrip(emptyList())
    }

    /** Dictated text with only the separators missing at the cursor; mid-sentence its first word loses
     * the capital Whisper gave it ([SpokenText.continuing], [language] as dictated or "en" translated).
     * [signature] says a signature was appended (Labs › Signature): it joins the text at the cursor as
     * usual, with the signature on a line of its own. The next dictation starts on a new line below that
     * signature while the signed text is still right before the cursor, so it is never lowercased or
     * spaced onto the signature line. */
    fun insertDictation(text: String, language: String?, signature: Boolean = false, heard: String? = null,
                        learn: Boolean = false) {
        if (!target.connected) return
        endComposing()
        // Dictating straight after an address mark continues the address ("docs" + "." + "com" dictated is
        // "docs. com", never "dóc. com"): restore before the dictation's own spacing is read.
        consumePendingAddress(text)
        val before = if (secure) null else target.before(maxOf(64, continuation.reach))
        // The lab's anchors; off, the single character spacing has always read.
        val after = target.after(if (learn) DictationTracker.anchorLength else 1)
        val standalone = continuation.standalone(before)
        val result = shapedDictation(text, language, signature, before, after, standalone)
        // The dictation before is judged against the field as it is now, never the one this call is about to add.
        tracker.settle()
        if (result.isNotEmpty() && commitToTarget(result)) {
            adaptive?.forget()
            if (telexEnabled()) recordExpectedCaret(selStart)
            continuation.record(if (signature) result else null)
            if (!secure) offerUndo(Dictated(result, target.after(16).orEmpty(), standalone))
            val words = DictationText.words(result).size
            // A signed dictation carries a line Hex added, not just what was said: it is never tracked.
            if (learn && !signature && heard != null && !secure && wordField && !keyEventEditor && learnsTyping &&
                words in 1..DictationEdits.maxWords) tracker.inserted(heard, result, before, after)
            scheduleDictationCheck()
        }
    }

    /** [text] as [insertDictation] shapes it at [before] (continuing case, spacing, smart quotes). */
    private fun shapedDictation(text: String, language: String?, signature: Boolean, before: String?,
                                after: String?, standalone: Boolean): String {
        val joinable = !signature && !standalone
        val shaped = if (!joinable) text else {
            // The keyboard's own word list for that language, when loaded, knows far more ordinary words than
            // the speech side's short list: a word it has in lowercase and the books rarely capitalise
            // loses Whisper's capital; a name, or a word with a spelling of its own ("ChatGPT"), keeps it (iOS asks
            // UITextChecker the same).
            val model = models[if (language == "no") "nb" else language]?.model
            if (model == null) SpokenText.continuing(text, before, language)
            else SpokenText.continuing(text, before, language) {
                model.index(it) >= 0 && (model.capitals?.percent(it) ?: -1) < 50 && model.spellings?.of(it) == null
            }
        }
        // Spacing is decided on the straight quotes, as it always was, so a dictation's spacing is
        // unchanged: the same smart quotes as the keys and the strip then go in with their spacing.
        val spaced = dictationInsertion(shaped, before, after?.firstOrNull(), standalone)
        return if (smartQuotesHere()) SmartQuotes.text(spaced, before?.lastOrNull()) else spaced
    }

    /** AI clean-up's "Use original": the dictation just inserted (cleaned) goes back to [text] (the
     * original, already signed when [signature]), shaped exactly as it would have gone in, and Undo
     * dictation still removes it whole. The learned-fixes tracker is retargeted at the swapped text,
     * so the swap itself is never learned as a fix. False when the dictation is no longer undoable. */
    fun swapDictation(text: String, language: String?, signature: Boolean = false, heard: String? = null,
                      learn: Boolean = false): Boolean {
        val current = dictated ?: return false
        if (!undoable(current)) return false
        val fullBefore = target.before(current.text.length + maxOf(64, continuation.reach)) ?: return false
        if (!fullBefore.endsWith(current.text)) return false
        val prefix = fullBefore.dropLast(current.text.length)
        val result = shapedDictation(text, language, signature, prefix, target.after(1), current.standalone)
        if (result.isEmpty()) return false
        if (result != current.text && !replace(current.text, result)) return false
        if (telexEnabled()) recordExpectedCaret(selStart)
        continuation.record(if (signature) result else null)
        offerUndo(Dictated(result, current.after, current.standalone))
        if (learn && !signature && heard != null && !secure && wordField && !keyEventEditor && learnsTyping &&
            DictationText.words(result).size in 1..DictationEdits.maxWords) {
            tracker.retargeted(heard, result, prefix, target.after(DictationTracker.anchorLength))
            scheduleDictationCheck()
        }
        return true
    }

    /** Whether a dictation is still right before the cursor for [swapDictation] or Undo. */
    val canSwapDictation: Boolean get() = dictated?.let(::undoable) == true

    /** Keeps the tracker's clock while it follows a dictation or holds one for a redictation. */
    private fun scheduleDictationCheck() {
        main?.removeCallbacks(checkDictation)
        if (tracker.isTracking) main?.postDelayed(checkDictation, DictationTracker.checkInterval)
    }

    /** Whether the strip's Undo tool can revert the last autocorrection: it is still right before the
     * cursor with nothing selected. */
    val canUndoAutocorrection get() = undo?.let {
        !secure && target.connected && !hasSelection() && endsWith(it.committed)
    } == true

    /** The strip's Undo tool: the last autocorrection goes back to exactly what was typed, as Delete
     * right after it does, and what was typed shows as the literal chip. */
    fun undoAutocorrection() {
        if (!canUndoAutocorrection) { surface?.toolsChanged(); return }
        edited(); clearSpaces()
        val last = undo ?: return
        undo = null
        if (!revert(last)) { surface?.toolsChanged(); return }
        surface?.toolsChanged()
        showStrip(listOf(Suggestion(last.original.substringAfterLast(' '), Suggestion.Kind.Typed)))
    }
    /** Puts back what an autocorrection replaced, with its space or mark, if it is still right before the cursor. */
    private fun revert(last: Undo): Boolean {
        val b = before()
        if (!endsWith(last.committed) || !replace(last.committed, last.original)) return false
        // A no-learning field still takes the undo; only the rejection is not remembered for next time.
        if (learnsTyping) feedback.undo(last.language, last.original, last.replacement)
        // Adaptive touch: the word kept as typed over the fix teaches where its taps meant to go.
        teacher?.undone(last.original)
        // Looser fast taps: an undone correction of a fast word says its taps were read too loosely.
        tuner?.undone(last.original, last.replacement, last.speed)
        val typed = last.original.substringAfterLast(' ')
        val after = advanceBefore(b, last.committed.length, last.original)
        prefix = after.dropLast(typed.length).takeLast(40); word?.restored(typed, prefix)
        // Labs › Keyboard › Learn new words: kept only once the word ends unchanged ([learnKept]); one of two words a
        // missed space joined is not a word the person kept.
        kept.undone(last.original, typed, last.language, prefix, after)
        if (expectedCaret >= 0) recordExpectedCaret(expectedCaret + last.original.length - last.committed.length)
        return true
    }

    /** Undo dictation: the last dictation goes, if it is still right before the cursor with nothing selected. */
    fun undoDictation() {
        val d = dictated ?: return
        offerUndo(null)
        if (undoable(d) && replace(d.text, "")) {
            tracker.undone()
            resetTyping(); clearSpaces(); showPredictions(before())
        }
    }
    private fun undoable(d: Dictated): Boolean {
        if (secure || !target.connected || hasSelection() || !endsWith(d.text)) return false
        val after = target.after(d.after.length).orEmpty()
        return after.startsWith(d.after) || d.after.startsWith(after)
    }
    private fun offerUndo(next: Dictated?) {
        main?.removeCallbacks(dropDictation)
        val shown = dictated != null
        dictated = next
        if (next != null) main?.postDelayed(dropDictation, UNDO_MS)
        if (shown || next != null) surface?.undoDictation(next != null)
    }
    /** Any edit through the keys ends the Undo dictation offer, a signed dictation's effect on the next, and the
     * last key press's read of the text after the cursor. */
    private fun edited() {
        afterRead = false
        edits++
        if (dictated != null) offerUndo(null); continuation.clear(); forgetSwipe(); retries.forget()
    }

    // MARK: Swipe typing (Keyboard › Swipe typing; SwipeTyping.kt and KeyPlaneView)

    /** What a swipe here is read with: the layout's reader and the word before. */
    class SwipeContext(val reader: SwipeReader, val previous: String?)

    /** Whether a letter touch may become a swipe now: the setting on, on the letters page of a word field
     * (not a password, email address or number, where Hex reads no words), with its typing model loaded and not
     * English's list standing in for a language without one. */
    val swipes get() = emojiQuery == null && feedback.swipe && !secure && word?.standIn == false && !symbols && pad == null && target.connected
    /** Where [swipes] would be but English's list only stands in for the dictation language's words, or the layout has
     * no model yet: a swipe types nothing, as before, and the strip says so ([swipeUnavailable]). */
    val swipeUnreadable get() = emojiQuery == null && feedback.swipe && !secure && (word?.standIn == true || (wordField && literalLayout)) &&
        !symbols && pad == null && target.connected
    /** The layout has keys but no typing model yet (Русский): no word is read, so taps type as tapped. */
    private var literalLayout = false

    /** A letter touch became a swipe: its key no longer types. Null when it can't be one here. */
    fun beginSwipe(): SwipeContext? {
        if (!swipes) {
            if (swipeUnreadable && !toldSwipe) { toldSwipe = true; swipeUnavailable() }
            return null
        }
        val w = word ?: return null
        // A word delete took back stays remembered for this swipe; anything else ends the Undo dictation offer.
        if (dictated != null) offerUndo(null)
        continuation.clear(); cancelChip(); forgetSwipe(); adaptive?.forget()
        val reader = w.decoder.swipe.also {
            it.configure(feedback.swipeSensitivity, feedback.swipeLegacy)
            it.prepare(feedback.suggestSwearWords)
        }
        swiping = true
        showStrip(emptyList())
        val b = before()
        return SwipeContext(reader, TypingWord.previousWord(if (SwipeText.needsSpace(b)) "$b " else b).takeIf { it.isNotEmpty() })
    }

    /** The swipe under way reads as [readings] so far, best first: the strip shows the first, as it would go in. */
    fun swipePreview(readings: List<String>) {
        if (!swiping) return
        val b = before()
        val first = retries.reordered(readings, b).firstOrNull() ?: return
        showStrip(listOf(Suggestion(smartWord(swipeCased(first, swipeCapital(b, SwipeText.needsSpace(b)))),
            Suggestion.Kind.Word)))
    }

    /** The swipe ended: its best reading goes in (none when [readings] is empty, as for a cancelled swipe), after a
     * space unless the text before ends in one or in opening punctuation, with a capital from shift or the sentence,
     * and the strip offers the next three. The next tapped letter goes in after a space; a closing mark against it. */
    fun endSwipe(readings: List<String>) {
        if (!swiping) return
        swiping = false
        val w = word
        if (!target.connected || w == null || readings.isEmpty()) { showStrip(emptyList()); return }
        val b = before()
        val ordered = retries.typing(readings, b)
        val space = SwipeText.needsSpace(b)
        val capital = swipeCapital(b, space)
        val text = smartWord(swipeCased(ordered.first(), capital, b))
        val alternatives = swipeAlternatives(w, ordered, capital, b).map(::smartWord)
        val inserted = if (space) " $text" else text
        clearSpaces(); resetTyping()
        consumePendingAddress(inserted)
        // The anchor is read after a pending address restore, not from the pre-restore [b] above: the
        // restore rewrites the word before the mark ("dóc." → "docs."), so an anchor taken from [b] would
        // never match the text Delete and alternative picks check it against.
        val anchorBefore = before()
        if (!commitToTarget(inserted)) return
        swiped = Swiped(text, alternatives); takenBack = null
        swipeAnchor = advanceBefore(anchorBefore, 0, inserted)
        showStrip(alternatives.map { Suggestion(it, Suggestion.Kind.Word) }, feedback.swipeSuggestionCount)
        inputDone()
    }

    /** A swipe that read as nothing, was cancelled, or was a tap that slid: nothing goes in. */
    fun cancelSwipe() {
        if (!swiping) return
        swiping = false
        showStrip(emptyList())
    }

    /** Whether a swiped word starts with a capital: shift (one-shot, held, caps lock, or the field's own capital at
     * the cursor), or the capital the space the swipe adds brings to a sentence ("Hi." then a swipe types " There"). */
    private fun swipeCapital(before: String, space: Boolean): Boolean {
        if (shift.uppercase) return true
        if (!space || !feedback.autoCapitalize) return false
        val mask = (editor?.inputType ?: 0) and
            (InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        if (mask == 0) return false
        return mask != InputType.TYPE_TEXT_FLAG_CAP_SENTENCES || TypingWord.startsSentence("$before ")
    }

    /** A reading as it goes in: all capitals with caps lock, a capital first letter with [capital] unless it has
     * internal capitals ("iPhone", "ChatGPT"), else as the word list writes it mid-sentence. */
    private fun swipeCased(reading: String, capital: Boolean, beforeText: String = before()): String {
        if (shift.locked) return reading.uppercase(java.util.Locale.ROOT)
        val shown = word?.swiped(reading, TypingWord.previousWord(beforeText).takeIf { it.isNotEmpty() }) ?: reading
        return if (capital && shown.drop(1).none { it.isUpperCase() })
            shown.replaceFirstChar { it.uppercase(java.util.Locale.ROOT) }
        else shown
    }

    /** The strip's other readings after a swipe, cased as its word is; a reading that is one of your shortcuts shows
     * as its phrase (the swiped word's first), which space never puts in. */
    private fun swipeAlternatives(w: TypingWord, readings: List<String>, capital: Boolean, beforeText: String): List<String> {
        // Words in the strip caps what a swipe offers after the chosen word, in as many slots.
        val offered = feedback.swipeSuggestionCount
        val out = ArrayList<String>(offered)
        fun phrase(reading: String) = w.decoder.personal?.shortcut(
            if (capital) reading.replaceFirstChar { it.uppercase(java.util.Locale.ROOT) } else reading)
        phrase(readings.first())?.let(out::add)
        for (r in readings.drop(1)) {
            val item = phrase(r) ?: swipeCased(r, capital, beforeText)
            if (out.none { it == item }) out.add(item)
            if (out.size == offered) break
        }
        return out
    }

    /** The strip tapped right after a swipe: another reading takes the swiped word's place, or a word delete took
     * back goes in again. False when [text] isn't one of them. */
    private fun pickSwiped(text: String): Boolean {
        val back = takenBack
        if (back != null && back.first == text) {
            val b = before()
            if (!sameAnchor(back.second, b)) { forgetSwipe(); return false }
            consumePendingAddress(text)
            if (!commitToTarget(text)) { forgetSwipe(); return false }
            takenBack = null
            swiped = Swiped(text, emptyList()); swipeAnchor = advanceBefore(b, 0, text)
            showStrip(emptyList()); inputDone(); return true
        }
        val s = swiped ?: return false
        if (text !in s.alternatives) return false
        val b = before()
        if (!sameAnchor(swipeAnchor, b)) { forgetSwipe(); return false }
        consumePendingAddress(text)
        if (!replace(s.word, text)) { forgetSwipe(); return false }
        val alternatives = (listOf(s.word) + s.alternatives.filter { it != text }).take(3)
        swiped = Swiped(text, alternatives); swipeAnchor = advanceBefore(b, s.word.length, text)
        showStrip(alternatives.map { Suggestion(it, Suggestion.Kind.Word) })
        return true
    }

    /** Right after a swipe, delete takes back its whole word, as Gboard's does: the space before it stays, the strip
     * offers the word again, and the next swipe there types its next reading. */
    private fun deleteSwiped(): Boolean {
        val s = swiped ?: return false
        val b = before()
        if (!SwipeText.takesBack(b, swipeAnchor, s.word, feedback.swipeDeleteLetters) || !replace(s.word, "")) return false
        adaptive?.forget()
        if (dictated != null) offerUndo(null)
        continuation.clear(); clearSpaces(); resetTyping()
        val left = advanceBefore(b, s.word.length, "")
        swiped = null
        retries.tookBack(s.word, left)
        takenBack = s.word to left
        showStrip(listOf(Suggestion(s.word, Suggestion.Kind.Word)))
        refreshCaps()
        return true
    }
}
