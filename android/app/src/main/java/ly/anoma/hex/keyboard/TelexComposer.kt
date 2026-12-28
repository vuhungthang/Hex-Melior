package ly.anoma.hex.keyboard

import java.text.Normalizer

/** Hex Melior's Telex engine for the Tiếng Việt layout: the keystrokes of one syllable (one run typed since the
 * last word-ending key) and the text they read as, recomputed from the keys on every press.
 *
 * Marks: aa→â, ee→ê, oo→ô, aw→ă, ow→ơ, uw→ư, dd→đ (the second d may come anywhere later in the syllable:
 * dod→đo), and a lone w→ư where a vowel is due. Tones: s sắc, f huyền, r hỏi, x ngã, j nặng, z removes the
 * tone. Marks and tones may come later in the syllable than the letter they land on (tieesng, dduongwf), so
 * nothing is decided by position alone: each press re-reads the whole run. The tone key may also come right
 * after any vowel of the nucleus, before the next vowel is typed (chafo→chào, phari→phải, goji→gọi, nafy→này,
 * cura→của, baro→bảo, aso→áo, dajo→dạo, laji→lại, ngoefo→ngoèo), and reads the same as at the syllable's end.
 * Tone placement follows the
 * traditional style (hòa, thúy, khỏe) with qu and gi as onsets (quá, già, giờ, quyết), and moves as letters
 * are added (hoaf→hòa, then n→hoàn; mùa and múa alike take the tone on u).
 *
 * Repeating the mark or tone key that just applied undoes that one transformation and leaves the rest of the
 * run literal from then on: ass→as, aaa→aa, ddd→dd, aww→aw, uww→uw, aaff→âf, bajj→baj, ooss→ôs, ww→w.
 *
 * A run is shown converted only while the keys still read as one Vietnamese syllable (a legal onset, nucleus
 * and coda); the moment they cannot, the run is shown exactly as typed, live (windows, meeting, class). A tone
 * key before a final stop consonant converts like any other (hojc→học, casc→các). A stop coda without sắc or
 * nặng is no finished Vietnamese syllable, so such a run ([finishText]) goes back to the keys as typed when
 * the word ends (deep, book), although it showed converted while typing; a handful of English words whose
 * Vietnamese reading is no common word (test, best, post, door, www) restore the same way at the word's end
 * only, while rest→rét, list→lít, host→hót and cost→cót convert and stay. Output is NFC.
 *
 * A tone typed before a following vowel (chafo) converts live, but at the word's end it stays converted only
 * when the result ends in a finished Vietnamese rhyme ([Parsed.finalRhymes]: nucleus and coda as Vietnamese
 * really writes them, so plain ue, ie and uo — passing forms before uê, iê, uô/ươ — are not finished, and ui
 * takes no coda). Otherwise the run goes back to the keys as typed (user, use, sure, music, museum, were).
 * For the split rhymes a tone can divide, that finished-rhyme test is not enough, because English monosyllables
 * spell the same keys: an oe nucleus stays only for the oe syllables in use ([OE_KEPT]: khỏe, khòe, xòe, lòe,
 * nhòe, chòe), every other onset with oe goes back as typed (those, nose, pose, hose, chose, core, bore, sore,
 * tore, gore, lore, dose); an open eo likewise stays only for [EO_KEPT] (béo, kéo, mèo, kẹo, nghèo), so hero
 * and zero go back; an open êu stays only for [EU_KEPT] (kêu, nêu, nếu, đều), so defuse and reuse go back; and
 * an open single â from a late circumflex goes back as typed (sara, casa, lara). For the remaining split
 * rhymes (ao, ai, ay, au, ia, ua, oi, ui, iu, uy and open ê/ô), the keys go back as typed only for the common
 * English words and names in [MID_TONE_ENGLISH] whose Vietnamese reading is no common syllable (taxi, visa,
 * sofa, busy, axis, paris, nora, mary, lisa, basis, major, refer, reset, virus, oasis), and the exact
 * English keys in [MID_TONE_ENGLISH] that win in any letter case (usa, ira, ifa, laura, gary, vary,
 * aura, torso, boris, quasi, terse, beset, boson, afro, bursa, defend, defends, boron, ursa), plus the
 * all-capitals URI alone (the technical term); uri and tori stay Vietnamese (ủi, tỏi);
 * where the Vietnamese reading is itself a common word it stays (sari→sải, mira→mỉa, these→thế,
 * there→thể). The tone-last spelling still gives the Vietnamese syllable (taix→tãi, vias→vía, heer→hể,
 * loes→lóe, uas→úa, uir→ủi, boois→bối, gayr→gảy, vayr→vảy, tois→tói, tooir→tổi). */
internal class TelexComposer {
    private val raw = ArrayList<Char>()
    /** Raw indices of modifier keys an undo has disabled (their letters stand literal in the run). */
    private val disabled = HashSet<Int>()
    /** The first raw index typed after an undo: it and later keys are literal letters, never marks or tones. */
    private var lockFrom = Int.MAX_VALUE
    /** The keys an undo spent (index in the run, the key itself), put back by [finishText] when it reads
     * the keys as typed: www's second w is spent undoing the first, and the word still ends www. */
    private val spent = ArrayList<Pair<Int, Char>>()
    private var parsed = Parsed.invalid(0.toChar(), -1)

    /** The run as it reads now (NFC when converted, the keys as typed when not). */
    var text = ""
        private set

    val isEmpty get() = raw.isEmpty()

    private val locked get() = lockFrom != Int.MAX_VALUE

    /** Adds one key and returns the run's new text. A repeat of the mark or tone key just applied undoes that
     * transformation instead of adding a letter. */
    fun type(key: Char): String {
        if (!locked && wouldUndo(key)) {
            disabled += parsed.lastModifierRawIndex
            lockFrom = raw.size
            spent += lockFrom to key
            parsed = Parsed.parse(raw, disabled, lockFrom)
            text = parsed.text
            return text
        }
        raw += key
        parsed = Parsed.parse(raw, disabled, lockFrom)
        text = parsed.text
        return text
    }

    /** Every key of the run as pressed. */
    fun typedText(): String {
        val keys = raw.toMutableList()
        for ((index, key) in spent.sortedBy { it.first }) keys.add(index.coerceAtMost(keys.size), key)
        return keys.joinToString("")
    }

    /** What the run goes back to exactly as typed at the word's end ([Parsed.restoresAtEnd], or one of the
     * few English words in [RESTORED]), or [text]. */
    fun finishText(): String {
        val literal = raw.joinToString("")
        if (parsed.restoresAtEnd) return literal
        // The keys as typed, spent undo presses put back where they fell (www, whose second w was spent).
        val typed = typedText()
        if (typed.lowercase() in RESTORED) return typed
        // The one exception to uri→ủi: the exact all-capitals keys URI (the technical term) stay as typed.
        if (typed == "URI") return typed
        // A tone typed before a following vowel converts live; at the word's end it stays only for a finished
        // rhyme Vietnamese really uses, and never for the English words in [MID_TONE_ENGLISH] (their tone-last
        // spelling still converts). Locked runs are judged the same way, so a mid-tone start (giraffe, tariff,
        // deferral) goes back as typed rather than ending half-converted.
        if (parsed.midTone && parsed.valid) {
            val live = text.lowercase()
            if (typed.lowercase() in MID_TONE_ENGLISH) return typed
            if (parsed.nucleusText == "oe" && live !in OE_KEPT) return typed
            if (parsed.codaText.isEmpty()) {
                if (parsed.nucleusText == "eo" && live !in EO_KEPT) return typed
                if (parsed.nucleusText == "êu" && live !in EU_KEPT) return typed
                if (parsed.nucleusText == "â") return typed
            }
            if (!parsed.midToneRhymeOk) return typed
        }
        return text
    }

    /** Takes back one visible character and returns the run's new text, or null when there was nothing to
     * take back. Removing a vowel that carries the tone keeps the tone key when another vowel remains to
     * carry it (hoaf→hò), and removes it with the vowel when none does (aas→empty); removing a coda keeps
     * the tone where it was, so tiếng loses its g before its tone (tieesng→tiến, then g→tiếng again). */
    fun backspace(): String? {
        if (raw.isEmpty()) return null
        val p = parsed
        if (locked || p.valid) {
            val last = p.visible.lastOrNull()
            if (last != null) {
                val remove = last.rawIndices.toMutableList()
                // A changed or cleared tone can have several nonprinting keys. Deleting the
                // last vowel consumes all of them so none reappear as literal consonants.
                // The u left of qu carries no tone either (quặ→qu, not quj).
                val left = p.visible.filter { it !== last }
                val onlyQu = left.size == 2 && left[0].base == 'q' && left[1].base == 'u'
                if (last.vowel && (onlyQu || left.none { it.vowel })) remove += p.toneKeys
                removeFromRaw(remove)
                return afterRemoval()
            }
        }
        removeFromRaw(listOf(raw.lastIndex))
        return afterRemoval()
    }

    /** The run is in the field as text: the next key starts a new syllable. */
    fun reset() {
        raw.clear()
        disabled.clear()
        spent.clear()
        lockFrom = Int.MAX_VALUE
        parsed = Parsed.invalid(0.toChar(), -1)
        text = ""
    }

    private fun afterRemoval(): String {
        if (raw.isEmpty()) {
            reset()
            return text
        }
        parsed = Parsed.parse(raw, disabled, lockFrom)
        text = parsed.text
        return text
    }

    private fun removeFromRaw(indices: List<Int>) {
        val gone = indices.toSet()
        for (index in indices.sortedDescending()) raw.removeAt(index)
        fun remap(index: Int): Int = index - gone.count { it < index }
        val kept = disabled.map(::remap).toSet()
        disabled.clear(); disabled.addAll(kept)
        val keptSpent = spent.map { remap(it.first) to it.second }
        spent.clear(); spent.addAll(keptSpent)
        if (locked) lockFrom = remap(lockFrom)
    }

    private fun wouldUndo(key: Char): Boolean {
        val p = parsed
        return p.valid && p.lastModifierKey != 0.toChar() &&
            p.lastModifierKey == key.lowercaseChar() && p.lastModifierRawIndex == raw.lastIndex
    }

    private enum class Shape { NONE, CIRCUMFLEX, BREVE, HORN }

    private companion object {
        /** English words restored exactly as typed at the word's end only (they show converted while typing:
         * test→tét live, best→bét, post→pót, door→dổ, www→ww). Never a word whose Vietnamese reading is
         * common: rest→rét, list→lít, host→hót and cost→cót convert and stay converted. */
        val RESTORED = setOf("test", "best", "post", "door", "www", "queue") +
            // A doubled s, f or r undoes the tone and would lose a letter. Words whose single spelling is a word too are
            // left out: off and ass are also how a Telex typist writes of and as.
            ("boss pass miss kiss less loss mess mass password passwords passion passive passenger message messages messenger massage session sessions lesson " +
                "lessons mission missing possible issue issues assign assist asset assets essay discuss " +
                "office offices officer official offer offers coffee traffic different difficult effect effects effort " +
                "affect affair buffer suffer " +
                "error errors mirror terror tomorrow borrow sorry worry carry marry hurry correct current currency narrow arrow")
                .split(" ")
        /** Common English words and names whose mid-tone keys (tone key right after a vowel, another vowel
         * following) also spell a syllable Vietnamese writes but does not commonly use (taxi→tãi, rose→róe,
         * visa→vía, sofa→sòa, hero is kept out by [EO_KEPT] instead): English wins at the word's end for that
         * spelling, while the tone-last spelling (taix, roes, vias) still converts. The oe words are here too
         * so that even a kept oe syllable loses to its English spelling (lose, but loes→lóe). Not here, because
         * the Vietnamese reading is a common word: sari→sải, mira→mỉa, these→thế, there→thể. The exact keys
         * usa, ira, ifa, laura, gary, vary, aura, torso, boris, quasi, terse, beset, boson, afro,
         * bursa, defend, defends, boron, ursa are here too: English wins at the word's end in any letter
         * case, while their tone-last spellings (uas, uir, boois, gayr, vayr, tois, tooir) still convert.
         * uri and tori are not here (ủi, tỏi are common words); only the exact all-capitals URI is
         * restored as typed, in [finishText]. */
        val MID_TONE_ENGLISH = setOf(
            "taxi", "taxis", "rose", "roses", "more", "mores", "lose", "loses", "losers", "visa", "visas",
            "sofa", "sofas", "here", "oreo",
            "those", "nose", "pose", "hose", "chose", "sore", "core", "bore", "tore", "gore", "lore", "fore",
            "dose", "doxe",
            "axis", "basis", "paris", "borax", "dora", "nora", "rosa", "sora", "major", "majors", "paso",
            "moron", "bosom", "bosoms", "mary", "koran", "moran", "trojan", "bury", "busy", "corsair", "oasis",
            "doris", "lisa", "irene", "mufasa", "virus", "karan", "saran", "hoary", "rosary",
            "ceres", "defer", "defers", "heres", "mere", "perez", "refer", "refers", "sexes", "verse", "verses",
            "vexes", "berets", "reset", "resets", "deserts", "exerts",
            "usa", "ira", "ifa", "laura", "gary", "vary", "aura", "torso", "boris", "quasi",
            "terse", "beset", "boson", "afro", "bursa", "defend", "defends", "boron", "ursa")
        /** The oe syllables in common use (tone on the o, as [toneIndex] writes them): a mid-tone oe run
         * stays converted only when it reads as one of these, so lòe and lóe stay but lose (English) does not. */
        val OE_KEPT = setOf("khỏe", "khóe", "khòe", "xòe", "xoè", "hòe", "họe", "lòe", "lóe", "nhòe", "nhọe",
            "tòe", "tóe", "chòe", "ngòe", "ngóe")
        /** The open eo syllables in common use: a mid-tone eo run stays only for these, so béo, kéo, mèo,
         * kẹo and nghèo stay (heso, beso, keso, mejo, kejo) but hero, eros and nero go back as typed. */
        val EO_KEPT = setOf("béo", "bèo", "kéo", "kèo", "héo", "mèo", "mẹo", "réo", "rèo", "léo", "lèo",
            "déo", "dèo", "néo", "thèo", "xéo", "xèo", "phèo", "véo", "vèo", "kẹo", "nghèo", "đèo", "đéo",
            "chéo", "chèo", "khéo", "nhéo", "tréo", "trèo", "ghẹo",
            "kẻo", "dẻo", "lẻo", "trẻo", "sẹo", "vẹo", "tẹo", "lẽo", "đẽo", "kẽo", "nhẽo")
        /** The open êu syllables in common use: a mid-tone êu run stays only for these, so kêu and đều stay
         * but defuse, reuse and theseus go back as typed. */
        val EU_KEPT = setOf("kêu", "nêu", "nếu", "đều", "chêu", "lều", "rêu")
    }

    private class Tok(val vowel: Boolean, var base: Char, var shape: Shape = Shape.NONE) {
        val rawIndices = ArrayList<Int>()
        var upper = false
    }

    private class Parsed(
        val valid: Boolean,
        val text: String,
        /** Every visible character's token, in order, when the run reads converted (or locked literal). */
        val visible: List<Tok>,
        val toneKeys: List<Int>,
        val lastModifierKey: Char,
        val lastModifierRawIndex: Int,
        /** A stop coda with no sắc or nặng: shown converted while typing, as typed at the word's end. */
        val restoresAtEnd: Boolean = false,
        /** A vowel was typed while a tone set on an unmarked vowel (or a circumflex key after the tone):
         * the run converted live, and [finishText] keeps it only for a finished rhyme. */
        val midTone: Boolean = false,
        /** The converted nucleus and coda are a finished rhyme ([finalRhymes]), counting a qu/gi glide. */
        val midToneRhymeOk: Boolean = false,
        /** The converted nucleus (shaped, lower-case) and coda, for the oe/eo/êu/â checks in [finishText]. */
        val nucleusText: String = "",
        val codaText: String = "",
    ) {
        companion object {
            fun invalid(modifierKey: Char, modifierIndex: Int) =
                Parsed(false, "", emptyList(), emptyList(), modifierKey, modifierIndex)

            private val vowels = "aeiouy"
            private val onsets = setOf("", "b", "c", "ch", "d", "đ", "g", "gh", "gi", "h", "k", "kh", "kr", "l", "m",
                "n", "ng", "ngh", "nh", "p", "ph", "qu", "r", "s", "t", "th", "tr", "v", "x")
            private val codas = setOf("", "c", "ch", "k", "m", "n", "ng", "nh", "p", "t")
            /** The vowel groups Vietnamese writes, and the forms they pass through while their marks are still to come
             * (tie before tiê, nguoi before ngươi). Any other group is no syllable: tour, eye. */
            private val nuclei = ("a ă â e ê i o ô ơ u ư y ai ao au ay âu ây eo eu êu ia ie iê iu oa oă oâ oe oi ôi ơi " +
                "ua uâ ue uê ui uo uô uơ ưa ưo ươ ưi ưu uy ye yê ieu iêu yeu yêu oai oao oay oeo uay uây uoi uôi ưoi ươi " +
                "uou ưou ươu uya uye uyê uyu ueu uêu").split(" ").toSet()
            /** [nuclei] without their marks: whether one more vowel could still belong to the group. */
            private val bases = nuclei.map { n ->
                Normalizer.normalize(n, Normalizer.Form.NFD).filter { it in "aeiouy" }
            }.toSet()
            /** Finished rhymes (nucleus and coda together) as Vietnamese really writes them, for a tone typed
             * before a following vowel: plain ue, ie and uo are passing forms before uê, iê and uô/ươ, not
             * finished rhymes, and ui takes no coda (music), which is what keeps user, use, sure and museum
             * as typed at the word's end. */
            private val finalRhymes = ("a ac ach ai ak am an ang anh ao ap at au ay e ec ech ek em en eng eo ep et i ia ic ich ik im in inh ip it iu " +
                "iê iêc iêm iên iêng iêp iêt iêu o oa oac oach oai oan oang oanh oat oay oc och oe oen oeo oet oi ok om on ong op ot " +
                "oâ oân oâng oă oăc oăm oăn oăng oăt u ua uc ui um un ung up ut uy uya uych uynh uyt uyu uyên uyêt uâ uân uâng uât uây " +
                "uê uêch uên uêng uênh uô uôc uôi uôm uôn uông uôt uơ y yê yên yêu â âc âm ân âng âp ât âu ây ê êc êch êk êm ên êng ênh êp êt êu " +
                "ô ôc ôi ôk ôm ôn ông ôp ôt ă ăc ăm ăn ăng ăp ăt ơ ơc ơi ơm ơn ơng ơp ơt ư ưa ưc ưi ưm ưn ưng ưt ưu ươ ươc ươi ươm ươn ương ươp ươt ươu").split(" ").toSet()
            private val stops = setOf("p", "t", "c", "ch", "k")
            private const val SAC = '́'
            private const val NANG = '̣'

            private fun toneMark(key: Char): Char = when (key) {
                's' -> SAC; 'f' -> '̀'; 'r' -> '̉'; 'x' -> '̃'; 'j' -> NANG
                else -> 0.toChar()
            }

            fun parse(raw: List<Char>, disabled: Set<Int> = emptySet(), lockFrom: Int = Int.MAX_VALUE): Parsed {
                val locked = lockFrom != Int.MAX_VALUE
                val toks = ArrayList<Tok>()
                var tone = 0.toChar()
                val toneKeys = ArrayList<Int>()
                var lastModifierKey = 0.toChar()
                var lastModifierRawIndex = -1
                var afterCons = false
                var structureInvalid = false
                var strokeD = false
                var midTone = false

                fun vowelToks() = toks.filter { it.vowel }
                fun mark(key: Char, index: Int) { lastModifierKey = key; lastModifierRawIndex = index }
                fun quOnset() = toks.firstOrNull()?.let { !it.vowel && it.base == 'q' } == true && toks.count { !it.vowel } == 1
                /** The run starts q+u or g+i: that vowel is the onset's once another follows. */
                fun glideOnset(): Boolean {
                    val first = toks.getOrNull(0) ?: return false
                    val glide = toks.getOrNull(1) ?: return false
                    return !first.vowel && glide.vowel && glide.shape == Shape.NONE &&
                        (first.base == 'q' && glide.base == 'u' || first.base == 'g' && glide.base == 'i')
                }
                fun plain(ch: Char, index: Int) {
                    val lo = ch.lowercaseChar()
                    val tok = Tok(lo in vowels, lo).also { it.rawIndices += index; it.upper = ch.isUpperCase() }
                    toks += tok
                    if (!tok.vowel && vowelToks().isNotEmpty()) afterCons = true
                }

                for (i in raw.indices) {
                    val ch = raw[i]
                    val lo = ch.lowercaseChar()
                    if (i in disabled || i >= lockFrom) { plain(ch, i); continue }
                    val vows = vowelToks()
                    val nucleusStarted = vows.isNotEmpty()
                    when {
                        lo == 'w' -> {
                            // The u of qu and the i of gi belong to the onset, coda or not, so the w never lands on them
                            // or counts them: quangw→quăng, giuongwf→giường, giuawx→giữa, gioiws→giới.
                            val own = if (vows.size > 1 && glideOnset()) vows.drop(1) else vows
                            if (!nucleusStarted) {
                                toks += Tok(true, 'u', Shape.HORN).also { it.rawIndices += i; it.upper = ch.isUpperCase() }
                                mark('w', i)
                            } else if (own.map { it.base }.joinToString("").startsWith("uo")) {
                                // uow, uwow, and w after the coda (dduongwf, nguoiwf): both vowels take the horn.
                                if (own[0].shape == Shape.CIRCUMFLEX || own[1].shape == Shape.CIRCUMFLEX) {
                                    structureInvalid = true
                                } else {
                                    own[0].shape = Shape.HORN
                                    own[1].shape = Shape.HORN
                                    own[1].rawIndices += i
                                }
                                mark('w', i)
                            } else if (own[0].shape == Shape.NONE &&
                                own.map { it.base }.joinToString("") in setOf("ua", "oi", "ui", "uu")) {
                                // The horn belongs to the first vowel: nuaw→nưa, troiw→trơi, guiwr→gửi, luuw→lưu.
                                own[0].shape = Shape.HORN; own[0].rawIndices += i; mark('w', i)
                            } else when (val last = own.last()) {
                                else -> when {
                                    last.base == 'a' && last.shape == Shape.NONE -> {
                                        last.shape = Shape.BREVE; last.rawIndices += i; mark('w', i)
                                    }
                                    last.base == 'o' && last.shape == Shape.NONE -> {
                                        last.shape = Shape.HORN; last.rawIndices += i; mark('w', i)
                                    }
                                    last.base == 'u' && last.shape == Shape.NONE -> {
                                        last.shape = Shape.HORN; last.rawIndices += i; mark('w', i)
                                    }
                                    else -> {
                                        structureInvalid = true
                                        toks += Tok(false, 'w').also { it.rawIndices += i; it.upper = ch.isUpperCase() }
                                        afterCons = true
                                    }
                                }
                            }
                        }
                        lo == 'd' && !strokeD && toks.firstOrNull()?.let { !it.vowel && it.base == 'd' } == true &&
                            toks.count { !it.vowel && it.base == 'd' } == 1 -> {
                            // The second d, wherever it comes (dd, dod): the onset d is đ and this key is spent.
                            val first = toks.first()
                            first.base = 'đ'; first.rawIndices += i
                            strokeD = true
                            mark('d', i)
                        }
                        lo == 'd' && !nucleusStarted && toks.lastOrNull()?.let { it.base == 'd' && it.rawIndices.last() == i - 1 } == true -> {
                            // Abbreviations: vndd→vnđ, bdds→bđs.
                            toks.last().base = 'đ'; toks.last().rawIndices += i
                            mark('d', i)
                        }
                        nucleusStarted && toneMark(lo) != 0.toChar() -> {
                            tone = toneMark(lo); toneKeys += i
                            mark(lo, i)
                        }
                        lo == 'z' && tone != 0.toChar() -> { tone = 0.toChar(); toneKeys += i }
                        lo in vowels -> {
                            val lastTok = toks.lastOrNull()
                            val dup = lastTok != null && lastTok.vowel && lastTok.base == lo && !afterCons &&
                                (lastTok.rawIndices.lastOrNull() ?: -1) == i - 1
                            val unmarked = vows.firstOrNull { it.base == lo && it.shape == Shape.NONE }
                            val group = vows.drop(if (quOnset() && vows.size > 1) 1 else 0).map { it.base }.joinToString("") + lo
                            when {
                                dup && lastTok.shape == Shape.NONE && lo in "aeo" -> {
                                    lastTok.shape = Shape.CIRCUMFLEX; lastTok.rawIndices += i
                                    mark(lo, i)
                                }
                                // luu and luwu are on their way to lưu.
                                dup && !(lo == 'u' && vows.size == 1) -> {
                                    structureInvalid = true
                                    toks += Tok(true, lo).also { it.rawIndices += i; it.upper = ch.isUpperCase() }
                                }
                                !dup && unmarked != null && lo in "aeo" && group !in bases -> {
                                    // A late circumflex can precede or follow the tone (tienges, tiengse), and can follow
                                    // a vowel that ends the group (chieue→chiêu, caua→câu, roio→rôi). When the group
                                    // itself is a vowel group (oeo, uyu: ngoefo→ngoèo) the key is the next vowel, below.
                                    if (tone != 0.toChar() && !afterCons) midTone = true
                                    unmarked.shape = Shape.CIRCUMFLEX
                                    unmarked.rawIndices += i
                                    mark(lo, i)
                                }
                                !dup && unmarked != null && (tone != 0.toChar() || (lo in "aeo" && afterCons)) -> {
                                    // A repeated vowel that completes a group (oeo, uyu), or a u/y the tone already
                                    // follows: it is the next vowel, not a mark. After a consonant it breaks the run.
                                    if (afterCons) structureInvalid = true
                                    else if (tone != 0.toChar() && vows.none { it.shape != Shape.NONE }) midTone = true
                                    toks += Tok(true, lo).also { it.rawIndices += i; it.upper = ch.isUpperCase() }
                                }
                                else -> {
                                    // The tone may follow a marked vowel at once (ddeefu→đều, nguowfi→người), and
                                    // now an unmarked one too (chafo→chào): a following vowel after the tone key is
                                    // the next vowel of the nucleus. It stays converted at the word's end only for a
                                    // finished rhyme and never for [MID_TONE_ENGLISH] (finishText); after a consonant
                                    // the syllable is broken (video, over) and the run stays as typed.
                                    if (afterCons) structureInvalid = true
                                    else if (tone != 0.toChar() && vows.none { it.shape != Shape.NONE }) midTone = true
                                    toks += Tok(true, lo).also { it.rawIndices += i; it.upper = ch.isUpperCase() }
                                }
                            }
                        }
                        else -> {
                            toks += Tok(false, lo).also { it.rawIndices += i; it.upper = ch.isUpperCase() }
                            if (nucleusStarted) afterCons = true
                        }
                    }
                }

                val literalText = raw.joinToString("")
                fun done(valid: Boolean, shown: String, restores: Boolean = false, rhymeOk: Boolean = false,
                         nucleus: String = "", coda: String = "") =
                    Parsed(valid, shown, if (valid) toks else emptyList(), toneKeys,
                        lastModifierKey, lastModifierRawIndex, restores, midTone, rhymeOk, nucleus, coda)

                if (structureInvalid && !locked) return done(false, literalText)

                val firstVowel = toks.indexOfFirst { it.vowel }
                if (firstVowel < 0) {
                    // Consonants only: as typed, except dd, which already shows as đ.
                    val onset = toks.map { it.base }.joinToString("")
                    // An abbreviation with đ in it is no onset either, but is what was meant (đc, đt, vnđ).
                    val reads = locked || onset in onsets || 'đ' in onset
                    return done(reads, if (reads) toks.map(::cased).joinToString("") else literalText)
                }
                val onsetToks = toks.subList(0, firstVowel).toMutableList()
                val nucleus = toks.subList(firstVowel, toks.size).takeWhile { it.vowel }.toMutableList()
                val codaToks = toks.drop(firstVowel + nucleus.size)
                var onset = onsetToks.map { it.base }.joinToString("")
                // qu and gi are onsets: the u in quá and the i in già, giờ belong to the onset, not the nucleus,
                // while a lone i or u is the nucleus itself (gì, qú).
                if (onsetToks.size == 1 && nucleus.size > 1 && nucleus[0].shape == Shape.NONE) {
                    when {
                        onset == "q" && nucleus[0].base == 'u' -> {
                            onsetToks += nucleus.removeAt(0); onset = "qu"
                        }
                        onset == "g" && nucleus[0].base == 'i' -> {
                            onsetToks += nucleus.removeAt(0); onset = "gi"
                        }
                    }
                }
                val coda = codaToks.map { it.base }.joinToString("")
                // thuowr→thuở: in an open syllable with an onset, uow horns only the o when just tone keys
                // follow the w (truowngf, huowu and nguoiwf keep both horns: a coda, a following vowel, or
                // a third vowel is present).
                if (!locked && onsetToks.isNotEmpty() && codaToks.isEmpty() && nucleus.size == 2 &&
                    nucleus[0].base == 'u' && nucleus[1].base == 'o' &&
                    nucleus[0].shape == Shape.HORN && nucleus[1].shape == Shape.HORN) {
                    val wIndex = nucleus[1].rawIndices.filter { raw[it].lowercaseChar() == 'w' }.maxOrNull()
                    if (wIndex != null && (wIndex + 1 until raw.size).all { raw[it].lowercaseChar() in "sfrxj" }) {
                        nucleus[0].shape = Shape.NONE
                    }
                }
                // ưo is only ever the start of ươ: nguwoi→ngươi, dduwocj→được.
                if (!locked && nucleus.size >= 2 && nucleus[0].base == 'u' && nucleus[0].shape == Shape.HORN &&
                    nucleus[1].base == 'o' && nucleus[1].shape == Shape.NONE && (nucleus.size == 3 || codaToks.isNotEmpty())) {
                    nucleus[1].shape = Shape.HORN
                }
                val nucleusText = nucleus.joinToString("") { vowelChar(it, 0.toChar()).lowercase() }
                if (!locked && (nucleusText !in nuclei || codaToks.any { it.vowel } || onset !in onsets || coda !in codas ||
                        nucleus.isEmpty() || nucleus.size > 3)) {
                    return done(false, literalText)
                }
                // A qu/gi glide counts with the nucleus too (quyết: uyêt, quýt: uyt), as the extracted rhyme does.
                val rhyme = nucleusText + coda
                val rhymeOk = rhyme in finalRhymes || (onset == "qu" && "u$rhyme" in finalRhymes) ||
                    (onset == "gi" && "i$rhyme" in finalRhymes)
                val toneToken = if (tone != 0.toChar() && nucleus.isNotEmpty())
                    nucleus[toneIndex(nucleus, codaToks.isNotEmpty())] else null
                val out = StringBuilder()
                // Onset tokens in their typed order, the qu/gi glide included among them.
                for (t in onsetToks) out.append(if (t.vowel) vowelChar(t, 0.toChar()) else cased(t))
                for (t in nucleus) out.append(vowelChar(t, if (t === toneToken) tone else 0.toChar()))
                for (t in codaToks) out.append(cased(t))
                // Locked runs whose tokens run past the syllable (a vowel after its coda) still read token by
                // token, in order, so nothing typed after the undo is lost or reordered.
                if (locked && codaToks.any { it.vowel }) {
                    val all = toks.joinToString("") {
                        if (it.vowel) vowelChar(it, if (it === toneToken) tone else 0.toChar()) else cased(it).toString()
                    }
                    return done(true, Normalizer.normalize(all, Normalizer.Form.NFC), rhymeOk = rhymeOk,
                        nucleus = nucleusText, coda = coda)
                }
                val shown = Normalizer.normalize(out.toString(), Normalizer.Form.NFC)
                val restores = !locked && coda in stops && tone != SAC && tone != NANG
                return done(true, shown, restores, rhymeOk, nucleusText, coda)
            }

            private fun cased(t: Tok): Char = if (t.upper) t.base.uppercaseChar() else t.base

            private fun vowelChar(t: Tok, tone: Char): String {
                val marks = StringBuilder()
                when (t.shape) {
                    Shape.CIRCUMFLEX -> marks.append('̂')
                    Shape.BREVE -> marks.append('̆')
                    Shape.HORN -> marks.append('̛')
                    Shape.NONE -> Unit
                }
                if (tone != 0.toChar()) marks.append(tone)
                val base = if (t.upper) t.base.uppercaseChar() else t.base
                return Normalizer.normalize("$base$marks", Normalizer.Form.NFC)
            }

            /** The traditional (UniKey default) tone vowel: a shaped vowel carries it (the last shaped one of
             * ươ is ơ: đường, người), else the pair's own vowel (oa on o open but on a before a coda: hòa,
             * toán; oe→o khỏe, uy→u thúy, ua→u mùa and múa alike). */
            private fun toneIndex(nucleus: List<Tok>, hasCoda: Boolean): Int {
                if (nucleus.size == 1) return 0
                val shaped = nucleus.indices.filter { nucleus[it].shape != Shape.NONE }
                if (shaped.isNotEmpty()) return shaped.last()
                val bases = nucleus.map { it.base }.joinToString("")
                return when (bases) {
                    "oa" -> if (hasCoda) 1 else 0
                    "ua" -> 0
                    "uo" -> 1
                    // oe and uy take the tone on the second vowel before a coda (xoẹt, huỳnh, huýt,
                    // khuýt), on the first open (khỏe, thúy).
                    "oe", "uy" -> if (hasCoda) 1 else 0
                    "ia", "ai", "ao", "au", "ay", "eo", "oi", "ui" -> 0
                    "oai", "oay" -> 1
                    else -> if (nucleus.size == 3) 1
                        else nucleus.indexOfFirst { it.base == 'y' }.let { y ->
                            if (y >= 0) y else nucleus.indexOfFirst { it.base in "aeo" }.let { if (it >= 0) it else 0 }
                        }
                }
            }
        }
    }
}
