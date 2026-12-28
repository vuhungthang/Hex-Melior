package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import android.text.InputType
import android.view.inputmethod.EditorInfo
import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.speech.typingLayout
import ly.anoma.hex.typing.KeyGrid
import ly.anoma.hex.typing.KeyPoint
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/** Hex Melior's Tiếng Việt typing layout in the keyboard engine: Telex composed in the field like 한국어's
 * jamo, finished by space, a mark, Enter, a cursor move, a selection, paste, dictation or a field change;
 * password, URL and email fields literal; no English suggestions, autocorrect or swipes; English unchanged. */
class VietnameseTypingTest {

    @Test fun vietnameseIsAKeyboardLayoutChosenLikeTheOthers() {
        assertTrue(Spoken.Vietnamese in Spoken.available())
        assertEquals(Spoken.Vietnamese, Spoken.matching("vi"))
        assertEquals("vi", Spoken.Vietnamese.layoutCode)
        assertEquals("Tiếng Việt", Spoken.Vietnamese.label)
        assertFalse(Spoken.Vietnamese.hasModel)
        // No typing model: typingLayout stays null, so no English words are ever suggested or corrected.
        assertNull(typingLayout(null, DictationLanguage.Vietnamese))
        // QWERTY, like English's keys.
        val page = KeyboardPage(Spoken.Vietnamese, symbols = false, more = false, shifted = false, locked = false,
            enter = EnterKey(null, 0), kind = FieldKind.Text)
        assertEquals(listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"), page.lines)
        // Automatic follows a Vietnamese keyboard, and the pinned choice persists as its code.
        assertEquals(DictationLanguage.Vietnamese, DictationLanguage.automatic(Spoken.Vietnamese, listOf("en")))
        val prefs = TypingPreferences(MemoryPrefs())
        prefs.layout = Spoken.Vietnamese
        assertEquals(Spoken.Vietnamese, prefs.layout)
        assertEquals(Spoken.Vietnamese, prefs.pinnedLayout)
    }

    /** Editors report the caret and the composing span late, merged, and also when only the span changed. However
     * late, a sentence reads the same: a report from before a space must not split the next word (Em ddã). */
    @Test fun lateCaretAndSpanReportsNeverSplitAWord() {
        val lines = listOf("Em ddax guiwr file qua Google Drive cho anh rooif aj.", "Hoom nay tooi khoong ddi hocj",
            "Toois nay minhf awn gif, banj muoons awn phowr khoong?", "a ddaay", "anh ddii< hocjj< baif", "xin chaof< banj<n")
        val wrong = sortedSetOf<String>()
        for (line in lines) {
            var expected = ""
            for (seed in 0..400) {
                val random = java.util.Random(seed.toLong())
                val h = Harness()
                val editor = h.editor
                fun state() = listOf(editor.selStart, editor.selEnd, editor.composingStart, editor.composingEnd)
                val reports = ArrayDeque<List<Int>>()
                var last = state()
                editor.onState = { reports.addLast(state()) }
                for (c in line) {
                    when {
                        c == ' ' -> h.engine.space()
                        c == '<' -> h.engine.delete()
                        c.isLetter() -> h.type(c.toString())
                        else -> h.engine.type(c.toString())
                    }
                    // Seed 0 reports everything at once; the others leave up to five reports waiting, or up to twelve.
                    val waiting = if (seed == 0) 0 else random.nextInt(if (seed % 2 == 0) 13 else 6)
                    while (reports.size > waiting) {
                        var now = reports.removeFirst()
                        while (reports.size > waiting && random.nextInt(3) == 0) now = reports.removeFirst()
                        if (now == last) continue
                        h.engine.updateSelection(last[0], last[1], now[0], now[1], now[2], now[3])
                        last = now
                    }
                }
                h.engine.space()
                val got = editor.text.toString()
                if (seed == 0) expected = got else if (got != expected) wrong += "$expected=> $got"
            }
        }
        assertEquals(emptySet<String>(), wrong)
    }

    @Test fun aTapIntoTheSameWordEarlierIsStillAMove() {
        val h = Harness()
        h.type("ddax"); h.engine.space(); h.type("ddax")
        h.engine.updateSelection(0, 0, 5, 5, 3, 5)
        h.moveCursor(2)
        h.type("d")
        assertEquals("đãd đã", h.editor.text.toString())
        val unreported = Harness()
        unreported.type("ddax"); unreported.engine.space(); unreported.type("ddax")
        unreported.moveCursor(2)
        unreported.type("d")
        assertEquals("đãd đã", unreported.editor.text.toString())
    }

    @Test fun aLateReportKeepsAShiftTappedSince() {
        val h = Harness()
        h.type("qua"); h.engine.space()
        h.engine.shiftDown(); h.engine.shiftUp()
        assertTrue(h.engine.uppercase)
        h.engine.updateSelection(0, 0, 3, 3, 0, 3)
        h.engine.updateSelection(3, 3, 4, 4, -1, -1)
        assertTrue(h.engine.uppercase)
        // A real move decides capitals afresh.
        h.moveCursor(1)
        assertFalse(h.engine.uppercase)
    }

    @Test fun anyEditAfterATappedShiftBringsAutomaticCapitalsBack() {
        val edits = mapOf<String, (Harness) -> Unit>(
            "dictation" to { h -> h.engine.insertDictation("I went home.", "en") },
            "delete a mark" to { h -> h.engine.type("a"); h.flush(); h.engine.shiftDown(); h.engine.shiftUp(); h.engine.delete() },
            "delete in a word" to { h -> h.type("d"); h.flush(); h.engine.shiftDown(); h.engine.shiftUp(); h.engine.delete() },
            "enter" to { h -> h.engine.enter() },
            "dictation taken back" to { h ->
                h.engine.insertDictation("home", "en"); h.flush()
                while (h.editor.text.length > 7) h.engine.delete()
            },
        )
        for ((name, edit) in edits) {
            val h = Harness(fieldType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE)
            h.editor.sentenceCaps = true
            h.type("Hello"); h.engine.type("."); h.spaceKey(); h.flush()
            assertTrue(name, h.engine.uppercase)
            h.engine.shiftDown(); h.engine.shiftUp()
            assertFalse(name, h.engine.uppercase)
            edit(h); h.flush()
            assertEquals("$name: ${h.editor.text}", h.editor.capsMode(1) != 0, h.engine.uppercase)
            assertTrue("$name: ${h.editor.text}", h.engine.uppercase)
        }
    }

    @Test fun telexComposesInTheFieldAndSpaceFinishesIt() {
        val h = Harness()
        h.type("tieengs")
        assertEquals("tiếng", h.editor.text.toString())
        assertTrue(h.editor.composingStart >= 0)
        assertTrue(h.surface.last.all { it == null })
        assertFalse(h.engine.swipes)
        assertTrue(h.engine.swipeUnreadable)
        assertFalse(h.engine.hardwareTyping)
        assertNull(h.engine.beginSwipe())
        h.engine.space()
        assertEquals("tiếng ", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
    }

    @Test fun telexCompositionSurvivesLanguagePackInvalidation() {
        val h = Harness()
        h.type("tieengs")
        assertEquals("tiếng", h.editor.text.toString())
        assertTrue(h.editor.composingStart >= 0)
        // A pack install/removal in another language must not finish or reset this Telex syllable.
        h.engine.languagePacksChanged()
        assertEquals("tiếng", h.editor.text.toString())
        assertTrue("Telex composing region was interrupted", h.editor.composingStart >= 0)
        h.type("a")
        assertTrue("Telex composing may continue after invalidation", h.editor.composingStart >= 0)
        assertTrue(h.editor.text.isNotEmpty())
        h.engine.space()
        assertEquals(-1, h.editor.composingStart)
        assertTrue(h.editor.text.isNotEmpty())
    }

    @Test fun backspaceRemovesOneVisibleCharacterAndTypingContinues() {
        val h = Harness()
        h.type("tieesng")
        assertEquals("tiếng", h.editor.text.toString())
        h.engine.delete()
        assertEquals("tiến", h.editor.text.toString())
        h.type("g")
        assertEquals("tiếng", h.editor.text.toString())
        h.engine.space()
        h.engine.delete()
        assertEquals("tiếng", h.editor.text.toString())
    }

    @Test fun aMarkEnterDictationStartAndPasteFinishTheSyllable() {
        val h = Harness()
        h.type("tieengs")
        h.engine.type(".")
        assertEquals("tiếng.", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        h.type("hoaf")
        h.engine.enter()
        assertEquals("tiếng.hòa", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        h.type("muaf")
        h.engine.clearForDictation()
        assertEquals("tiếng.hòamùa", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        h.type("toans")
        h.engine.pasted()
        assertEquals("tiếng.hòamùa" + "toán", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
    }

    @Test fun anEmojiPickFinishesTheSyllable() {
        val h = Harness()
        h.type("hoaf")
        h.engine.typeIntoField("😀")
        assertEquals("hòa😀", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
    }

    @Test fun movingToAnIdenticalSyllableBeforeOrAfterKeepsBothNeighbours() {
        for ((keys, shown) in listOf("hoaf" to "hòa", "a" to "a")) {
            val earlier = Harness(initial = "$shown ")
            earlier.type(keys)
            earlier.moveCursor(shown.length)
            earlier.type("n")
            assertEquals("${shown}n $shown", earlier.editor.text.toString())

            val later = Harness(initial = " $shown", cursor = 0)
            later.type(keys)
            later.moveCursor(later.editor.text.length)
            later.type("n")
            assertEquals("$shown ${shown}n", later.editor.text.toString())
        }
    }

    @Test fun movingInsideTheRunWinsEvenAtAPreviouslyReportedCaret() {
        val prefix = "đi học ".repeat(500)
        for (immediate in listOf(true, false)) {
            val h = Harness(initial = prefix, immediateEcho = immediate)
            h.type("tieeng")
            h.moveCursor(prefix.length + 2)
            h.type("s")
            assertEquals(prefix + "tisêng", h.editor.text.toString())
        }
    }

    @Test fun literalFieldsHideQuickSwitchAndIgnoreUnavailableSuggestions() {
        for (variation in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)) {
            val h = Harness(fieldType = InputType.TYPE_CLASS_TEXT or variation)
            h.type("abc")
            h.engine.pickSuggestion("example")
            h.engine.type(".")
            assertEquals("abc.", h.editor.text.toString())
            assertEquals(0, h.editor.reads)
            assertFalse(h.surface.page.quickSwitch)
            assertFalse(h.surface.page.copy(language = Spoken.English).quickSwitch)
        }
    }

    @Test fun aNameFieldWithoutATextClassTakesVietnamese() {
        val h = Harness(fieldType = 0x2060, immediateEcho = true)
        h.type("chaof"); h.spaceKey()
        assertEquals("chào", h.editor.text.toString().trim().lowercase())
        assertTrue(h.surface.page.quickSwitch)
    }

    private fun addressBar(keys: String): Harness {
        val h = Harness(fieldType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, immediateEcho = true)
        for (c in keys) when {
            c == ' ' -> h.spaceKey()
            c.isLetter() -> h.type(c.toString())
            c in "/." -> { h.engine.type(c.toString()); h.flush() }
            // As on the phone: ?123, the key, ABC.
            else -> { h.engine.mode(); h.engine.type(c.toString()); h.flush(); if (h.surface.page.symbols) h.engine.mode() }
        }
        return h
    }

    @Test fun anAddressBarTakesVietnameseSearches() {
        val h = addressBar("xin chaof cacs banj ")
        assertEquals("xin chào các bạn ", h.editor.text.toString())
        assertTrue(h.surface.page.quickSwitch)
        assertEquals("docs.google.com quán phở ", addressBar("docs.google.com quans phowr ").editor.text.toString())
        // Letters put into the middle or at the end of an address stay literal.
        val middle = addressBar("docs.google.com")
        middle.moveCursor(2); middle.type("aa")
        assertEquals("doaacs.google.com", middle.editor.text.toString())
        // The editor closed the composing span itself before the mark.
        val closed = addressBar("docs")
        closed.editor.finishComposing()
        closed.engine.updateSelection(3, 3, 3, 3, 0, 3)
        closed.engine.updateSelection(3, 3, 3, 3, -1, -1)
        closed.engine.type("."); closed.type("com")
        assertEquals("docs.com", closed.editor.text.toString())
        // Digits and hyphens join Vietnamese words too; only an address mark brings the keys back.
        for ((keys, text) in listOf("nawm2024 " to "năm2024 ", "hocj-truwcj tuyeens " to "học-trực tuyến ",
            "hocj_sinh " to "học_sinh ", "covid19 owr " to "covid19 ở ", "quans docs1.com " to "quán docs1.com "))
            assertEquals(text, addressBar(keys).editor.text.toString())
        // A digit deleted and typed again keeps the word's keys once an address continues past the mark;
        // the mark alone no longer rewrites it (a search sentence ends the same way).
        val again = addressBar("docs1")
        again.engine.delete(); again.flush(); again.engine.type("2"); again.flush(); again.engine.type("."); again.flush()
        assertEquals("dóc2.", again.editor.text.toString())
        again.type("com")
        assertEquals("docs2.com", again.editor.text.toString())
        // The same word elsewhere is never rewritten.
        val twice = addressBar("docs docs")
        twice.moveCursor(3); twice.engine.type(".")
        assertEquals("dóc. dóc", twice.editor.text.toString())
        // Deleting inside a word and typing on still composes.
        val fixed = addressBar("hocj")
        fixed.engine.delete(); fixed.flush(); fixed.type("cj"); fixed.spaceKey()
        assertEquals("học ", fixed.editor.text.toString())
    }

    @Test fun anAddressBarSearchSentenceKeepsItsLastWordBeforeThePeriod() {
        // The emulator defect: "…một đoạn dài." in Chrome's address bar ended "daif." — the mark rewrote
        // the composing word to its keys. A following letter still makes it an address; the mark alone,
        // like a space after it, leaves the converted word standing.
        val h = Harness(fieldType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, immediateEcho = true)
        fun word(keys: String) { h.type(keys); h.spaceKey() }
        word("Tieengs"); word("Vieejt"); word("raast")
        h.type("hay"); h.engine.type(","); h.flush(); h.spaceKey()
        word("tooi"); word("ddang"); word("gox"); word("thuwr"); word("mootj"); word("ddoanj")
        h.type("daif"); h.engine.type("."); h.flush()
        assertEquals("Tiếng Việt rất hay, tôi đang gõ thử một đoạn dài.", h.editor.text.toString())
        // Real domains typed the same way still go back to their keys once letters follow the mark.
        assertEquals("google.com", addressBar("google.com ").editor.text.toString().trim())
        assertEquals("example.org", addressBar("example.org ").editor.text.toString().trim())
        assertEquals("docs.com", addressBar("docs.com ").editor.text.toString().trim())
    }

    @Test fun dictationSwipeAndPicksAfterAnAddressMarkRestoreItsKeys() {
        // The examiner repro: dictating straight after the mark is an address continuation too, not a
        // typed letter, so the deferred restore must fire here as it does for letter()/type().
        val dictated = addressBar("docs.")
        dictated.engine.insertDictation("com", "en"); dictated.flush()
        assertEquals("docs. com", dictated.editor.text.toString())
        // A pick straight after the mark inserts nothing (the strip never offers a word there:
        // TypingWord.startsWord is false after "."), so it must not consume the pending restore either —
        // the next typed letter still puts the keys back. A pick that does insert consumes it in
        // pickSuggestion/pickSwiped before committing, like dictation and swipes.
        val picked = Harness(layoutInit = Spoken.Vietnamese, realDecoder = true,
            fieldType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, immediateEcho = true)
        picked.type("docs"); picked.engine.type("."); picked.flush()
        picked.layout = Spoken.English; picked.engine.configureTyping(); picked.flush()
        picked.engine.pickSuggestion("com"); picked.flush()
        assertEquals("dóc.", picked.editor.text.toString())
        picked.type("x")
        assertEquals("docs.x", picked.editor.text.toString())
        // A swipe ending there likewise, with the space its insertion adds read past.
        val swiped = Harness(layoutInit = Spoken.Vietnamese, realDecoder = true,
            fieldType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, immediateEcho = true)
        swiped.type("docs"); swiped.engine.type("."); swiped.flush()
        assertEquals("dóc.", swiped.editor.text.toString())
        swiped.layout = Spoken.English; swiped.typing = "en"; swiped.engine.configureTyping(); swiped.flush()
        assertNotNull(swiped.engine.beginSwipe())
        swiped.engine.endSwipe(listOf("com")); swiped.flush()
        assertEquals("docs. com", swiped.editor.text.toString())
        // Delete takes the swiped word back whole: its anchor must be the post-restore text
        // ("docs. com"), not the pre-restore "dóc. com" it was computed from at Round 1. The
        // separator space the swipe added stays, as every take-back leaves it ("Hello ").
        swiped.engine.delete(); swiped.flush()
        assertEquals("docs. ", swiped.editor.text.toString())
    }

    @Test fun commonAddressesStayAsTyped() {
        val wrong = listOf("facebook.com", "www.google.com", "youtube.com", "reddit.com", "amazon.com", "github.com",
            "vnexpress.net", "tuoitre.vn", "shopee.vn", "tiki.vn", "zalo.me", "wikipedia.org", "openai.com", "claude.ai",
            "x.com", "twitter.com", "netflix.com", "stackoverflow.com", "news.ycombinator.com", "https://docs.google.com/",
            "dantri.com.vn", "messenger.com", "whatsapp.com", "speedtest.net", "voz.vn", "tinhte.vn", "lazada.vn", "gmail.com",
            "maps.google.com", "play.google.com/store/apps", "as.com", "bbc.co.uk/news", "localhost:8080", "ddos.vn",
            "docs1.com", "how-to.net", "maps2.vn", "my_docs.com", "web3.foundation", "as-is.org")
            .mapNotNull { a -> addressBar("$a ").editor.text.toString().trim().takeIf { it != a }?.let { "$a => $it" } }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun englishUrlPickStillJoinsTheNextPeriod() {
        val h = Harness(layoutInit = Spoken.English, typingInit = "en", realDecoder = true,
            fieldType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        h.type("ex")
        h.engine.pickSuggestion("example")
        h.engine.type(".")
        assertEquals("example.", h.editor.text.toString())
    }

    @Test fun movingTheCursorEndsTheWordAndLeavesTheTextAlone() {
        val h = Harness()
        h.type("tieengs")
        h.moveCursor(2)
        assertEquals("tiếng", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        // Typing inside the existing text inserts there and changes nothing around it.
        h.type("x")
        assertEquals("tixếng", h.editor.text.toString())
        // A selection is taken away by Delete whole, not by Telex letters.
        h.select(1, 3)
        h.engine.delete()
        assertEquals("tếng", h.editor.text.toString())
    }

    @Test fun typingBeforeExistingTextNeverChangesIt() {
        val h = Harness(initial = "AB", cursor = 0)
        h.type("hoaf")
        assertEquals("hòaAB", h.editor.text.toString())
        h.engine.space()
        assertEquals("hòa AB", h.editor.text.toString())
    }

    @Test fun passwordAndEmailFieldsTypeLiterally() {
        for (variation in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)) {
            val h = Harness(fieldType = InputType.TYPE_CLASS_TEXT or variation)
            h.type("tieengs")
            assertEquals(variation.toString(), "tieengs", h.editor.text.toString())
            assertTrue(h.editor.composed.isEmpty())
            assertEquals(0, h.editor.reads)
        }
    }

    @Test fun aFieldThatIgnoresComposingOrReportsLateLosesNothing() {
        // The field takes no composing text: every key goes in literally instead.
        val refused = Harness(editor = ComposingEditor(composingSupported = false))
        refused.type("test")
        assertEquals("test", refused.editor.text.toString())

        // The field never reports its cursor (initial selection -1, no updates): composing still tracks.
        val late = Harness(unknownCursor = true)
        late.type("tieengs")
        assertEquals("tiếng", late.editor.text.toString())
        assertEquals(listOf("t", "ti", "tie", "tiê", "tiên", "tiêng", "tiếng"), late.editor.composed)
        late.engine.space()
        assertEquals("tiếng ", late.editor.text.toString())
    }

    @Test fun aStopCodaWordGoesBackToAsTypedAtItsEnd() {
        val h = Harness()
        h.type("deep")
        assertEquals("dêp", h.editor.text.toString())
        h.engine.space()
        assertEquals("deep ", h.editor.text.toString())
        h.type("teh")
        h.engine.space()
        assertEquals("deep teh ", h.editor.text.toString())
    }

    @Test fun deleteMovesTheToneAndEmptyingARunEndsComposing() {
        val h = Harness()
        h.type("hoaf")
        h.engine.delete()
        assertEquals("hò", h.editor.text.toString())
        h.type("n")
        assertEquals("hòn", h.editor.text.toString())
        val a = Harness()
        a.type("aas")
        assertEquals("ấ", a.editor.text.toString())
        a.engine.delete()
        assertEquals("", a.editor.text.toString())
        assertEquals(-1, a.editor.composingStart)
    }

    @Test fun typingAfterExistingTextLeavesItUntouched() {
        val h = Harness(initial = "tiếng Việt", cursor = 6)
        h.type("hoaf")
        assertEquals("tiếng hòaViệt", h.editor.text.toString())
    }

    @Test fun leadingTheKeyboardLeavesNoStaleComposingText() {
        val h = Harness()
        h.type("hoaf")
        h.engine.leave()
        assertEquals("hòa", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        h.engine.startInput(h.info(), keepState = false)
        h.type("n")
        assertEquals("hòan", h.editor.text.toString())
    }

    @Test fun quickSwitchPersistsAndAutomaticSpeechFollowsIt() {
        val storage = MemoryPrefs()
        val prefs = TypingPreferences(storage)
        prefs.chooseTyping(Spoken.Vietnamese)
        assertEquals(Spoken.Vietnamese, TypingPreferences(storage).pinnedLayout)
        assertNull(prefs.layout)
        assertEquals(DictationLanguage.Vietnamese, DictationLanguage.automatic(prefs.pinnedLayout, listOf("en")))
        prefs.layout = Spoken.Vietnamese
        prefs.chooseTyping(Spoken.English)
        assertEquals(Spoken.English, prefs.pinnedLayout)
        assertEquals(DictationLanguage.English, DictationLanguage.automatic(prefs.pinnedLayout, listOf("vi")))
        prefs.layout = Spoken.German
        assertEquals(Spoken.German, prefs.pinnedLayout)
        prefs.layout = null
        assertNull(prefs.pinnedLayout)
    }

    @Test fun delayedSeparatorEchoDoesNotSplitTheNextSyllable() {
        for (separator in listOf(" ", ",")) {
            val h = Harness()
            h.type("ba")
            if (separator == " ") h.spaceKey() else h.engine.type(separator)
            h.type("a")
            h.engine.updateSelection(0, 0, 2, 2)
            h.engine.updateSelection(2, 2, 3, 3)
            h.type("sn")
            assertEquals("ba${separator}án", h.editor.text.toString())
        }
    }

    @Test fun quickSwitchKeepsQwertyPressesAndUpgradesKeepTheirLayout() {
        val page = KeyboardPage(Spoken.English, false, false, false, false, EnterKey(null, 0))
        assertTrue(page.quickSwitch)
        assertTrue(page.copy(language = Spoken.Vietnamese).reusesRows(page))
        assertFalse(page.copy(language = Spoken.German).reusesRows(page))
        val store = MemoryPrefs()
        val prefs = TypingPreferences(store)
        assertEquals(Spoken.Vietnamese, prefs.typingLayoutFor(DictationLanguage.matching("vi")?.layout))
        prefs.layout = Spoken.English
        assertEquals(Spoken.English, prefs.typingLayoutFor(Spoken.Vietnamese))
        prefs.layout = Spoken.Vietnamese
        assertEquals(Spoken.Vietnamese, prefs.typingLayoutFor(Spoken.English))
        store.edit().putString("layout", "unknown").putString("typingOnly", "unknown").apply()
        assertEquals(Spoken.English, prefs.typingLayoutFor(DictationLanguage.matching("unknown")?.layout))
    }

    @Test fun switchingTypingAloneEnablesTelexAndRestoresEnglishCorrection() {
        val h = Harness(realDecoder = true)
        h.type("tieengs"); h.spaceKey()
        h.layout = Spoken.English; h.typing = "en"; h.engine.configureTyping()
        h.type("teh"); h.spaceKey()
        assertEquals("tiếng the ", h.editor.text.toString())
    }

    @Test fun delayedCoalescedAndReplayedCaretsKeepTheActiveSyllable() {
        for (step in listOf(1, 3)) {
            val h = Harness()
            var previous = 0
            for ((i, key) in "tieeng".withIndex()) {
                val late = h.editor.cursor
                h.type(key.toString())
                if (i % step == 0) {
                    h.engine.updateSelection(previous, previous, late, late)
                    previous = late
                }
            }
            h.flush()
            h.engine.updateSelection(1, 1, 2, 2)
            h.engine.updateSelection(5, 5, 3, 3)
            h.type("s")
            assertEquals("tiếng", h.editor.text.toString())
        }
    }

    @Test fun synchronousEchoAndEditorFinishingItsOwnRegion() {
        val h = Harness()
        h.editor.synchronous = true
        h.type("tiee")
        h.engine.updateSelection(3, 3, 3, 3, 0, 3)
        h.editor.finishComposing()
        h.engine.updateSelection(3, 3, 3, 3, -1, -1)
        h.type("ngs"); h.spaceKey()
        assertEquals("tiếng ", h.editor.text.toString())
    }

    @Test fun droppedIntermediateCompositionsAndStaleReadsDoNotDuplicateLetters() {
        val h = Harness()
        h.editor.drop = setOf("ti", "tiê", "tiêng")
        h.editor.unreliable = true
        h.type("tieengs"); h.spaceKey()
        assertEquals("tiếng ", h.editor.text.toString())
    }

    @Test fun rolloverAndDeletionAfterClearedTone() {
        val h = Harness()
        h.type("asz"); h.engine.delete(); h.type("ng"); h.spaceKey()
        h.type("hoafz"); h.engine.delete(); h.spaceKey()
        h.type("tieesng"); h.engine.delete(); h.engine.delete(); h.spaceKey()
        h.type("tieensg")
        assertEquals("ng ho tiế tiếng", h.editor.text.toString())
    }

    @Test fun noEnglishCorrectionOrDoubleSpacePeriodWithDelayedEchoes() {
        val h = Harness()
        h.type("teh"); h.spaceKey(); h.spaceKey(); h.flush()
        assertEquals("teh  ", h.editor.text.toString())
    }

    @Test fun delayedDictationCaretDoesNotInterruptTelex() {
        val h = Harness()
        h.engine.insertDictation("đi học", "vi")
        h.spaceKey(); h.type("tie")
        h.engine.updateSelection(0, 0, 6, 6)
        h.type("engs"); h.spaceKey()
        assertEquals("đi học tiếng ", h.editor.text.toString())
    }

    @Test fun sentenceWithImmediateSelectionEchoes() {
        val h = Harness(immediateEcho = true)
        h.sentence()
        assertEquals("Hôm nay tôi không đi học, chúng ta đi uống cà phê nhé.", h.editor.text.toString())
    }

    @Test fun sentenceWithLateSelectionEchoes() {
        val h = Harness()
        h.sentence(flushAtEnds = true)
        assertEquals("Hôm nay tôi không đi học, chúng ta đi uống cà phê nhé.", h.editor.text.toString())
    }

    @Test fun aRestoredWordSurvivesACoalescedEchoMidNextWord() {
        // deep restores to deep (one longer than dêp) at its space; the editor says nothing until after
        // ho of the next word. The restored caret must be recorded, or that echo cuts hòa in two.
        val h = Harness()
        h.type("deep")
        h.spaceKey()
        assertEquals("deep ", h.editor.text.toString())
        h.type("ho")
        h.flush()
        h.type("af")
        h.spaceKey()
        assertEquals("deep hòa ", h.editor.text.toString())
    }

    @Test fun afterAMidWordSwitchTelexStartsFreshAtTheNextKey() {
        // Item 9 withdrawn: no literal block. The letters already typed never change; the next keys are a
        // fresh Telex run after them, nothing lost or doubled.
        val h = Harness(layoutInit = Spoken.English, typingInit = "en", realDecoder = true)
        h.type("tie")
        h.layout = Spoken.Vietnamese; h.typing = null
        h.engine.configureTyping()
        h.type("engs")
        assertEquals("tieéng", h.editor.text.toString())
        h.engine.space()
        assertEquals("tieéng ", h.editor.text.toString())
        h.type("hoaf")
        assertEquals("tieéng hòa", h.editor.text.toString())
    }

    @Test fun aDoubleConfigureAfterASwitchChangesNothingExtra() {
        // The real menu configures twice (the pin move's configureTyping, then closeMenu's on the next
        // showing): the same fresh start, prefix intact, nothing lost or doubled.
        val h = Harness(layoutInit = Spoken.English, typingInit = "en", realDecoder = true)
        h.type("tie")
        h.layout = Spoken.Vietnamese; h.typing = null
        h.engine.configureTyping()
        h.engine.configureTyping()
        h.type("engs")
        assertEquals("tieéng", h.editor.text.toString())
    }

    @Test fun deleteAfterASwitchLeavesTheLettersBeforeTheCursor() {
        val h = Harness(layoutInit = Spoken.English, typingInit = "en", realDecoder = true)
        h.type("tie")
        h.layout = Spoken.Vietnamese; h.typing = null
        h.engine.configureTyping()
        h.engine.delete()
        assertEquals("ti", h.editor.text.toString())
        h.type("engs")
        assertEquals("tiéng", h.editor.text.toString())
    }

    @Test fun aSwitchWithLateEchoesKeepsEveryLetter() {
        val h = Harness(layoutInit = Spoken.English, typingInit = "en", realDecoder = true, immediateEcho = true)
        h.type("tie")
        h.layout = Spoken.Vietnamese; h.typing = null
        h.engine.configureTyping()
        h.type("engs")
        assertEquals("tieéng", h.editor.text.toString())
        h.flush()
        assertEquals("tieéng", h.editor.text.toString())
    }

    /** A word typed in English, switched to Tiếng Việt mid-word, then "ngs" typed as a fresh Telex run
     * (consonants only, so it reads as typed: "tiengs"); [ending] then ends that word some other way. */
    private fun switchedHarness(ending: (Harness) -> Unit): Harness {
        val h = Harness(layoutInit = Spoken.English, typingInit = "en", realDecoder = true)
        h.type("tie")
        h.layout = Spoken.Vietnamese; h.typing = null
        h.engine.configureTyping()
        h.type("ngs")
        assertEquals("tiengs", h.editor.text.toString())
        ending(h)
        h.type("hoaf")
        return h
    }

    @Test fun pasteEndsASwitchedWord() {
        val h = switchedHarness { it.engine.pasted() }
        assertEquals("tiengshòa", h.editor.text.toString())
    }

    @Test fun dictationEndsASwitchedWord() {
        val h = switchedHarness { it.engine.clearForDictation() }
        assertEquals("tiengshòa", h.editor.text.toString())
    }

    @Test fun aCursorMoveFromTheAppEndsASwitchedWord() {
        val h = switchedHarness { it.moveCursor(0); it.moveCursor(6) }
        assertEquals("tiengshòa", h.editor.text.toString())
    }

    @Test fun aCursorSlideEndsASwitchedWord() {
        val h = switchedHarness { it.engine.cursorSlide() }
        assertEquals("tiengshòa", h.editor.text.toString())
    }

    @Test fun deletingToTheStartEndsASwitchedWord() {
        val h = switchedHarness { hh -> repeat(6) { hh.engine.delete() } }
        assertEquals("hòa", h.editor.text.toString())
    }

    @Test fun deleteWordEndsASwitchedWord() {
        val h = switchedHarness {
            it.prefs.deleteWords = true
            it.engine.deleteWord()
        }
        assertEquals("hòa", h.editor.text.toString())
    }

    @Test fun replacingASelectionEndsASwitchedWord() {
        // The new word typed straight over the selection converts as a fresh run over it.
        val h = Harness(layoutInit = Spoken.English, typingInit = "en", realDecoder = true)
        h.type("tie")
        h.layout = Spoken.Vietnamese; h.typing = null
        h.engine.configureTyping()
        h.type("ngs")
        assertEquals("tiengs", h.editor.text.toString())
        h.select(0, 6)
        h.type("hoaf")
        assertEquals("hòa", h.editor.text.toString())
    }

    @Test fun anEmojiPickEndsASwitchedWord() {
        val h = switchedHarness { it.engine.typeIntoField("😀") }
        assertEquals("tiengs😀hòa", h.editor.text.toString())
    }

    @Test fun changingPagesEndsASwitchedWord() {
        val h = switchedHarness {
            it.engine.mode()
            it.engine.letters()
        }
        assertEquals("tiengshòa", h.editor.text.toString())
    }

    @Test fun aFieldChangeEndsASwitchedWord() {
        // A new field is a new InputConnection: the old editor's composing region goes with it (text stays).
        val h = switchedHarness {
            it.editor.finishComposing()
            it.engine.startInput(it.info(), keepState = false); it.engine.configureTyping()
        }
        assertEquals("tiengshòa", h.editor.text.toString())
    }

    @Test fun englishTypesExactlyAsBefore() {
        val h = Harness(layoutInit = Spoken.English, typingInit = "en")
        h.type("test")
        assertEquals("test", h.editor.text.toString())
        assertTrue(h.editor.composed.isEmpty())
        h.engine.space()
        assertEquals("test ", h.editor.text.toString())
    }

    private class Harness(
        initial: String = "",
        cursor: Int = initial.length,
        layoutInit: Spoken = Spoken.Vietnamese,
        typingInit: String? = null,
        val fieldType: Int = InputType.TYPE_CLASS_TEXT,
        val unknownCursor: Boolean = false,
        val immediateEcho: Boolean = false,
        val realDecoder: Boolean = false,
        val editor: ComposingEditor = ComposingEditor(initial, cursor),
    ) {
        var layout: Spoken = layoutInit
        var typing: String? = typingInit
        val prefs = TypingPreferences(MemoryPrefs())
        val surface = RecordingSurface()
        val engine = KeyboardEngine(
            target = editor,
            feedback = prefs,
            layoutLanguage = { layout },
            typingLanguage = { typing },
            loadDecoder = { language ->
                if (realDecoder) SpatialDecoder(TypingModel.file(File("src/main/assets/typing/en.hextm"), language))
                else throw IOException("no model in this harness")
            },
            clock = { 1_000L },
            main = null,
        ).also {
            it.surface = surface
            editor.onEcho = { os, oe, ns, ne -> it.updateSelection(os, oe, ns, ne) }
            it.startInput(info(), keepState = false)
            it.configureTyping()
        }
        private val grid = KeyGrid(buildMap {
            for ((row, letters) in listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").withIndex())
                for ((i, c) in letters.withIndex())
                    put(c, KeyPoint(201 + (i - (letters.length - 1) / 2.0) * 39.5, 66.5 + 56 * row))
        }, 39.5, 56.0)

        fun info() = EditorInfo().apply {
            this.inputType = fieldType
            initialSelStart = if (unknownCursor) -1 else editor.cursor
            initialSelEnd = if (unknownCursor) -1 else editor.cursor
        }

        fun type(keys: String) {
            for (c in keys) {
                engine.letter(c.toString(), 0.0, 0.0, grid)
                if (immediateEcho) editor.fireEcho()
            }
        }

        /** The editor reports its selection now (immediate mode: after every key; late and coalesced
         * modes: whenever the test calls this, however many keys later that is). */
        fun flush() = editor.fireEcho()

        fun spaceKey() {
            engine.space()
            if (immediateEcho) editor.fireEcho()
        }

        /** The frozen sentence, key by key, spaces and marks through the engine. */
        fun sentence(flushAtEnds: Boolean = false) {
            fun end() { if (immediateEcho || flushAtEnds) editor.fireEcho() }
            fun word(keys: String) { type(keys); spaceKey(); end() }
            word("Hoom"); word("nay"); word("tooi"); word("khoong"); word("ddi")
            type("hocj"); engine.type(","); end(); spaceKey(); end()
            word("chungs"); word("ta"); word("ddi"); word("uoongs"); word("caf"); word("phee")
            type("nhes"); engine.type("."); end()
        }

        fun moveCursor(to: Int) {
            val was = editor.selection
            editor.select(to, to)
            engine.updateSelection(was.first, was.second, to, to)
        }

        fun select(from: Int, to: Int) {
            val was = editor.selection
            editor.select(from, to)
            engine.updateSelection(was.first, was.second, from, to)
        }
    }

    private class RecordingSurface : KeyboardSurface {
        var last: List<Suggestion?> = listOf(Suggestion("stale", Suggestion.Kind.Word))
        lateinit var page: KeyboardPage
        override fun showPage(page: KeyboardPage) { this.page = page }
        override fun shown(slots: List<Suggestion?>) { last = slots }
        override fun undoDictation(shown: Boolean) {}
    }

    /** An editor with a composing region and a selection, as Android's InputConnection keeps them;
     * [composingSupported] false is a field that takes no composing text at all. */
    private class ComposingEditor(initial: String = "", cursor: Int = initial.length,
                                  val composingSupported: Boolean = true) : KeyboardTextTarget {
        val text = StringBuilder(initial)
        var cursor = cursor
        var selStart = cursor
        var selEnd = cursor
        var composingStart = -1
        var composingEnd = -1
        val composed = ArrayList<String>()
        val selection get() = selStart to selEnd
        /** Selection echoes to the engine: [onEcho] gets the last reported selection and this editor's now. */
        var onEcho: ((Int, Int, Int, Int) -> Unit)? = null
        var reportedStart = cursor
        var reportedEnd = cursor

        /** After every change to the text, the caret or the composing span. */
        var onState: (() -> Unit)? = null

        fun fireEcho() {
            val ns = selStart; val ne = selEnd
            onEcho?.invoke(reportedStart, reportedEnd, ns, ne)
            reportedStart = ns; reportedEnd = ne
        }

        fun select(start: Int, end: Int) { selStart = start; selEnd = end; cursor = end }

        private fun replace(lo: Int, hi: Int, value: String) {
            text.replace(lo, hi, value)
            cursor = lo + value.length
            selStart = cursor; selEnd = cursor
        }

        override val connected = true
        var reads = 0
        var unreliable = false
        var synchronous = false
        var drop = emptySet<String>()
        override fun before(length: Int): String? {
            reads++
            if (unreliable) return if (reads == 1) null else "stale"
            return text.substring(0, cursor).takeLast(length)
        }
        override fun composingRegion(start: Int, end: Int): Boolean {
            composingStart = start; composingEnd = end
            return true
        }
        override fun after(length: Int) = text.substring(cursor, minOf(text.length, cursor + length))
        override fun selected() = if (selEnd > selStart) text.substring(selStart, selEnd) else ""
        /** A chat box: asks for a capital after a full stop and a space, and takes Enter as a new line. */
        var sentenceCaps = false
        override fun capsMode(mask: Int) =
            if (sentenceCaps && Regex("(^|[.\\n]\\s*)$").containsMatchIn(text.substring(0, cursor))) mask else 0
        override fun commit(text: String): Boolean {
            when {
                composingStart >= 0 -> { replace(composingStart, composingEnd, text); finishComposing() }
                selEnd > selStart -> replace(selStart, selEnd, text)
                else -> replace(cursor, cursor, text)
            }
            onState?.invoke()
            return true
        }

        override fun compose(text: String): Boolean {
            if (!composingSupported) return false
            if (text in drop) return true
            val lo = if (composingStart >= 0) composingStart else selStart
            val hi = if (composingStart >= 0) composingEnd else selEnd
            replace(lo, hi, text)
            composingStart = lo; composingEnd = lo + text.length
            composed += text
            if (synchronous) fireEcho()
            onState?.invoke()
            return true
        }

        override fun finishComposing() { composingStart = -1; composingEnd = -1; onState?.invoke() }
        override fun deleteBefore(length: Int): Boolean {
            val lo = (cursor - length).coerceAtLeast(0)
            text.delete(lo, cursor); cursor = lo; selStart = lo; selEnd = lo; finishComposing()
            onState?.invoke()
            return true
        }

        override fun deleteCodePointsBefore(count: Int): Boolean {
            var idx = cursor
            repeat(count) { if (idx > 0) idx = Character.offsetByCodePoints(text, idx, -1) }
            return deleteBefore(cursor - idx)
        }

        override fun beginBatch() {}
        override fun endBatch() {}
        override fun setSelection(start: Int, end: Int): Boolean { select(start, end); return true }
        override fun performEditorAction(id: Int) = true
        override fun defaultEditorAction() = !sentenceCaps
        override fun sendKey(code: Int) {}
    }

    private class MemoryPrefs : SharedPreferences {
        private val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val edits = HashMap<String, Any?>()
            override fun putString(key: String?, value: String?) = apply { if (key != null) edits[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) edits[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) edits[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) edits[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) edits[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) edits[key] = value }
            override fun remove(key: String?) = apply { if (key != null) edits[key] = null }
            override fun clear() = apply { edits.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() { map.putAll(edits) }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }
}
