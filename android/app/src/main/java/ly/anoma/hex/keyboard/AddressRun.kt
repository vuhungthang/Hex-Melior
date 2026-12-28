package ly.anoma.hex.keyboard

/** The word being typed in an address bar as pieces of what is shown and the keys that typed it ("dóc" from docs,
 * then "1"), so that a mark which makes it an address can put the keys back. It trusts only the editor's own text:
 * [sync] drops every piece that no longer stands right before the cursor. */
internal class AddressRun {
    private var context: String? = null
    private val pieces = ArrayList<Pair<String, String>>()

    fun reset() { context = null; pieces.clear() }

    fun add(shown: String, keys: String) { if (context != null) pieces.add(shown to keys) }

    /** Reads the text before the cursor: pieces deleted since are dropped, and other text starts a new word.
     * [excluding] is a mark already committed after the run (a deferred address restore): it is read past, so
     * the run still matches the context it was synced with. */
    fun sync(target: KeyboardTextTarget, excluding: String = "") {
        val read = target.before(READ) ?: return reset()
        val before = if (excluding.isNotEmpty()) read.removeSuffix(excluding) else read
        val start = context
        while (start != null && pieces.isNotEmpty()) {
            val expected = start + pieces.joinToString("") { it.first }
            // Where the read is cut at its limit, only its end can be compared.
            if (if (before.length < READ) before == expected else expected.endsWith(before)) return
            pieces.removeAt(pieces.lastIndex)
        }
        pieces.clear()
        context = before
    }

    /** What is shown and the keys to put in its place, or null when they are the same. */
    fun change(): Pair<String, String>? {
        val shown = pieces.joinToString("") { it.first }
        val keys = pieces.joinToString("") { it.second }
        return if (shown == keys) null else shown to keys
    }

    private companion object { const val READ = 96 }
}
