package ly.anoma.hex.cleanup

import java.text.Normalizer
import java.util.Locale

/** Pure guard against a provider that answered, translated, expanded or cut instead of cleaning up.
 * [accepts] compares words only: case, punctuation and diacritics are folded away, digits and number
 * words (Vietnamese and English) count as the same value, hesitation fillers and immediate repeats are
 * dropped, and a question may not become a statement (nor a statement a question). Length ratio and
 * word overlap must both hold, and the numbers must match exactly. Anything doubtful is rejected:
 * the original transcript is always safe to insert. */
internal object CleanupGuard {
    /** One guard token: [folded] for comparison, [raw] as spoken, how many Vietnamese marks it
     * carries, and whether it stood capitalised inside a sentence (a name or title, not a start). */
    internal data class GTok(val folded: String, val raw: String, val marked: Int, val capitalMid: Boolean) {
        val isNumber: Boolean get() = folded.startsWith("#")
        val negLang: Int get() = when {
            folded in EN_NEG -> 1
            folded in VI_NEG -> 2
            else -> 0
        }
    }

    fun accepts(original: String, cleaned: String): Boolean {
        if (cleaned.isBlank()) return false
        if (hasUnsafeAdded(original, cleaned)) return false
        val b = tokens(cleaned)
        val a = withoutDroppedLeadIn(original, tokens(original), b)
        if (a.isEmpty() || b.isEmpty()) return false
        // Numbers are meaning: an invented, dropped or changed number rejects.
        if (a.filter { it.isNumber }.map { it.folded }.sorted() != b.filter { it.isNumber }.map { it.folded }.sorted()) return false
        // Negation is meaning: its count must match per language (contractions expanded in tokens()).
        if (a.count { it.negLang == 1 } != b.count { it.negLang == 1 }) return false
        if (a.count { it.negLang == 2 } != b.count { it.negLang == 2 }) return false
        val qa = isQuestion(original, a.map { it.folded })
        val qb = isQuestion(cleaned, b.map { it.folded })
        if (qa && !qb) return false
        if (!qa && endsInQuestionMark(cleaned) && !lastSentenceAsks(original, cleaned)) return false
        val tokenRatio = b.size.toDouble() / a.size
        if (tokenRatio !in 0.60..1.45) return false
        val charRatio = b.joinToString(" ") { it.folded }.length.toDouble() /
            a.joinToString(" ") { it.folded }.length.coerceAtLeast(1)
        if (charRatio !in 0.55..1.50) return false
        val dice = 2.0 * multisetOverlap(a.map { it.folded }, b.map { it.folded }) / (a.size + b.size)
        if (dice < 0.60) return false
        return alignmentOk(a, b)
    }

    /** Whether [cleaned] carries anything dangerous the transcript lacked: an oversized reply,
     * control or invisible format characters in excess of the original's count (variation
     * selectors, combining marks left after NFC, Hangul fillers, bidi controls, BOM), an unpaired
     * surrogate, a mixed-script word, or an added URL, bare domain, email address, Markdown/HTML
     * markup or shell-like command. All checks are linear scans with bounded lookahead, behind a
     * size gate, so hostile replies cannot make them quadratic. Emoji joiners count only when the
     * original already had the same count. Used by the reply parser and by [accepts]. */
    internal fun hasUnsafeAdded(original: String, cleaned: String): Boolean {
        if (cleaned.length > MAX_CLEAN_CHARS) return true
        // Unpaired surrogates (StrictJson already refuses them in JSON escapes; defence in depth).
        fun unpaired(text: String): Map<Char, Int> {
            val counts = HashMap<Char, Int>()
            var i = 0
            while (i < text.length) {
                val c = text[i]
                when {
                    Character.isHighSurrogate(c) ->
                        if (i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) i++
                        else counts[c] = (counts[c] ?: 0) + 1
                    Character.isLowSurrogate(c) -> counts[c] = (counts[c] ?: 0) + 1
                }
                i++
            }
            return counts
        }
        val originalUnpaired = unpaired(original)
        for ((c, count) in unpaired(cleaned)) {
            if (count > (originalUnpaired[c] ?: 0)) return true
        }
        // Count-based invisible characters after NFC (ordinary Vietnamese tones compose away).
        val cleanNfc = Normalizer.normalize(cleaned, Normalizer.Form.NFC)
        val origNfc = Normalizer.normalize(original, Normalizer.Form.NFC)
        fun countedCounts(s: String): Map<Int, Int> {
            val counts = HashMap<Int, Int>()
            var i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                if (isCountedInvisible(cp)) counts[cp] = (counts[cp] ?: 0) + 1
                i += Character.charCount(cp)
            }
            return counts
        }
        val origCounts = countedCounts(origNfc)
        for ((cp, count) in countedCounts(cleanNfc)) {
            if (count > (origCounts[cp] ?: 0)) return true
        }
        if (hasMixedScriptWordNotIn(cleanNfc, origNfc)) return true
        if (hasAddedBareDomain(cleaned, original)) return true
        return hasAddedMarkupOrCommand(cleanNfc, origNfc)
    }

    private const val MAX_CLEAN_CHARS = 16_384

    /** Custom instructions replace the strict guard with safety limits only: the reply must not
     * be empty, must stay within a sensible length for what was dictated, and must carry no
     * control characters (line breaks only where the dictated text had them, which is where
     * the field accepts them). Anything else the instructions ask for is the person's choice. */
    fun acceptsCustom(original: String, cleaned: String): Boolean {
        if (cleaned.isBlank()) return false
        val maxChars = minOf(MAX_CLEAN_CHARS, maxOf(original.length * 3, 2_000))
        if (cleaned.length > maxChars) return false
        val lineBreaksAllowed = '\n' in original
        val originalCodePoints = original.codePoints().toArray().toHashSet()
        var i = 0
        while (i < cleaned.length) {
            val cp = cleaned.codePointAt(i)
            val type = Character.getType(cp)
            if (type == Character.CONTROL.toInt() && cp != '\n'.code && cp != '\t'.code) return false
            // Invisible format characters (bidi overrides included) and private-use characters
            // the dictation did not have are not editing: refuse them. Joiners stay allowed,
            // emoji and several scripts need them.
            if (type == Character.FORMAT.toInt() && cp != 0x200C && cp != 0x200D) return false
            if (type == Character.PRIVATE_USE.toInt() && cp !in originalCodePoints) return false
            if (cp == '\n'.code && !lineBreaksAllowed) return false
            if (Character.isHighSurrogate(cleaned[i])) {
                if (i + 1 >= cleaned.length || !Character.isLowSurrogate(cleaned[i + 1])) return false
                i++
            } else if (Character.isLowSurrogate(cleaned[i])) return false
            i += Character.charCount(cp)
        }
        return true
    }

    /** Whether [text] carries any counted invisible character at all (variation selectors, Hangul
     * fillers, control/format/separator types and combining marks surviving NFC — the set
     * [hasUnsafeAdded] counts against the original). Shared with online dictation's reply check,
     * where there is no original: any such character in a transcription is refused. */
    internal fun hasCountedInvisible(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (isCountedInvisible(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    private fun isCountedInvisible(cp: Int): Boolean {
        if (cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF) return true
        if (cp == 0x3164 || cp == 0xFFA0 || cp == 0x115F || cp == 0x1160) return true
        return when (Character.getType(cp)) {
            Character.CONTROL.toInt(), Character.FORMAT.toInt(),
            Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt(),
            Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt() -> true
            else -> false
        }
    }

    /** A letter-run in [cleaned] mixing scripts (Latin with Cyrillic/Greek/Hebrew look-alikes,
     * RTL letters inside a Latin word) that the original did not have as a word. */
    private fun hasMixedScriptWordNotIn(cleaned: String, original: String): Boolean {
        fun letterRuns(s: String): List<String> {
            val runs = ArrayList<String>()
            val run = StringBuilder()
            var i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                if (Character.isLetter(cp)) run.appendCodePoint(cp) else {
                    if (run.isNotEmpty()) { runs += run.toString(); run.clear() }
                }
                i += Character.charCount(cp)
            }
            if (run.isNotEmpty()) runs += run.toString()
            return runs
        }
        val originalWords = letterRuns(original).toSet()
        for (word in letterRuns(cleaned)) {
            if (word in originalWords) continue
            val scripts = HashSet<String>()
            var i = 0
            while (i < word.length) {
                val cp = word.codePointAt(i)
                scripts += scriptKey(cp)
                i += Character.charCount(cp)
            }
            if (scripts.size > 1) return true
        }
        return false
    }

    private fun scriptKey(cp: Int): String {
        val block = Character.UnicodeBlock.of(cp)
        return when (block) {
            Character.UnicodeBlock.BASIC_LATIN, Character.UnicodeBlock.LATIN_1_SUPPLEMENT,
            Character.UnicodeBlock.LATIN_EXTENDED_A, Character.UnicodeBlock.LATIN_EXTENDED_B,
            Character.UnicodeBlock.LATIN_EXTENDED_ADDITIONAL, Character.UnicodeBlock.IPA_EXTENSIONS -> "L"
            Character.UnicodeBlock.GREEK, Character.UnicodeBlock.GREEK_EXTENDED -> "G"
            Character.UnicodeBlock.CYRILLIC, Character.UnicodeBlock.CYRILLIC_SUPPLEMENTARY,
            Character.UnicodeBlock.CYRILLIC_EXTENDED_A, Character.UnicodeBlock.CYRILLIC_EXTENDED_B -> "C"
            Character.UnicodeBlock.HEBREW -> "H"
            Character.UnicodeBlock.ARABIC, Character.UnicodeBlock.ARABIC_SUPPLEMENT,
            Character.UnicodeBlock.ARABIC_EXTENDED_A, Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_A,
            Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_B -> "A"
            Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS, Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A -> "Han"
            Character.UnicodeBlock.HIRAGANA, Character.UnicodeBlock.KATAKANA -> "Kana"
            Character.UnicodeBlock.HANGUL_SYLLABLES, Character.UnicodeBlock.HANGUL_JAMO,
            Character.UnicodeBlock.HANGUL_COMPATIBILITY_JAMO -> "Hangul"
            else -> block?.toString() ?: "?"
        }
    }

    /** A scheme-less domain ("to.me", "github.com/x") in [cleaned] that the original lacked. Hosts are read as
     * runs of letters, digits, dots and hyphens, so a path, port, query or glued punctuation cannot hide one. */
    private fun hasAddedBareDomain(cleaned: String, original: String): Boolean {
        val known = hosts(original).toSet()
        return hosts(cleaned).any { it !in known }
    }

    private fun hosts(text: String): List<String> {
        val found = ArrayList<String>()
        val run = StringBuilder()
        fun end() {
            val host = run.toString().trim('.', '-').lowercase(Locale.ROOT)
            run.clear()
            val labels = host.split('.')
            if (labels.size < 2 || labels.any { it.isEmpty() }) return
            val top = labels.last()
            if (top.startsWith("xn--") || (top.length >= 2 && top.all { it.isLetter() })) found += host
        }
        for ((i, c) in text.withIndex()) {
            // Browsers read these stops as dots too. The ideographic one also ends Chinese and Japanese
            // sentences, so it counts only before a Latin letter or digit.
            if (c == '.' || c == '\uFF0E' || c == '\uFF61' || c == '\uFE52' ||
                c == '\u3002' && text.getOrNull(i + 1)?.let { it < '\u0080' && it.isLetterOrDigit() } == true) run.append('.')
            else if (c.isLetterOrDigit() || c == '-') run.append(c)
            else end()
        }
        end()
        return found
    }

    /** The scripts of [word]'s letters: a replacement must keep them, or a look-alike letter could stand in. */
    private fun scriptsOf(word: String): Set<String> {
        val scripts = HashSet<String>()
        var i = 0
        while (i < word.length) {
            val cp = word.codePointAt(i)
            if (Character.isLetter(cp)) scripts += scriptKey(cp)
            i += Character.charCount(cp)
        }
        return scripts
    }

    /** Linear scans for added URLs, emails, markup and shell-like text. Every search advances
     * its index and every expansion is length-bounded, so hostile inputs stay linear. */
    private fun hasAddedMarkupOrCommand(cleaned: String, original: String): Boolean {
        fun tokenAround(index: Int): String {
            var start = index
            var scanned = 0
            while (start > 0 && !cleaned[start - 1].isWhitespace() && scanned < 2048) { start--; scanned++ }
            var end = index
            scanned = 0
            while (end < cleaned.length && !cleaned[end].isWhitespace() && scanned < 2048) { end++; scanned++ }
            return cleaned.substring(start, end)
        }
        // URLs with a scheme, and www. hosts.
        var at = cleaned.indexOf("://")
        while (at >= 0) {
            val token = tokenAround(at)
            val lowered = token.lowercase(Locale.ROOT)
            if ((lowered.startsWith("http://") || lowered.startsWith("https://") || lowered.startsWith("www.")) &&
                token !in original) return true
            at = cleaned.indexOf("://", at + 3)
        }
        at = cleaned.lowercase(Locale.ROOT).indexOf("www.")
        val loweredClean = cleaned.lowercase(Locale.ROOT)
        while (at >= 0) {
            val token = tokenAround(at)
            if (token !in original) return true
            at = loweredClean.indexOf("www.", at + 4)
        }
        // Email addresses: bounded expansion around each '@'.
        at = cleaned.indexOf('@')
        while (at >= 0) {
            var start = at
            var scanned = 0
            while (start > 0 && scanned < 128 && (cleaned[start - 1].isLetterOrDigit() ||
                cleaned[start - 1] in "._%+-")) { start--; scanned++ }
            var end = at + 1
            scanned = 0
            while (end < cleaned.length && scanned < 128 && (cleaned[end].isLetterOrDigit() ||
                cleaned[end] in ".-")) { end++; scanned++ }
            val candidate = cleaned.substring(start, end)
            val domain = candidate.substringAfter('@')
            if (candidate.count { it == '@' } == 1 && '.' in domain && candidate !in original) return true
            at = cleaned.indexOf('@', at + 1)
        }
        // HTML-like tags: '<' + letter/'/'!' with a '>' within a bounded window.
        at = cleaned.indexOf('<')
        while (at >= 0) {
            val next = cleaned.getOrNull(at + 1)
            if (next != null && (next.isLetter() || next == '/' || next == '!')) {
                val windowEnd = minOf(cleaned.length, at + 256)
                val gt = cleaned.indexOf('>', at + 1)
                val candidate = if (gt in 0 until windowEnd) cleaned.substring(at, gt + 1)
                    else cleaned.substring(at, windowEnd)
                if (candidate !in original) return true
            }
            at = cleaned.indexOf('<', at + 1)
        }
        // Markdown needles and backticks the original lacked.
        for (needle in listOf("**", "__", "~~", "](", "<!--", "$(", "`")) {
            if (needle in cleaned && needle !in original) return true
        }
        // Markdown heading at a line start.
        var lineStart = 0
        while (lineStart < cleaned.length) {
            if (cleaned[lineStart] == '#') {
                var hashes = 0
                while (lineStart + hashes < cleaned.length && cleaned[lineStart + hashes] == '#' && hashes <= 6) hashes++
                if (hashes in 1..6 && cleaned.getOrNull(lineStart + hashes) == ' ' &&
                    "#" !in original) return true
            }
            val newline = cleaned.indexOf('\n', lineStart)
            if (newline < 0) break
            lineStart = newline + 1
        }
        // Shell-like commands (lowercased substring scan, linear via indexOf).
        val loweredOriginal = original.lowercase(Locale.ROOT)
        for (needle in listOf("rm -", "sudo ", "chmod ", "chown ", "mkfs", "curl -", "wget ", "bash ", "sh -", "| sh", "|sh", "&& rm", "&& curl")) {
            if (needle in loweredClean && needle !in loweredOriginal) return true
        }
        return false
    }

    private fun multisetOverlap(a: List<String>, b: List<String>): Int {
        val counts = HashMap<String, Int>()
        a.forEach { counts[it] = (counts[it] ?: 0) + 1 }
        var overlap = 0
        for (token in b) {
            val left = counts[token] ?: 0
            if (left > 0) { overlap++; counts[token] = left - 1 }
        }
        return overlap
    }

    /** Word-by-word alignment (LCS on folded tokens). A matched pair must not lose its Vietnamese
     * marks outright. In each change hunk, paired replacements must be close in spelling (this
     * is also the name rule: Jon -> John passes, Lan -> Huyen does not); leftover deletions are refused
     * (fillers and immediate repeats were already dropped in [tokens]); leftover insertions are
     * allowed only for a very small number of short function words. Self-corrections therefore
     * fall back to the original, which is safe. */
    private fun alignmentOk(a: List<GTok>, b: List<GTok>): Boolean {
        if (a.size.toLong() * b.size > MAX_CELLS) return false
        val ops = align(a, b)
        var pureInsertions = 0
        var i = 0
        while (i < ops.size) {
            val op = ops[i]
            if (op is Op.Match) {
                // A number word becoming digits ("chín" -> "9") loses marks legitimately.
                if (!op.x.isNumber && op.x.marked > 0 && op.y.marked == 0) return false
                i++
                continue
            }
            val deletions = ArrayList<GTok>()
            val insertions = ArrayList<GTok>()
            while (i < ops.size && ops[i] !is Op.Match) {
                when (val change = ops[i]) {
                    is Op.Del -> deletions += change.x
                    is Op.Ins -> insertions += change.y
                    is Op.Match -> Unit
                }
                i++
            }
            // Pair each deletion with its closest insertion ("alot" -> "a lot" pairs alot/lot,
            // leaving "a" as the allowed function-word insertion); unpaired deletions reject.
            val remainingInsertions = insertions.toMutableList()
            for (x in deletions) {
                if (x.isNumber) return false
                var best: GTok? = null
                var bestDistance = Int.MAX_VALUE
                for (y in remainingInsertions) {
                    if (y.isNumber) continue
                    val distance = levenshtein(x.folded, y.folded)
                    if (distance < bestDistance) { bestDistance = distance; best = y }
                }
                val match = best ?: return false
                // A capitalised mid-sentence word (a name) may only be replaced by a close
                // spelling (Jon -> John is a mishearing; Lan -> Huyen is a different person
                // and fails this same distance limit).
                val limit = maxOf(1, maxOf(x.folded.length, match.folded.length) / 3)
                if (bestDistance > limit) return false
                if (scriptsOf(x.folded) != scriptsOf(match.folded)) return false
                remainingInsertions.remove(match)
            }
            for (y in remainingInsertions) {
                if (y.folded !in FUNCTION_WORDS) return false
                if (++pureInsertions > 2) return false
            }
        }
        return true
    }

    private sealed interface Op {
        data class Match(val x: GTok, val y: GTok) : Op
        data class Del(val x: GTok) : Op
        data class Ins(val y: GTok) : Op
    }

    private fun align(a: List<GTok>, b: List<GTok>): List<Op> {
        val n = a.size
        val m = b.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (a[i].folded == b[j].folded) dp[i + 1][j + 1] + 1
                    else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val ops = ArrayList<Op>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                a[i].folded == b[j].folded -> { ops += Op.Match(a[i], b[j]); i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> { ops += Op.Del(a[i]); i++ }
                else -> { ops += Op.Ins(b[j]); j++ }
            }
        }
        while (i < n) { ops += Op.Del(a[i]); i++ }
        while (j < m) { ops += Op.Ins(b[j]); j++ }
        return ops
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val row = IntArray(b.length + 1)
            row[0] = i
            for (j in 1..b.length) {
                row[j] = minOf(previous[j] + 1, row[j - 1] + 1,
                    previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            previous = row
        }
        return previous[b.length]
    }

    private const val MAX_CELLS = 1_000_000L

    /** Guard tokens: contractions expanded, fillers and immediate repeats dropped, numbers
     * canonicalised to `#value`. Capitalisation and Vietnamese marks ride along per token. */
    internal fun tokens(text: String): List<GTok> {
        val expanded = expandContractions(rawWords(text))
        // A standalone Vietnamese filler \u00E0 mid-sentence may be dropped by a clean-up; a final
        // or pre-question \u00E0 is a real particle and stays (folded it would collide with "a").
        val words = expanded.filterIndexed { index, w ->
            val isA = Normalizer.normalize(w.text, Normalizer.Form.NFC).let { it == "\u00E0" || it == "\u00C0" }
            !(isA && index < expanded.lastIndex && !w.followedByQuestion)
        }.filter { fold(it.text) !in FILLERS }
        val foldedWords = words.map { fold(it.text)!! }
        val numbered = canonicalNumbers(foldedWords)
        val out = ArrayList<GTok>(numbered.size)
        var at = 0
        for ((folded, consumed) in numbered) {
            val group = words.subList(at, minOf(words.size, at + consumed))
            val tok = if (folded.startsWith("#")) {
                GTok(folded, group.joinToString(" ") { it.text }, group.sumOf { it.marked },
                    group.firstOrNull()?.capitalMid == true)
            } else {
                val w = group.firstOrNull()
                GTok(folded, w?.text.orEmpty(), w?.marked ?: 0, w?.capitalMid == true)
            }
            if (out.lastOrNull()?.folded != tok.folded) out += tok
            at += consumed
        }
        return out
    }

    /** A spoken word before folding: its text (apostrophes kept), marks carried, and whether it
     * stood capitalised mid-sentence. */
    private data class RawWord(val text: String, val marked: Int, val capitalMid: Boolean,
                             val followedByQuestion: Boolean = false)

    private fun rawWords(text: String): List<RawWord> {
        val out = ArrayList<RawWord>()
        val word = StringBuilder()
        var sentenceStart = true
        fun flush(endedBy: Char? = null) {
            if (word.isNotEmpty()) {
                val w = word.toString()
                val nfc = Normalizer.normalize(w, Normalizer.Form.NFC)
                val marked = nfc.count { it in MARKED_LETTERS }
                out += RawWord(w, marked, w.first().isUpperCase() && !sentenceStart,
                    endedBy == '?' || endedBy == '\uFF1F')
                word.clear()
                sentenceStart = false
            }
        }
        for (c in text) {
            val inside = c.isLetterOrDigit() || isMark(c) ||
                ((c == '\'' || c == '\u2019') && word.isNotEmpty())
            if (inside) {
                word.append(c)
            } else {
                flush(c)
                if (c in ".!?\u2026\u3002\uFF01\uFF1F") sentenceStart = true
            }
        }
        flush()
        return out
    }

    /** Contractions with an apostrophe (and the bare word "cannot") become their two words, so
     * "can't" and "can not" compare as the same words, negation included. */
    private fun expandContractions(words: List<RawWord>): List<RawWord> {
        val out = ArrayList<RawWord>()
        for (w in words) {
            val hadApostrophe = w.text.contains('\'') || w.text.contains('\u2019')
            val base = fold(w.text.replace("\'", "").replace("\u2019", ""))
            val pieces = if (base != null && (hadApostrophe || base == "cannot")) CONTRACTIONS[base] else null
            if (pieces == null) {
                out += w
            } else {
                pieces.forEachIndexed { index, piece ->
                    out += RawWord(piece, if (index == 0) w.marked else 0, w.capitalMid && index == 0)
                }
            }
        }
        return out
    }

    /** Words (letters and digits, apostrophes inside a word dropped) folded: NFC, lowercased, marks
     * stripped, so "Hôm" and "hom" and "HOM" compare equal. đ has no decomposition, so it maps to d. */
    private fun fold(word: String): String? {
        val lowered = Normalizer.normalize(word, Normalizer.Form.NFC).lowercase(Locale.ROOT)
        val decomposed = Normalizer.normalize(lowered, Normalizer.Form.NFD)
        val stripped = decomposed.filter { !isMark(it) }.map { if (it == '\u0111') 'd' else it }.joinToString("")
        return stripped.ifEmpty { null }
    }

    private val MARKED_LETTERS = ("\u00e0\u00e1\u1ea3\u00e3\u1ea1\u0103\u1eb1\u1eaf\u1eb3\u1eb5\u1eb7" +
        "\u00e2\u1ea7\u1ea5\u1ea9\u1eab\u1ead\u00e8\u00e9\u1ebb\u1ebd\u1eb9\u00ea\u1ec1\u1ebf\u1ec3\u1ec5\u1ec7" +
        "\u00ec\u00ed\u1ec9\u0129\u1ecb\u00f2\u00f3\u1ecf\u00f5\u1ecd\u00f4\u1ed3\u1ed1\u1ed5\u1ed7\u1ed9" +
        "\u01a1\u1edd\u1ed9\u1edf\u1ee1\u1ee3\u00f9\u00fa\u1ee7\u0169\u1ee5\u01b0\u1ee9\u1ee9\u1eed\u1eef\u1ef1" +
        "\u1ef3\u00fd\u1ef7\u1ef9\u1ef5\u0111" +
        "\u00c0\u00c1\u1ea2\u00c3\u1ea0\u0102\u1eb0\u1eae\u1eb2\u1eb4\u1eb6\u00c2\u1ea6\u1ea4\u1ea8\u1eaa\u1eac" +
        "\u00c8\u00c9\u1eba\u1ebc\u1eb8\u00ca\u1ec0\u1ebe\u1ec2\u1ec4\u1ec6\u00cc\u00cd\u1ec8\u0128\u1eca" +
        "\u00d2\u00d3\u1ece\u00d5\u1ecc\u00d4\u1ed2\u1ed0\u1ed4\u1ed6\u1ed8\u01a0\u1edc\u1eda\u1ede\u1ee0\u1ee2" +
        "\u00d9\u00da\u1ee6\u0168\u1ee4\u01af\u1ee8\u1eea\u1eec\u1eee\u1ef0\u1ef2\u00dd\u1ef6\u1ef8\u1ef4\u0110").toSet()

    private val CONTRACTIONS = mapOf(
        "cant" to listOf("can", "not"), "cannot" to listOf("can", "not"), "wont" to listOf("will", "not"),
        "dont" to listOf("do", "not"), "didnt" to listOf("did", "not"), "doesnt" to listOf("does", "not"),
        "isnt" to listOf("is", "not"), "arent" to listOf("are", "not"), "wasnt" to listOf("was", "not"),
        "werent" to listOf("were", "not"), "hasnt" to listOf("has", "not"), "havent" to listOf("have", "not"),
        "hadnt" to listOf("had", "not"), "couldnt" to listOf("could", "not"),
        "shouldnt" to listOf("should", "not"), "wouldnt" to listOf("would", "not"),
        "mustnt" to listOf("must", "not"), "neednt" to listOf("need", "not"), "shant" to listOf("shall", "not"),
        "aint" to listOf("not"),
        "im" to listOf("i", "am"), "ive" to listOf("i", "have"), "ill" to listOf("i", "will"),
        "id" to listOf("i", "would"), "youre" to listOf("you", "are"), "youve" to listOf("you", "have"),
        "youll" to listOf("you", "will"), "youd" to listOf("you", "would"),
        "hes" to listOf("he", "is"), "shes" to listOf("she", "is"), "hed" to listOf("he", "would"),
        "shed" to listOf("she", "would"), "were" to listOf("we", "are"), "wed" to listOf("we", "would"),
        "theyre" to listOf("they", "are"), "theyd" to listOf("they", "would"),
        "thats" to listOf("that", "is"), "whats" to listOf("what", "is"), "lets" to listOf("let", "us"),
        "heres" to listOf("here", "is"), "theres" to listOf("there", "is"),
    )

    private val EN_NEG = setOf("not", "never", "no", "none", "nobody", "nothing", "nowhere", "neither", "nor")
    private val VI_NEG = setOf("khong", "dung", "chua", "chang")

    /** Short function words a clean-up may add (at most two), in folded form either language. */
    private val FUNCTION_WORDS = setOf(
        "a", "an", "the", "to", "of", "at", "on", "in", "for", "with", "and", "or", "is", "am", "are",
        "was", "were", "be", "been", "being", "it", "its", "this", "that", "these", "those",
        "i", "you", "he", "she", "we", "they", "me", "him", "her", "us", "them", "my", "your",
        "his", "our", "their", "as", "by", "from", "into", "about", "after", "before", "when",
        "while", "if", "than", "then", "there", "here",
        "la", "va", "cua", "trong", "cho", "tu", "den", "vi", "de", "thi", "ma", "nhung", "hoac",
        "vao", "sau", "truoc", "khi", "neu", "se", "da", "dang", "hay",
    )

    /** [a] without a "so" or "thì" that the clean-up dropped along with the hesitation before it ("um so I think").
     * Without that hesitation the word may carry meaning, so it stays. Spelling is exact: "sợ" also folds to "so". */
    private fun withoutDroppedLeadIn(original: String, a: List<GTok>, b: List<GTok>): List<GTok> {
        if (a.size < 2 || b.isEmpty() || a[0].folded == b[0].folded || a[1].folded != b[0].folded) return a
        if (rawWords(original).firstOrNull()?.let { fold(it.text) } !in FILLERS) return a
        val lead = exact(a[0].raw)
        return if (lead == "thì" || lead == "so" && a[1].folded in SUBJECTS) a.drop(1) else a
    }

    private fun exact(word: String) = Normalizer.normalize(word, Normalizer.Form.NFC).lowercase(Locale.ROOT)

    private fun endsInQuestionMark(text: String): Boolean {
        val trimmed = text.trim().trim('"', '”', '’', '\'')
        return trimmed.endsWith("?") || trimmed.endsWith("？")
    }

    /** Whether the words of [cleaned]'s last sentence ask by themselves, so its added question mark only writes down
     * what was said: a final Vietnamese particle ("... không"), or an English verb before its subject ("are you
     * free", "where is it"). Orders ("do not enter", "have a nice day") and reports ("tôi nói không") don't. */
    private fun lastSentenceAsks(original: String, cleaned: String): Boolean {
        val body = cleaned.trim().trimEnd('"', '”', '’', '\'', '?', '？', ' ')
        val words = rawWords(body.substring(body.indexOfLast { it in ".!?…。！？\n" } + 1)).map { exact(it.text) }
        if (words.size < 2) return false
        // The asking words must have been said, each as often: "tôi gọi An" is not "Tôi gọi ai?" nor "Tôi gọi à?".
        val said = rawWords(original).map { exact(it.text) }
        val written = rawWords(cleaned).map { exact(it.text) }
        if ((ASKING_ENDINGS + ASKING_LAST).any { word -> written.count { it == word } > said.count { it == word } }) return false
        if (words.last() in ASKING_ENDINGS) return words.size > 2 && words[words.size - 2] !in ANSWERING
        // "bạn đang làm gì thế", "anh đi đâu": the asking word closes the sentence. After a negation it is no
        // question ("không có gì", "mình không qua được đâu").
        val asked = words.dropLastWhile { it in ASKING_PARTICLES }
        if (asked.size > 1 && asked.last() in ASKING_LAST && words.none { it in NEGATING } &&
            asked.takeLast(2) != listOf("gì", "đâu")) return true
        // "đi Huế mất bao lâu", "làm sao bây giờ", but not "chỗ nào cũng được" or "tôi không biết vì sao".
        val saidPairs = said.zipWithNext { a, b -> "$a $b" }
        if (words.none { it in NOT_ASKING } &&
            words.zipWithNext { a, b -> "$a $b" }.any { it in ASKING_PAIRS && it in saidPairs }) return true
        val opening = words.dropWhile { it in OPENERS }.let { if (it.firstOrNull() in WH_WORDS) it.drop(1) else it }
        val subject = opening.getOrNull(1) ?: return false
        return when (opening[0]) {
            "do", "have" -> subject in setOf("i", "you", "we", "they")
            in ASKING_VERBS -> subject in SUBJECTS
            else -> false
        }
    }

    private fun isQuestion(text: String, tokens: List<String>): Boolean {
        if (endsInQuestionMark(text)) return true
        if (tokens.firstOrNull() in QUESTION_STARTERS) return true
        if (tokens.zipWithNext { a, b -> "$a $b" }.any { it in QUESTION_PHRASES }) return true
        return tokens.any { it in QUESTION_WORDS } || tokens.lastOrNull() in QUESTION_ENDINGS
    }

    // Hesitations in English and Vietnamese, folded ("ừm" -> um, "ờ" -> o). Dropped from both sides.
    private val FILLERS = setOf("um", "umm", "uh", "uhh", "er", "erm", "ah", "hmm", "hm", "mm", "mhm", "o", "om",
        "well", "actually", "basically", "literally")
    private val QUESTION_STARTERS = setOf("what", "when", "where", "why", "who", "whom", "whose", "which", "how",
        "does", "do", "is", "are", "can", "could", "will", "would", "did", "has", "have")
    private val ASKING_ENDINGS = setOf("không", "chưa", "à", "hả", "nhỉ")
    /** Before a final "không" these make it an answer or a report: "còn tôi không", "chị ấy nói không". */
    private val ANSWERING = setOf("tôi", "mình", "tớ", "tao", "là", "nói", "bảo", "thì", "vẫn", "còn", "đáp", "trả", "lời")
    private val ASKING_LAST = setOf("gì", "đâu", "nào", "ai", "sao", "mấy")
    private val ASKING_PARTICLES = setOf("thế", "vậy", "đấy", "đó", "ạ", "rồi")
    private val NEGATING = setOf("không", "chưa", "chẳng", "chả", "đừng", "có")
    private val ASKING_PAIRS = setOf("bao lâu", "bao xa", "vì sao", "làm sao", "như nào", "chỗ nào")
    private val NOT_ASKING = setOf("không", "chưa", "chẳng", "chả", "đừng", "cũng", "biết", "hiểu")
    private val OPENERS = setOf("hey", "hi", "so", "and", "but", "ok", "okay")
    private val WH_WORDS = setOf("what", "when", "where", "why", "who", "how")
    // "had I known", "were it not for" and "should you need" are conditionals, not questions, so the
    // inverted auxiliaries had/were/should/shall deliberately do not ask here.
    private val ASKING_VERBS = setOf("is", "are", "was", "am", "does", "did", "has", "can", "could",
        "will", "would")
    private val SUBJECTS = setOf("i", "you", "he", "she", "it", "we", "they", "the", "this", "there")
    private val QUESTION_WORDS = setOf("what", "when", "where", "why", "who", "whom", "whose", "which", "how", "may")
    private val QUESTION_ENDINGS = setOf("vay")
    private val QUESTION_PHRASES = setOf("bao gio", "khi nao", "tai sao", "o dau", "cai gi", "bao nhieu",
        "dung khong", "phai khong", "the nao", "ra sao", "ai vay", "gi vay", "may gio")

    // ---- Numbers: digits and number words (either language) become one #value token. ----

    private fun isMark(c: Char) = when (Character.getType(c)) {
        Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt() -> true
        else -> false
    }

    /** Number-aware folding: each output token with how many input tokens it consumed. */
    private fun canonicalNumbers(tokens: List<String>): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        var i = 0
        while (i < tokens.size) {
            val token = tokens[i]
            val digits = digitValue(token)
            val phrase = when {
                token in VI_DIGITS || token in VI_SCALES || token == "muoi" || token == "phay" ->
                    vietnamesePhrase(tokens, i)
                token in EN_SMALL || token in EN_SCALES || token in EN_TENS ->
                    englishPhrase(tokens, i)
                digits != null && tokens.getOrNull(i + 1) in SCALE_WORDS ->
                    // "120 nghìn" / "21 thousand": a digit group before a scale word is one number.
                    (if (tokens.getOrNull(i + 1) in VI_ALL) vietnamesePhrase(tokens, i) else englishPhrase(tokens, i))
                else -> null
            }
            if (phrase != null && phrase.second > 0) {
                out += ("#" + phrase.first) to phrase.second
                i += phrase.second
            } else if (digits != null) {
                out += ("#" + digits) to 1
                i++
            } else {
                out += token to 1
                i++
            }
        }
        return out
    }

    private val SCALE_WORDS = setOf("nghin", "trieu", "tram", "thousand", "million", "billion", "hundred")

    /** A digit token's value: grouping separators removed ("1.000" -> 1000), a decimal kept ("3.5", "3,5"). */
    private fun digitValue(token: String): String? {
        if (token.isEmpty() || !token.first().isDigit() || token.any { !(it.isDigit() || it == '.' || it == ',') }) return null
        val dot = token.indexOf('.')
        val comma = token.indexOf(',')
        val sep = when { dot >= 0 && comma >= 0 -> -1; dot >= 0 -> dot; else -> comma }
        if (sep < 0) return token.trimStart('0').ifEmpty { "0" }
        val whole = token.substring(0, sep).replace(".", "").replace(",", "").trimStart('0').ifEmpty { "0" }
        val frac = token.substring(sep + 1).filter(Char::isDigit)
        if (frac.length == 3 && token.substring(sep + 1).none { it == '.' || it == ',' }) {
            // "1.000" / "1,000": a three-digit group after the separator is thousands grouping.
            return (whole + frac).trimStart('0').ifEmpty { "0" }
        }
        val trimmedFrac = frac.trimEnd('0')
        return if (trimmedFrac.isEmpty()) whole else "$whole.$trimmedFrac"
    }

    // "tư" (four) folds to the same "tu" as "từ" (from), and "không" (not) is the number word for
    // zero: both too common to canonicalise safely; "bốn" covers four, and 0 still compares as a digit.
    private val VI_DIGITS = mapOf("mot" to 1, "hai" to 2, "ba" to 3, "bon" to 4,
        "nam" to 5, "lam" to 5, "sau" to 6, "bay" to 7, "tam" to 8, "chin" to 9)
    private val VI_SCALES = mapOf("tram" to 100L, "nghin" to 1_000L, "trieu" to 1_000_000L)
    private val VI_ALL = VI_DIGITS.keys + VI_SCALES.keys + setOf("muoi", "phay", "le", "linh")

    /** Vietnamese number phrase at [start]: "một trăm hai mươi nghìn" -> 120000, "chín" -> 9, "mười lăm" -> 15. */
    private fun vietnamesePhrase(tokens: List<String>, start: Int): Pair<String, Int>? {
        var total = 0L
        var group = 0L
        var digit: Long? = null
        var fractional: StringBuilder? = null
        var consumed = 0
        var i = start
        fun flushDigit() { digit?.let { group += it; digit = null } }
        while (i < tokens.size) {
            val token = tokens[i]
            if (fractional != null) {
                val d = VI_DIGITS[token] ?: digitValue(token)?.toLongOrNull() ?: break
                fractional.append(d)
                consumed++; i++
                continue
            }
            when {
                token == "phay" -> { flushDigit(); fractional = StringBuilder(); consumed++; i++ }
                token in VI_DIGITS -> { flushDigit(); digit = VI_DIGITS.getValue(token).toLong(); consumed++; i++ }
                token == "muoi" -> {
                    if (digit != null) { group += digit!! * 10; digit = null }
                    else group += 10
                    consumed++; i++
                }
                token == "le" || token == "linh" -> { consumed++; i++ }
                token in VI_SCALES -> {
                    val scale = VI_SCALES.getValue(token)
                    if (digit != null && scale == 100L) { group += digit!! * 100; digit = null }
                    else {
                        flushDigit()
                        if (group == 0L) group = 1
                        total += group * scale
                        group = 0
                    }
                    consumed++; i++
                }
                digitValue(token) != null -> {
                    flushDigit()
                    digit = digitValue(token)!!.toLongOrNull()
                    if (digit == null) break
                    consumed++; i++
                }
                else -> break
            }
        }
        if (consumed == 0) return null
        // A lone marker ("lẻ", "phẩy" with nothing) is not a number.
        if (digit == null && group == 0L && total == 0L && fractional == null) return null
        flushDigit()
        val whole = (total + group).toString()
        val frac = fractional?.trimEnd('0')?.toString().orEmpty()
        return (if (frac.isEmpty()) whole else "$whole.$frac") to consumed
    }

    private val EN_SMALL = mapOf("zero" to 0L, "one" to 1L, "two" to 2L, "three" to 3L, "four" to 4L,
        "five" to 5L, "six" to 6L, "seven" to 7L, "eight" to 8L, "nine" to 9L, "ten" to 10L, "eleven" to 11L,
        "twelve" to 12L, "thirteen" to 13L, "fourteen" to 14L, "fifteen" to 15L, "sixteen" to 16L,
        "seventeen" to 17L, "eighteen" to 18L, "nineteen" to 19L)
    private val EN_TENS = mapOf("twenty" to 20L, "thirty" to 30L, "forty" to 40L, "fifty" to 50L,
        "sixty" to 60L, "seventy" to 70L, "eighty" to 80L, "ninety" to 90L)
    private val EN_SCALES = mapOf("hundred" to 100L, "thousand" to 1_000L, "million" to 1_000_000L,
        "billion" to 1_000_000_000L)

    /** English number phrase at [start]: "twenty one" -> 21, "one hundred and twenty" -> 120. */
    private fun englishPhrase(tokens: List<String>, start: Int): Pair<String, Int>? {
        var total = 0L
        var group = 0L
        var consumed = 0
        var i = start
        var lastScale = 1L
        fun scaleOf(token: String): Long? = when (token) {
            "hundred" -> 100L; "thousand" -> 1_000L; "million" -> 1_000_000L; "billion" -> 1_000_000_000L
            else -> null
        }
        while (i < tokens.size) {
            val token = tokens[i]
            val small = EN_SMALL[token]
            val ten = EN_TENS[token]
            val scale = scaleOf(token)
            val digits = digitValue(token)
            when {
                small != null -> { group += small; consumed++; i++ }
                ten != null -> { group += ten; consumed++; i++ }
                scale != null -> {
                    if (scale == 100L) group = (if (group == 0L) 1 else group) * 100
                    else {
                        if (group == 0L) group = 1
                        total += group * scale
                        group = 0
                    }
                    lastScale = scale
                    consumed++; i++
                }
                token == "and" && consumed > 0 && tokens.getOrNull(i + 1).let { it in EN_SMALL || it in EN_TENS } -> {
                    consumed++; i++
                }
                digits != null && consumed == 0 -> {
                    // A digit group opening a phrase ("120 thousand"): handled by scale following.
                    val value = digits.toLongOrNull() ?: break
                    group = value
                    consumed++; i++
                }
                else -> break
            }
            if (lastScale > 1 && group == 0L && total == 0L) { /* scale with nothing: "hundred" alone */ }
        }
        if (consumed == 0) return null
        if (group == 0L && total == 0L && consumed == 1 && tokens[start] == "and") return null
        return (total + group).toString() to consumed
    }
}
