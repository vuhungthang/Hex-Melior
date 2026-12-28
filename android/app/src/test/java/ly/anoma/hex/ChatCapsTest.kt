package ly.anoma.hex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The practice chat's saved-state bounds: per-bubble, count and total-text caps. */
class ChatCapsTest {
    @Test fun totalTextIsCappedNotOnlyTheCount() {
        var bubbles = emptyList<String>()
        repeat(30) { bubbles = ChatCaps.append(bubbles, "x".repeat(1_000)) }
        assertEquals(20, bubbles.size)
        assertTrue(bubbles.sumOf { it.length } <= ChatCaps.MAX_TOTAL_CHARS)
    }

    @Test fun oldestDropFirstAndOneBubbleIsTruncated() {
        val bubbles = ChatCaps.append(listOf("a".repeat(19_000)), "b".repeat(5_000))
        assertEquals(1, bubbles.size)
        assertEquals(ChatCaps.MAX_BUBBLE_CHARS, bubbles[0].length)
        assertEquals(listOf("one", "two"), ChatCaps.append(listOf("one"), "two"))
    }
}
