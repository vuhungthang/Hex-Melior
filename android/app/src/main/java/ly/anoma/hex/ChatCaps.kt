package ly.anoma.hex

/** Bounds for the practice chat's saved-instance-state bubbles: a message cap and a total
 * text cap, so the save bundle stays small however much is typed. Oldest bubbles drop first. */
internal object ChatCaps {
    const val MAX_BUBBLE_CHARS = 2_000
    const val MAX_BUBBLES = 50
    const val MAX_TOTAL_CHARS = 20_000

    fun append(existing: List<String>, text: String): List<String> {
        var next = (existing + text.take(MAX_BUBBLE_CHARS)).takeLast(MAX_BUBBLES)
        var total = next.sumOf { it.length }
        while (total > MAX_TOTAL_CHARS && next.size > 1) {
            total -= next.first().length
            next = next.drop(1)
        }
        return next
    }
}
