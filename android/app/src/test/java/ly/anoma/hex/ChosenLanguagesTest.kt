package ly.anoma.hex

import java.util.Locale
import ly.anoma.hex.onlinedictation.onlineLanguageFor
import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.PhoneLanguage
import ly.anoma.hex.speech.SpeechId
import ly.anoma.hex.speech.phoneLanguageForChosen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings › Languages: one to three chosen languages, in order. Fresh installs follow the phone,
 * upgraded installs keep Vietnamese + English plus the typing language; hold space wraps through
 * the list; Automatic listens for exactly the chosen ones, typing first; a model that cannot
 * handle a chosen language is named and the existing fallback keeps the words. */
class ChosenLanguagesTest {
    @Test fun freshDefaultsFollowThePhonePlusEnglishNeverVietnameseByDefault() {
        assertEquals(listOf(DictationLanguage.Vietnamese, DictationLanguage.English),
            DictationLanguage.freshChosen(listOf(DictationLanguage.Vietnamese, DictationLanguage.English)))
        assertEquals(listOf(DictationLanguage.Spanish, DictationLanguage.English),
            DictationLanguage.freshChosen(listOf(DictationLanguage.Spanish)))
        assertEquals(listOf(DictationLanguage.German, DictationLanguage.French, DictationLanguage.Italian),
            DictationLanguage.freshChosen(listOf(DictationLanguage.German, DictationLanguage.French,
                DictationLanguage.Italian, DictationLanguage.Spanish)))
        assertEquals(listOf(DictationLanguage.English), DictationLanguage.freshChosen(emptyList()))
        assertEquals(listOf(DictationLanguage.English, DictationLanguage.Spanish, DictationLanguage.German),
            DictationLanguage.freshChosen(listOf(DictationLanguage.English, DictationLanguage.Spanish, DictationLanguage.German)))
    }

    @Test fun upgradeDefaultsAreVietnameseAndEnglishPlusTheTypingLanguage() {
        assertEquals(listOf(DictationLanguage.Vietnamese, DictationLanguage.English),
            DictationLanguage.upgradeChosen(null))
        assertEquals(listOf(DictationLanguage.Vietnamese, DictationLanguage.English),
            DictationLanguage.upgradeChosen(DictationLanguage.English))
        assertEquals(listOf(DictationLanguage.Vietnamese, DictationLanguage.English, DictationLanguage.Spanish),
            DictationLanguage.upgradeChosen(DictationLanguage.Spanish))
    }

    @Test fun chosenListIsLimitedToThreeDistinctInOrder() {
        assertEquals(listOf(DictationLanguage.Spanish, DictationLanguage.German, DictationLanguage.French),
            DictationLanguage.chosenLimited(listOf(DictationLanguage.Spanish, DictationLanguage.German,
                DictationLanguage.French, DictationLanguage.Italian)))
        assertEquals(listOf(DictationLanguage.English), DictationLanguage.chosenLimited(emptyList()))
    }

    @Test fun automaticListensForExactlyTheChosenTypingFirst() {
        val chosen = listOf(DictationLanguage.Vietnamese, DictationLanguage.English, DictationLanguage.Spanish)
        assertEquals(listOf(DictationLanguage.English, DictationLanguage.Vietnamese, DictationLanguage.Spanish),
            DictationLanguage.orderedChosen(chosen, DictationLanguage.English))
        // A typing language outside the list does not join Automatic's list.
        assertEquals(chosen, DictationLanguage.orderedChosen(chosen, DictationLanguage.German))
        assertEquals(chosen, DictationLanguage.orderedChosen(chosen, null))
    }

    @Test fun holdSpaceWrapsThroughTheChosenLanguages() {
        val chosen = listOf(DictationLanguage.Vietnamese, DictationLanguage.English, DictationLanguage.Spanish)
        assertEquals(DictationLanguage.English, DictationLanguage.nextChosen(chosen, DictationLanguage.Vietnamese))
        assertEquals(DictationLanguage.Spanish, DictationLanguage.nextChosen(chosen, DictationLanguage.English))
        assertEquals(DictationLanguage.Vietnamese, DictationLanguage.nextChosen(chosen, DictationLanguage.Spanish))
        assertNull(DictationLanguage.nextChosen(listOf(DictationLanguage.English), DictationLanguage.English))
        assertEquals(DictationLanguage.Vietnamese, DictationLanguage.nextChosen(chosen, DictationLanguage.German))
    }

    @Test fun aModelThatCannotHandleAChosenLanguageIsDetected() {
        assertFalse(SpeechId.English.supports(listOf(DictationLanguage.English, DictationLanguage.Vietnamese), false))
        assertTrue(SpeechId.English.supports(listOf(DictationLanguage.English), false))
        assertTrue(SpeechId.Nano.supports(listOf(DictationLanguage.Vietnamese, DictationLanguage.Polish), false))
        assertFalse(SpeechId.Nano.supports(listOf(DictationLanguage.Russian), false))
        assertTrue(SpeechId.Tiny.supports(DictationLanguage.entries, false))
    }

    @Test fun untickingTheTypingLanguageMovesTypingToTheFirstRemaining() {
        val chosen = listOf(DictationLanguage.Vietnamese, DictationLanguage.English, DictationLanguage.Spanish)
        // The real toggle path (Languages page calls afterUntick): untick typing (English),
        // typing moves to the first remaining chosen language at once.
        val (next, typing) = DictationLanguage.afterUntick(chosen, DictationLanguage.English, DictationLanguage.English)
        assertEquals(listOf(DictationLanguage.Vietnamese, DictationLanguage.Spanish), next)
        assertEquals(DictationLanguage.Vietnamese, typing)
        // Unticking another language leaves typing where it is.
        val (next2, typing2) = DictationLanguage.afterUntick(chosen, DictationLanguage.English, DictationLanguage.Spanish)
        assertEquals(listOf(DictationLanguage.Vietnamese, DictationLanguage.English), next2)
        assertEquals(DictationLanguage.English, typing2)
        // The last one cannot be unticked.
        val (next3, typing3) = DictationLanguage.afterUntick(listOf(DictationLanguage.English),
            DictationLanguage.English, DictationLanguage.English)
        assertEquals(listOf(DictationLanguage.English), next3)
        assertEquals(DictationLanguage.English, typing3)
    }

    @Test fun onlineSendsALanguageOnlyWhenExactlyOneIsChosen() {
        assertEquals("vi", onlineLanguageFor(listOf("vi")))
        assertNull(onlineLanguageFor(listOf("vi", "en")))
        assertNull(onlineLanguageFor(emptyList()))
    }

    @Test fun setupLanguageFollowsTheChosenLanguagesEvenWhenOnlyOneIsChosen() {
        val phone = listOf(Locale.forLanguageTag("vi-VN"))
        val automaticTyping = DictationLanguage.Vietnamese // what Automatic would derive from the phone
        // Norwegian is the only chosen language: setup must name Norwegian, not the phone's Vietnamese.
        assertEquals(PhoneLanguage(DictationLanguage.Norwegian, automatic = false),
            phoneLanguageForChosen(listOf(DictationLanguage.Norwegian), automaticTyping, phone))
        // Changing the Languages page changes setup's row at once.
        assertEquals(PhoneLanguage(DictationLanguage.Spanish, automatic = false),
            phoneLanguageForChosen(listOf(DictationLanguage.Spanish), automaticTyping, phone))
        assertEquals(PhoneLanguage(DictationLanguage.Norwegian, automatic = false),
            phoneLanguageForChosen(listOf(DictationLanguage.Norwegian), automaticTyping, phone))
        // Several chosen: all are named, typing first, still independent of the phone's Vietnamese.
        val both = phoneLanguageForChosen(
            listOf(DictationLanguage.Norwegian, DictationLanguage.English),
            DictationLanguage.English, phone)
        assertEquals(listOf(DictationLanguage.English, DictationLanguage.Norwegian), both.listensAmong)
        assertEquals(DictationLanguage.English, both.spoken)
        // A fresh install whose single chosen language matches the phone keeps the phone-language note.
        assertEquals(PhoneLanguage(DictationLanguage.English),
            phoneLanguageForChosen(listOf(DictationLanguage.English),
                DictationLanguage.English, listOf(Locale.US)))
        // An unsupported phone language is still named when the fresh defaults are what is shown.
        assertEquals(PhoneLanguage(DictationLanguage.English, "日本語"),
            phoneLanguageForChosen(listOf(DictationLanguage.English),
                DictationLanguage.English, listOf(Locale.forLanguageTag("ja-JP"))))
    }
}
