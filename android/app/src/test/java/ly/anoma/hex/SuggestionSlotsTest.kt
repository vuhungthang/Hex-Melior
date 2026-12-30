package ly.anoma.hex.typing

import org.junit.Assert.assertEquals
import org.junit.Test

/** Words in the strip on 4 ([Suggestion.place] with a count): a swipe's four readings lay out in four
 * slots, likeliest by the middle as with three, and everything at three is exactly as it was. */
class SuggestionSlotsTest {
    private fun w(text: String) = Suggestion(text, Suggestion.Kind.Word)
    private fun typed(text: String) = Suggestion(text, Suggestion.Kind.Typed)
    private fun emoji(text: String) = Suggestion(text, Suggestion.Kind.Emoji)
    private fun texts(slots: List<Suggestion?>) = slots.map { it?.text }

    @Test fun fourReadingsTakeFourSlotsLikeliestByTheMiddle() {
        val readings = listOf(w("would"), w("world"), w("word"), w("work"))
        assertEquals(listOf("world", "would", "word", "work"), texts(Suggestion.place(readings, count = 4)))
        // Three is unchanged: the fourth reading is simply not laid out.
        assertEquals(listOf("world", "would", "word"), texts(Suggestion.place(readings)))
        assertEquals(listOf("world", "would", "word"), texts(Suggestion.place(readings, count = 3)))
    }

    @Test fun typedKeepsItsSlotAndTheEmojiTheLastAtFour() {
        val slots = listOf(typed("wor"), w("word"), w("work"), w("world"), w("worm"))
        assertEquals(listOf("wor", "word", "work", "world"), texts(Suggestion.place(slots, count = 4)))
        val withEmoji = Suggestion.withEmoji(listOf(w("smile"), w("smiling"), w("smiled")), "😊", count = 4)
        assertEquals(listOf("smiling", "smile", "smiled", "😊"), texts(Suggestion.place(withEmoji, count = 4)))
        assertEquals(listOf("smiling", "smile", "😊"), texts(Suggestion.place(
            Suggestion.withEmoji(listOf(w("smile"), w("smiling")), "😊"))))
    }

    @Test fun countsClampToTheStripsRange() {
        assertEquals(4, Suggestion.place(listOf(w("a")), count = 99).size)
        assertEquals(1, Suggestion.place(listOf(w("a"), w("b")), count = 0).size)
    }
}
