package ly.anoma.hex.speech

import ly.anoma.hex.keyboard.KeyboardLetters
import ly.anoma.hex.typing.KeyGrid
import ly.anoma.hex.typing.KeyPoint
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.text.Normalizer
import java.util.Locale

/** Tiếng Việt: Whisper's "vi", dictated with no typing model and no Vietnamese text rules besides Telex
 * (KeyboardEngine's Tiếng Việt layout, tested in VietnameseTypingTest): language-neutral formatting only
 * (capitalisation, spacing, a closing mark), text otherwise as the model wrote it, NFC. */
class VietnameseDictationTest {
    private fun format(text: String, style: Style = Style.Polished, clean: Boolean = true, lowercase: Boolean = false) =
        SpokenText.format(text, SpeechOptions(style, DictationLanguage.Vietnamese, clean = clean, translate = false,
            lowercase = lowercase, formatLists = true, spokenPunctuation = true))

    @Test fun vietnameseIsADictationLanguageWithATelexLayoutAndNoModel() {
        assertEquals(DictationLanguage.Vietnamese, DictationLanguage.matching("vi"))
        assertEquals("vi", DictationLanguage.Vietnamese.code)
        assertEquals("Tiếng Việt", DictationLanguage.Vietnamese.label)
        // It has a typing layout now (QWERTY Telex), still without a typing model of its own.
        assertEquals(Spoken.Vietnamese, DictationLanguage.Vietnamese.layout)
        assertEquals("vi", Spoken.Vietnamese.layoutCode)
        assertFalse(Spoken.Vietnamese.hasModel)
        assertNull(typingLayout(null, DictationLanguage.Vietnamese))
        assertEquals(DictationLanguage.Vietnamese, DictationLanguage.recentFirst(listOf(DictationLanguage.Vietnamese)).first())
    }

    @Test fun automaticPicksVietnameseOnAVietnamesePhone() {
        assertEquals(DictationLanguage.Vietnamese, DictationLanguage.automatic(null, listOf("vi", "en")))
        val phone = phoneLanguage(null, null, listOf(Locale.forLanguageTag("vi-VN"), Locale.US))
        assertEquals(DictationLanguage.Vietnamese, phone.spoken)
        assertNull(phone.unsupported)
        assertEquals(listOf(DictationLanguage.English), phone.others)
    }

    @Test fun vietnameseGoesToWhisperNeverToParakeetOrTranslate() {
        val pinned = SpeechOptions(Style.Polished, DictationLanguage.Vietnamese, clean = true, translate = false,
            fastEnglish = true)
        assertEquals(Engine.Standard, engineFor(pinned))
        assertEquals(listOf("vi"), pinned.languages.map { it.code })
        // Automatic choosing among English and Vietnamese still stays with Whisper: which language was
        // spoken is known only once Whisper heard it, and Parakeet only writes English.
        val among = pinned.copy(spoken = DictationLanguage.English,
            candidates = listOf(DictationLanguage.English, DictationLanguage.Vietnamese))
        assertEquals(Engine.Standard, engineFor(among))
        assertEquals(listOf("en", "vi"), among.languages.map { it.code })
        val vietnameseFirst = pinned.copy(candidates = listOf(DictationLanguage.Vietnamese, DictationLanguage.English))
        assertEquals(listOf("vi", "en"), vietnameseFirst.languages.map { it.code })
        assertEquals(Engine.Standard, engineFor(vietnameseFirst))
        // Never translated: only Spanish is, and formatting follows the language Automatic chose.
        assertFalse(pinned.copy(translate = true).writtenIn(DictationLanguage.Vietnamese).translate)
        assertEquals(DictationLanguage.Vietnamese, pinned.copy(translate = true).writtenIn(DictationLanguage.Vietnamese).spoken)
    }

    @Test fun automaticCandidatesIncludeVietnameseAmongThePhonesLanguages() {
        assertEquals(listOf(DictationLanguage.English, DictationLanguage.Vietnamese),
            DictationLanguage.candidates(DictationLanguage.English, listOf("vi", "en"), null))
        assertEquals(listOf(DictationLanguage.Vietnamese, DictationLanguage.English),
            DictationLanguage.candidates(DictationLanguage.Vietnamese, listOf("en"), null))
        // An English-only phone still listens for Vietnamese, and a Vietnamese-only one for English.
        assertEquals(listOf(DictationLanguage.English, DictationLanguage.Vietnamese),
            DictationLanguage.candidates(DictationLanguage.English, listOf("en"), null))
        assertEquals(listOf(DictationLanguage.Vietnamese, DictationLanguage.English),
            DictationLanguage.candidates(DictationLanguage.Vietnamese, listOf("vi"), null))
        assertEquals(listOf(DictationLanguage.German, DictationLanguage.English),
            DictationLanguage.candidates(DictationLanguage.German, listOf("en"), null))
    }

    @Test fun sentenceStartsCapitaliseVietnameseLetters() {
        assertEquals("Đây là câu đầu tiên. Đây là câu thứ hai.",
            format("đây là câu đầu tiên. đây là câu thứ hai"))
        assertEquals("Ấy vậy mà trời vẫn mưa.", format("ấy vậy mà trời vẫn mưa"))
        assertEquals("ững ngày trời đẹp", format("Ững ngày trời đẹp", Style.Casual))
        assertEquals("đi học về", format("Đi học về", Style.Casual))
    }

    @Test fun decomposedVietnameseRecomposesToNfcWithDiacriticsKept() {
        val decomposed = Normalizer.normalize("đây là tiếng việt có dấu, ấ và ữ", Normalizer.Form.NFD)
        val verbatim = format(decomposed, Style.Verbatim)
        assertEquals("đây là tiếng việt có dấu, ấ và ữ", verbatim)
        assertTrue(Normalizer.isNormalized(verbatim, Normalizer.Form.NFC))
        val polished = format(Normalizer.normalize("ấy là một ngày đẹp", Normalizer.Form.NFD))
        assertEquals("Ấy là một ngày đẹp.", polished)
        assertTrue(Normalizer.isNormalized(polished, Normalizer.Form.NFC))
    }

    @Test fun noOtherLanguagesRulesAlterVietnameseWords() {
        // Hesitations ("ờ") stay: Vietnamese has no filler rules.
        assertEquals("Ờ tôi đi đây.", format("ờ tôi đi đây"))
        assertNull(SpokenText.fillers("vi"))
        // Number words stay words, and spoken-punctuation and list formatting pass Vietnamese through.
        assertEquals("Tôi có hai con mèo và ba con chó.", format("tôi có hai con mèo và ba con chó"))
        assertEquals("Tôi nói dấu phẩy ở đây.", format("tôi nói dấu phẩy ở đây"))
        assertEquals("Danh sách: trứng, sữa, bánh mì.", format("danh sách: trứng, sữa, bánh mì"))
        val text = "tôi đi chợ mua trứng, rồi về nhà."
        assertEquals(text, SpokenCleanup.clean(text, "vi"))
        assertFalse(SpokenCleanup.supports("vi"))
        assertEquals(text, SpokenLists.format(text, "vi"))
        assertEquals(text, SpokenPunctuation.format(text, "vi"))
        // Mid-sentence, a capital Whisper wrote is left alone rather than lowered by another language's list.
        assertEquals("Đây là tiếng Việt", SpokenText.continuing("Đây là tiếng Việt", "tôi nói ", "vi"))
    }

    @Test fun lowercaseOptionCasesVietnameseLetters() {
        assertEquals("đây là tiếng việt ấy.", format("ĐÂY LÀ TIẾNG VIỆT ẤY", lowercase = true))
    }

    @Test fun olderLanguageCodesStillParseAsBefore() {
        assertEquals(DictationLanguage.English, DictationLanguage.matching("en"))
        assertEquals(DictationLanguage.Norwegian, DictationLanguage.matching("nb"))
        assertEquals(DictationLanguage.Norwegian, DictationLanguage.matching("no"))
        assertEquals(DictationLanguage.Indonesian, DictationLanguage.matching("in"))
        assertNull(DictationLanguage.matching(null))
    }

    @Test fun spokenAndRecentRoundTripThroughTheStoredCode() {
        // SpeechPreferences stores only the code ("spoken"/"picked"/"recentLanguages") and reads it
        // back through matching, so this round-trip is the persisted choice across a restart.
        val picked = DictationLanguage.recorded(emptyList(), DictationLanguage.Vietnamese)
        assertEquals(listOf(DictationLanguage.Vietnamese), picked)
        assertEquals(DictationLanguage.Vietnamese, DictationLanguage.matching(picked.first().code))
        assertEquals(DictationLanguage.Vietnamese,
            DictationLanguage.recentFirst(picked).first())
        // The codes Whisper is given (hexspeech.cpp splits this on commas, at most three).
        val pinned = SpeechOptions(Style.Polished, DictationLanguage.Vietnamese, clean = true, translate = false)
        assertEquals("vi", pinned.languages.joinToString(",") { it.code })
        assertEquals("en,vi", pinned.copy(spoken = DictationLanguage.English,
            candidates = listOf(DictationLanguage.English, DictationLanguage.Vietnamese))
            .languages.joinToString(",") { it.code })
    }

    @Test fun englishAloneStillUsesTheFasterModel() {
        val english = SpeechOptions(Style.Polished, DictationLanguage.English, clean = true, translate = false,
            fastEnglish = true)
        assertEquals(Engine.English, engineFor(english))
    }

    @Test fun automaticChoosingVietnameseFormatsAsVietnameseNotEnglish() {
        val both = listOf(DictationLanguage.English, DictationLanguage.Vietnamese)
        val options = SpeechOptions(Style.Polished, DictationLanguage.English, clean = true, translate = true,
            candidates = both)
        val vietnamese = options.writtenIn(DictationLanguage.Vietnamese)
        assertEquals(DictationLanguage.Vietnamese, vietnamese.spoken)
        assertFalse(vietnamese.translate)
        assertEquals("Đây là tiếng việt.", SpokenText.format("đây là tiếng việt", vietnamese))
        // No choice (the decode failed to choose): MicCapture keeps the started options, whose spoken
        // language is candidate 0, and nothing crashes.
        assertEquals(DictationLanguage.English, LanguageChoice(both, 0, null).language)
        assertEquals(DictationLanguage.English, options.languages.first())
        assertEquals("Hello there.", SpokenText.format("hello there", options.writtenIn(DictationLanguage.English)))
    }

    @Test fun englishVietnameseSwitchIsEnglishFirstOnlyAtEveryLength() {
        val enVi = listOf(DictationLanguage.English, DictationLanguage.Vietnamese)
        val viEn = enVi.reversed()
        fun at(seconds: Double, languages: List<DictationLanguage>) =
            languageSwitchThreshold((seconds * 16_000).toInt(), languages)
        // Space bar on English: 60% at every measured length. At 1.5 s that is 24/40 Vietnamese missed
        // against 36/40 at 99% on Small (bench clips; SpeechRouting.kt has both directions' counts), and
        // the complaint's clip (5.1 s, 64% Vietnamese on Small) clears it, where the old 95% never could.
        for (seconds in listOf(1.5, 2.5, 4.0, 6.0)) assertEquals(0.60f, at(seconds, enVi), 0f)
        assertEquals(0.60f, at(5.1, enVi), 0f)
        assertTrue(0.640963f >= at(5.1, enVi))
        // Space bar on Vietnamese: the old rule at every length. English is found from 2.5 s even at 99%,
        // so 60% would only wrongly switch Vietnamese speech to English (6/40 at 2.5 s against 1/40).
        assertEquals(0.99f, at(1.5, viEn), 0f)
        assertEquals(0.99f, at(2.5, viEn), 0f)
        assertEquals(0.95f, at(4.0, viEn), 0f)
        assertEquals(0.95f, at(6.0, viEn), 0f)
        // No other set is weakened: every other pair, either order with a third language added, or one
        // language alone keeps 99% under 4 s and 95% from 4 s (English-only must not change at all).
        for (languages in listOf(
            listOf(DictationLanguage.English, DictationLanguage.Spanish),
            listOf(DictationLanguage.Spanish, DictationLanguage.English),
            listOf(DictationLanguage.Vietnamese, DictationLanguage.Spanish),
            listOf(DictationLanguage.English, DictationLanguage.Vietnamese, DictationLanguage.Spanish),
            listOf(DictationLanguage.Vietnamese, DictationLanguage.English, DictationLanguage.Spanish),
            listOf(DictationLanguage.Spanish, DictationLanguage.English, DictationLanguage.Vietnamese),
            listOf(DictationLanguage.English),
            listOf(DictationLanguage.Vietnamese),
        )) {
            assertEquals(0.99f, at(1.5, languages), 0f)
            assertEquals(0.99f, at(2.5, languages), 0f)
            assertEquals(0.95f, at(4.0, languages), 0f)
            assertEquals(0.95f, at(6.0, languages), 0f)
        }
    }

    @Test fun englishCommandWordsInsideVietnameseStayWords() {
        // With Clean up, lists and spoken punctuation all on, these come back exactly as heard:
        // no fillers are stripped, no marks, breaks or bullets appear.
        val hesitation = "Um, tôi đi à, ờ, nhưng mà, xong."
        assertEquals(hesitation, format(hesitation))
        val commands = "Tôi nói comma, new line, bullet một bullet hai, dấu chấm, xong."
        assertEquals(commands, format(commands))
        assertEquals(commands, FrenchSpacing.apply(commands, "vi"))
    }

    @Test fun decomposedSentenceStartsBecomeWholeVietnameseCapitals() {
        assertEquals("Ấy nói đã xong.", format(Normalizer.normalize("ấy nói đã xong", Normalizer.Form.NFD)))
        assertEquals("Đi đâu? Ấm ữ.", format(Normalizer.normalize("đi đâu? ấm ữ", Normalizer.Form.NFD)))
    }

    @Test fun vietnameseTypingTypesAsTappedWithoutEnglishAutocorrect() {
        // The stand-in path configureTyping takes when typingLayout is null: English's model gives the
        // keys, marked stand-in so its words never autocorrect. đ/ấ/ữ as typed text must not crash it.
        fun word(standIn: Boolean): TypingWord {
            val model = TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")
            return TypingWord(SpatialDecoder(model), spatial = true).also { it.standIn = standIn }
        }
        val grid = KeyGrid(buildMap {
            for ((row, letters) in listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").withIndex())
                for ((i, c) in letters.withIndex()) put(c, KeyPoint(201 + (i - (letters.length - 1) / 2.0) * 39.5, 66.5 + 56 * row))
        }, 39.5, 56.0)
        fun TypingWord.type(text: String) {
            for (c in text) {
                val p = grid.centres.getValue(c)
                letter(c.toString(), p.x, p.y, grid)
            }
        }
        val vietnamese = word(standIn = typingLayout(null, DictationLanguage.Vietnamese) == null)
        vietnamese.type("dont")
        assertNull(vietnamese.replacement())
        assertNull(vietnamese.finish(' '))
        vietnamese.reset(); vietnamese.type("teh")
        assertNull(vietnamese.finish(','))
        vietnamese.reset(); vietnamese.explicit("đâu ấ ữ")
        assertNull(vietnamese.replacement())
        vietnamese.strip()

        // English as the typing language (pinned, with Vietnamese among the dictation candidates):
        // English autocorrect is exactly as it was.
        val english = word(standIn = typingLayout(Spoken.English, DictationLanguage.Vietnamese) == null)
        english.type("dont")
        assertEquals("don't", english.replacement())
    }

    @Test fun notesStyleKeepsTheEnglishCommandsAsSpokenWords() {
        assertEquals("Tôi nói new line xong", format("Tôi nói new line xong", Style.Notes))
        assertEquals("Tôi nói bullet xong", format("Tôi nói bullet xong", Style.Notes))
        assertEquals("Tôi nói new paragraph xong", format("Tôi nói new paragraph xong", Style.Notes))
    }

    @Test fun notesSplitsAfterOneLetterVietnameseWordsButNotAfterAnInitial() {
        // Sentence-final particles ("ạ", "ý", "à") are one letter but not initials: Notes splits and
        // capitalises after them, as it does after longer words. A real uppercase initial stays unsplit,
        // as today. Polished has no initial rule in capitalizeSentenceStarts, so it already behaves.
        assertEquals("- Vâng ạ\n- Ấy là ý\n- Đi à\n- Ừ", format("vâng ạ. ấy là ý. đi à. ừ", Style.Notes))
        assertEquals("Vâng ạ. Ấy là ý. Đi à. Ừ.", format("vâng ạ. ấy là ý. đi à. ừ", Style.Polished))
        assertEquals("Nguyễn A. Bình", format("Nguyễn A. Bình", Style.Notes))
    }

    @Test fun learnedFixMatchesWhetherHeardIsStoredDecomposedOrComposed() {
        fun formatted(fix: DictationFix) = SpokenText.format("tôi nói ấy hay",
            SpeechOptions(Style.Polished, DictationLanguage.Vietnamese, clean = false, translate = false,
                fixes = listOf(fix)))
        assertEquals("Tôi nói Ấy hay.", formatted(DictationFix(Normalizer.normalize("ấy", Normalizer.Form.NFD), "Ấy", 3, 0)))
        assertEquals("Tôi nói Ấy hay.", formatted(DictationFix("ấy", "Ấy", 3, 0)))
    }

    @Test fun vietnameseTypingUsesTheEnglishKeysWithNoModel() {
        assertNull(typingLayout(null, DictationLanguage.Vietnamese))
        assertEquals("Tiếng Việt", swipeUnreadableIn(null, DictationLanguage.Vietnamese))
        // The keys a Vietnamese dictation shows are English's Latin QWERTY rows (the no-layout fallback).
        assertEquals(listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"), KeyboardLetters.rows("vi"))
        // A pinned English layout keeps English typing exactly as it was: model and swipes included.
        assertEquals(Spoken.English, typingLayout(Spoken.English, DictationLanguage.Vietnamese))
        assertNull(swipeUnreadableIn(Spoken.English, DictationLanguage.Vietnamese))
    }
}
