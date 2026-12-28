package ly.anoma.hex.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer

/** Hex Melior's Telex engine (the Tiếng Việt layout): marks, tones, free order, traditional tone placement,
 * undo by repeating a key, English words that are no Vietnamese syllable, case, backspace and NFC. */
class TelexComposerTest {
    private fun typed(keys: String): String = TelexComposer().let { c -> keys.fold("") { _, ch -> c.type(ch) } }

    private fun sequence(keys: String): List<String> {
        val c = TelexComposer()
        return keys.map { c.type(it) }
    }

    @Test fun lateCircumflexBeforeTone() {
        for ((keys, expected) in mapOf("tienges" to "tiếng", "khongo" to "không",
            "tuanaf" to "tuần", "vietej" to "việt", "TIENGES" to "TIẾNG")) {
            assertEquals(keys, expected, typed(keys))
        }
    }

    @Test fun backspaceCannotResurrectReplacedOrClearedToneKeys() {
        for (keys in listOf("asz", "asf", "asfz", "aasz", "arxj")) {
            val composer = TelexComposer()
            keys.forEach { composer.type(it) }
            assertEquals(keys, "", composer.backspace())
            assertTrue(composer.isEmpty)
        }
    }

    @Test fun marks() {
        assertEquals("â", typed("aa"))
        assertEquals("ê", typed("ee"))
        assertEquals("ô", typed("oo"))
        assertEquals("ố", typed("oos"))
        assertEquals("ă", typed("aw"))
        assertEquals("ơ", typed("ow"))
        assertEquals("ư", typed("uw"))
        assertEquals("đ", typed("dd"))
        assertEquals("ư", typed("w"))
        assertEquals("bắt", typed("bawts"))
        assertEquals("đi", typed("ddi"))
        // A lone w is ư after an onset too.
        assertEquals("tư", typed("tw"))
        assertEquals("ngư", typed("ngw"))
    }

    @Test fun tonesOnOneVowel() {
        assertEquals("á", typed("as"))
        assertEquals("à", typed("af"))
        assertEquals("ả", typed("ar"))
        assertEquals("ã", typed("ax"))
        assertEquals("ạ", typed("aj"))
        // z removes the tone; another tone key changes it.
        assertEquals(listOf("h", "ho", "hoa", "hòa", "hoa"), sequence("hoafz"))
        assertEquals("hóa", typed("hoafs"))
        assertEquals("hoa", typed("hoasz"))
    }

    @Test fun freeOrderMarksAndTonesMayComeLater() {
        assertEquals("tiếng", typed("tieengs"))
        assertEquals("tiếng", typed("tieesng"))
        assertEquals("tiếng", typed("tiengse"))
        assertEquals("đường", typed("dduowngf"))
        assertEquals("dường", typed("duwowngf"))
        assertEquals("đường", typed("dduongwf"))
        assertEquals("đo", typed("dod"))
        assertEquals("người", typed("nguwowif"))
        assertEquals("người", typed("nguoiwf"))
        assertEquals("trường", typed("truowngf"))
        assertEquals("ươ", typed("uow"))
        assertEquals("ươ", typed("uwow"))
    }

    @Test fun traditionalTonePlacementWithQuAndGiOnsets() {
        assertEquals("quá", typed("quas"))
        assertEquals("già", typed("giaf"))
        assertEquals("gì", typed("gif"))
        assertEquals("giờ", typed("giowf"))
        assertEquals("quyết", typed("quyeets"))
        assertEquals("mùa", typed("muaf"))
        assertEquals("toán", typed("toans"))
        assertEquals("thuyền", typed("thuyeenf"))
        assertEquals("uống", typed("uoongs"))
        // The traditional style: hòa, thúy, khỏe.
        assertEquals("hòa", typed("hoaf"))
        assertEquals("thúy", typed("thuys"))
        assertEquals("khỏe", typed("khoer"))
        // Letters added later move the tone to its correct vowel.
        val c = TelexComposer()
        for (ch in "hoaf") c.type(ch)
        assertEquals("hoàn", c.type('n'))
    }

    /** The tone key right after any vowel of the nucleus reads the same as at the syllable's end, in every
     * case, with qu/gi onsets, three-vowel groups and marks before or after the tone. */
    @Test fun toneKeyAfterAnyVowelReadsTheSameAsAtTheEnd() {
        val table = mapOf(
            "chafo" to "chào", "phari" to "phải", "goji" to "gọi", "nafy" to "này", "cura" to "của",
            "baro" to "bảo", "aso" to "áo", "dajo" to "dạo", "laji" to "lại",
            // Tone after the first or a middle vowel of a three-vowel group (ngoefo beside ngoeof).
            "ngoefo" to "ngoèo", "ngofeo" to "ngoèo", "ngoeof" to "ngoèo",
            "toasi" to "toái", "toais" to "toái", "oasi" to "oái",
            // qu and gi onsets: the tone may follow the glide vowel too.
            "qusa" to "quá", "gifa" to "già", "gifow" to "giờ", "quyseet" to "quyết", "qusyeet" to "quyết", "qusyt" to "quýt",
            // Marks before or after the mid tone (busoonf: tone after u, then ôo, then huyền).
            "busoonf" to "buồn", "buoonf" to "buồn", "khuyru" to "khuỷu", "yseeu" to "yếu",
            "CHAFO" to "CHÀO", "Chafo" to "Chào", "ASO" to "ÁO", "LAJI" to "LẠI", "NAFY" to "NÀY", "Cura" to "Của",
        )
        for ((keys, expected) in table) assertEquals(keys, expected, finished(keys))
        // Live, the mid-tone run already reads converted, exactly as tone-last does.
        assertEquals("chào", typed("chafo"))
        assertEquals("phải", typed("phari"))
    }

    /** English words that a mid tone key would corrupt end as typed: finished-rhyme gate (user, use, sure,
     * music, museum, were) and the collision list (taxi, rose, more, lose, visa, sofa, here, oreo), whose
     * tone-last spellings still give the Vietnamese syllable. these→thế stays Vietnamese. */
    @Test fun midToneEnglishWordsEndAsTyped() {
        for (word in listOf("user", "taxi", "rose", "base", "case", "use", "used", "sure", "more", "here",
            "were", "very", "video", "music", "visa", "over", "area", "series", "easy", "issue", "house",
            "course", "sofa", "museum", "oreo")) {
            assertEquals(word, finished(word))
        }
        // Live they show converted (like test below); only the word's end restores them.
        assertEquals("tãi", typed("taxi"))
        assertEquals("uẻ", typed("user"))
        assertEquals("hể", typed("here"))
        assertEquals("tãi", finished("taix"))
        assertEquals("róe", finished("roes"))
        assertEquals("vía", finished("vias"))
        assertEquals("sòa", finished("soaf"))
        assertEquals("hể", finished("heer"))
        assertEquals("thế", finished("these"))
    }

    /** Open oe: only the oe syllables in use stay converted for a mid tone; every other onset goes back
     * as typed at the word's end (those, nose, pose, hose, chose, core, bore, sore, tore, gore, lore, dose),
     * and lose stays English even though lóe is kept (loes, tone-last, still gives lóe). */
    @Test fun oeRhymeKeepsOnlyTheSyllablesInUse() {
        val kept = mapOf(
            "khore" to "khỏe", "khose" to "khóe", "khofe" to "khòe", "xofe" to "xòe", "hofe" to "hòe",
            "hoje" to "họe", "lofe" to "lòe", "nhofe" to "nhòe", "nhoje" to "nhọe", "tofe" to "tòe",
            "tose" to "tóe", "chofe" to "chòe", "ngofe" to "ngòe", "ngose" to "ngóe", "loes" to "lóe",
            "KHORE" to "KHỎE")
        for ((keys, expected) in kept) assertEquals(keys, expected, finished(keys))
        for (word in listOf("those", "nose", "pose", "hose", "chose", "sore", "core", "bore", "tore", "gore",
            "lore", "fore", "dose", "doxe", "rose", "more", "lose", "loses", "losers")) {
            assertEquals(word, finished(word))
        }
        assertEquals("tóe", typed("tose"))
    }

    /** Open eo likewise: béo, kéo, mèo, kẹo and nghèo stay, but hero (and eros, nero) go back as typed. */
    @Test fun eoRhymeKeepsOnlyTheSyllablesInUse() {
        val kept = mapOf(
            "heso" to "héo", "beso" to "béo", "keso" to "kéo", "mejo" to "mẹo", "kejo" to "kẹo",
            "nghefo" to "nghèo", "ddefo" to "đèo", "befo" to "bèo", "kefo" to "kèo", "mefo" to "mèo",
            "lefo" to "lèo", "leso" to "léo", "kheso" to "khéo", "treso" to "tréo", "trefo" to "trèo",
            "chefo" to "chèo", "cheso" to "chéo", "ghejo" to "ghẹo", "nheso" to "nhéo", "xefo" to "xèo",
            "xeso" to "xéo", "meof" to "mèo")
        for ((keys, expected) in kept) assertEquals(keys, expected, finished(keys))
        for (word in listOf("hero", "eros", "nero", "zero")) assertEquals(word, finished(word))
        assertEquals("hẻo", typed("hero"))
    }

    /** The other split rhymes: common English words and names whose Vietnamese reading is no common
     * syllable end as typed (axis, basis, paris, nora, sara, casa, busy, virus, oasis, major, mary, lisa,
     * koran, trojan, moron, bosom, refer, defer, reset, verse, mere, defuse, reuse, giraffe, tariff),
     * while a common Vietnamese reading stays (sari, mira, aura, laura, gary, vary, quasi, terse, beset,
     * defend, boson, these, there). */
    @Test fun splitRhymeEnglishCollisionsEndAsTyped() {
        for (word in listOf("axis", "basis", "paris", "nora", "sara", "casa", "lara", "busy", "bury", "virus",
            "oasis", "major", "mary", "lisa", "koran", "trojan", "moron", "bosom", "refer", "defer", "reset",
            "verse", "mere", "defuse", "reuse", "giraffe", "tariff", "deferral", "hoary", "rosary")) {
            assertEquals(word, finished(word))
        }
        val kept = mapOf(
            "sari" to "sải", "mira" to "mỉa",
            "these" to "thế", "there" to "thể", "neseu" to "nếu", "ddefeu" to "đều")
        for ((keys, expected) in kept) assertEquals(keys, expected, finished(keys))
    }

    /** The spellings that must keep working, mid tone and all capitals included. */
    @Test fun midToneSpellingsThatMustKeepWorking() {
        val table = mapOf(
            "chafo" to "chào", "phari" to "phải", "goji" to "gọi", "nafy" to "này", "cura" to "của",
            "baro" to "bảo", "aso" to "áo", "dajo" to "dạo", "laji" to "lại", "khore" to "khỏe",
            "xofe" to "xòe", "hofe" to "hòe", "lofe" to "lòe", "nhofe" to "nhòe", "nguwfoi" to "người",
            "mufa" to "mùa", "musa" to "múa", "hoja" to "họa", "thus y" to "thúy", "quyr" to "quỷ",
            "giaso" to "giáo", "giari" to "giải", "giowsi" to "giới", "khoasi" to "khoái",
            "ngoasi" to "ngoái", "ngoafi" to "ngoài", "heso" to "héo", "beso" to "béo", "keso" to "kéo",
            "mejo" to "mẹo", "CHAFO" to "CHÀO", "PHARI" to "PHẢI", "GOJI" to "GỌI", "NAFY" to "NÀY",
            "CURA" to "CỦA", "BARO" to "BẢO", "ASO" to "ÁO", "DAJO" to "DẠO", "LAJI" to "LẠI",
            "KHORE" to "KHỎE", "XOFE" to "XÒE", "HOFE" to "HÒE", "LOFE" to "LÒE", "NHOFE" to "NHÒE",
            "MUSA" to "MÚA", "HOJA" to "HỌA", "THUSY" to "THÚY", "GIASO" to "GIÁO", "GIARI" to "GIẢI",
            "HESO" to "HÉO", "BESO" to "BÉO", "KESO" to "KÉO", "MEJO" to "MẸO")
        for ((keys, expected) in table) assertEquals(keys, expected, finished(keys.replace(" ", "")))
    }

    /** Undo, z and Backspace around a mid tone behave as they do for a tone at the end. */
    @Test fun midToneUndoZAndBackspace() {
        // Repeating the tone key right after it undoes it and locks the run literal.
        assertEquals("chaf", typed("chaff"))
        // z removes a mid tone, leaving the plain syllable.
        assertEquals(listOf("c", "ch", "cha", "chà", "chào", "chao"), sequence("chafoz"))
        assertEquals("chao", finished("chafoz"))
        // Backspace takes the vowel after the tone first and keeps the tone on the vowel that remains.
        val c = TelexComposer()
        for (ch in "chafo") c.type(ch)
        assertEquals("chà", c.backspace())
        assertEquals("chào", c.type('o'))
        val g = TelexComposer()
        for (ch in "goji") g.type(ch)
        assertEquals("gọ", g.backspace())
        assertEquals("g", g.backspace())
    }

    @Test fun repeatingAMarkOrToneKeyUndoesItAndTheRunStaysLiteral() {
        assertEquals("as", typed("ass"))
        assertEquals("aa", typed("aaa"))
        assertEquals("dd", typed("ddd"))
        assertEquals("aw", typed("aww"))
        assertEquals("uw", typed("uww"))
        assertEquals("baj", typed("bajj"))
        assertEquals("âf", typed("aaff"))
        assertEquals("ôs", typed("ooss"))
        assertEquals("w", typed("ww"))
        // The undo press is spent (as in aaa→aa), so a third w types literally after the restored one.
        assertEquals("ww", typed("www"))
        // The undo key itself is spent, earlier marks stay, and the rest of the run is literal.
        assertEquals(listOf("a", "á", "as", "asa"), sequence("assa"))
        assertEquals("aas", typed("aaas"))
        assertEquals("test", typed("tesst"))
    }

    /** The frozen combined exam's table A: every entry must match. */
    @Test fun frozenExamTableA() {
        val table = mapOf(
            "bas" to "bá", "baf" to "bà", "bar" to "bả", "bax" to "bã", "baj" to "bạ",
            "kys" to "ký", "kyf" to "kỳ",
            "aas" to "ấ", "aaf" to "ầ", "aar" to "ẩ", "aax" to "ẫ", "aaj" to "ậ",
            "ees" to "ế", "eej" to "ệ", "oox" to "ỗ",
            "aws" to "ắ", "awj" to "ặ", "owf" to "ờ", "owr" to "ở", "uwx" to "ữ", "uwj" to "ự",
            "ddi" to "đi", "ddaf" to "đà", "ddong" to "đong",
            "tieengs" to "tiếng", "tieesng" to "tiếng", "tiengse" to "tiếng",
            "dduongwf" to "đường", "dduowngf" to "đường", "duwowngf" to "dường",
            "nguoiwf" to "người", "nguwowif" to "người", "dod" to "đo", "doid" to "đoi",
            "hoaf" to "hòa", "hoanf" to "hoàn", "hoafn" to "hoàn",
            "quas" to "quá", "quyts" to "quýt", "quyeets" to "quyết", "quyeenf" to "quyền",
            "gif" to "gì", "gin" to "gin", "giaf" to "già", "giowf" to "giờ", "giowr" to "giở",
            "gieengs" to "giếng", "muaf" to "mùa", "muas" to "múa",
            "toans" to "toán", "thuys" to "thúy", "tuyf" to "tùy", "khoer" to "khỏe",
            "thuyeenf" to "thuyền", "tuyeets" to "tuyết", "luyeenj" to "luyện",
            "tays" to "táy", "baos" to "báo", "meof" to "mèo", "nuis" to "núi",
            "tieenf" to "tiền", "tieeps" to "tiếp", "tuaanf" to "tuần", "xuaan" to "xuân",
            "toaanf" to "toần", "ngoan" to "ngoan", "coongs" to "cống", "buoonf" to "buồn",
            "canhs" to "cánh", "langf" to "làng", "cumf" to "cùm", "muoons" to "muốn",
            "huees" to "huế", "oays" to "oáy", "khuya" to "khuya", "khuyur" to "khuỷu",
            "ngoawnf" to "ngoằn", "ngoeof" to "ngoèo", "xoong" to "xông",
            "ddawks" to "đắk", "thuowr" to "thuở", "yeen" to "yên",
            "nguyeenf" to "nguyền", "nguyeenx" to "nguyễn", "huyeenf" to "huyền",
            "chuyeenj" to "chuyện", "truowngf" to "trường", "thuowngf" to "thường",
            "khoais" to "khoái", "uowngs" to "ướng", "uoongs" to "uống",
            "ruwowuj" to "rượu", "huowu" to "hươu",
        )
        for ((keys, expected) in table) assertEquals(keys, expected, typed(keys))
    }

    /** Table C: as typed at the word's end. deep and book show converted live and restore at the end. */
    @Test fun frozenExamTableCEndsAsTyped() {
        for (word in listOf("windows", "email", "meeting", "software", "google", "facebook", "class",
            "address", "need", "good", "zoom", "order", "cofee")) {
            assertEquals(word, typed(word))
        }
        // coffee's tone key repeats: the undo spends it, so it ends cofee (either spelling is accepted).
        assertEquals("cofee", typed("coffee"))
        val deep = TelexComposer()
        for (ch in "deep") deep.type(ch)
        assertEquals("dêp", deep.text)
        assertEquals("deep", deep.finishText())
        val book = TelexComposer()
        for (ch in "book") book.type(ch)
        assertEquals("book", book.finishText())
        val soft = TelexComposer()
        for (ch in "soft") soft.type(ch)
        assertEquals("sòt", soft.text)
        assertEquals("soft", soft.finishText())
    }

    @Test fun englishWordsThatAreNoVietnameseSyllableStayAsTyped() {
        for (word in listOf("windows", "email", "meeting", "software", "google", "facebook", "class")) {
            assertEquals(word, typed(word))
        }
        // test converts live (tét: plain e under sắc) and only goes back to as typed at the word's end.
        assertEquals(listOf("t", "te", "té", "tét"), sequence("test"))
        val test = TelexComposer()
        for (ch in "test") test.type(ch)
        assertEquals("test", test.finishText())
        // Real Vietnamese in its marked or multi-vowel spellings is never caught by that rule.
        assertEquals("tết", typed("teets"))
        assertEquals("tiếng", typed("tieesng"))
        assertEquals("sách", typed("sachs"))
    }

    @Test fun caseFollowsTheLettersAsTyped() {
        assertEquals("Đây", typed("DDaay"))
        assertEquals("ĐÀ", typed("DDAF"))
        assertEquals("Đắk", typed("Ddawks"))
        assertEquals("Tiếng", typed("Tieengs"))
        assertEquals("VIỆT", typed("VIEEJT"))
        assertEquals("VIỆT", typed("VIEETJ"))
        assertEquals("Ấ", typed("Aas"))
        assertEquals("Đất", typed("Ddaats"))
        assertEquals("HÒA", typed("HOAF"))
        assertEquals("Đi", typed("Ddi"))
    }

    @Test fun backspaceRemovesOneVisibleCharacter() {
        val c = TelexComposer()
        for (ch in "tieesng") c.type(ch)
        assertEquals("tiếng", c.text)
        assertEquals("tiến", c.backspace())
        assertEquals("tiếng", c.type('g'))
        // The same syllable typed with its tone last loses its coda first too.
        assertEquals("tiến", typed("tieengs").let { t ->
            val d = TelexComposer()
            for (ch in "tieengs") d.type(ch)
            assertEquals("tiếng", t)
            d.backspace().orEmpty()
        })
        // A marked vowel is one visible character: backspace takes both its keys.
        val e = TelexComposer()
        e.type('a'); e.type('a')
        assertEquals("", e.backspace())
        assertNull(e.backspace())
        // Removing the vowel that carries the tone moves the tone to the vowel that remains.
        val f = TelexComposer()
        for (ch in "hoaf") f.type(ch)
        assertEquals("hò", f.backspace())
        assertEquals("hòn", f.type('n'))
        // With no vowel left to carry it, the tone key goes with the vowel.
        val a = TelexComposer()
        for (ch in "aas") a.type(ch)
        assertEquals("ấ", a.text)
        assertEquals("", a.backspace())
        assertNull(a.backspace())
        // And in a run read literally, backspace takes the last letter typed.
        val g = TelexComposer()
        for (ch in "test") g.type(ch)
        assertEquals("té", g.backspace())
        assertEquals("t", g.backspace())
    }

    /** Correction 1: oo→ô always, exactly like aa and ee. */
    @Test fun correction1OoIsAlwaysCircumflex() {
        val table = mapOf(
            "khoong" to "không", "tooi" to "tôi", "coong" to "công", "ddoongf" to "đồng",
            "hoom" to "hôm", "toots" to "tốt", "moojt" to "một", "noois" to "nối",
            "xoong" to "xông", "xooong" to "xoong", "ooo" to "oo",
        )
        for ((keys, expected) in table) assertEquals(keys, expected, typed(keys))
        // English words that are valid Vietnamese shapes may convert; these still end as typed.
        assertEquals("tô", typed("too"))
        for (word in listOf("good", "need", "zoom")) assertEquals(word, typed(word))
        val door = TelexComposer()
        for (ch in "door") door.type(ch)
        assertEquals("dổ", door.text)
        assertEquals("door", door.finishText())
        val book = TelexComposer()
        for (ch in "book") book.type(ch)
        assertEquals("book", book.finishText())
    }

    /** Correction 2: a tone before a final stop converts; only test, best, post (and door, www) restore
     * at the word's end, while rest, list, host and cost keep their Vietnamese readings. */
    @Test fun correction2ToneBeforeAStopConverts() {
        val table = mapOf(
            "hojc" to "học", "casc" to "các", "mootj" to "một", "moojt" to "một",
            "vieejt" to "việt", "ddepj" to "đẹp", "ddejp" to "đẹp", "nuwowsc" to "nước",
            "thicsh" to "thích", "thisch" to "thích", "bieest" to "biết", "tesst" to "test",
        )
        for ((keys, expected) in table) assertEquals(keys, expected, typed(keys))
        for ((word, live) in mapOf("test" to "tét", "best" to "bét", "post" to "pót", "www" to "ww")) {
            val c = TelexComposer()
            for (ch in word) c.type(ch)
            assertEquals("$word live", live, c.text)
            assertEquals("$word end", word, c.finishText())
        }
        assertEquals("rét", typed("rest"))
        assertEquals("lít", typed("list"))
        assertEquals("hót", typed("host"))
        assertEquals("cót", typed("cost"))
    }

    /** Correction 3 (second examiner, item 7): oe/uy before a coda take the tone on the second vowel. */
    @Test fun correction7OeUyBeforeACoda() {
        assertEquals("xoẹt", typed("xoetj"))
        assertEquals("xoẹt", typed("xoejt"))
        assertEquals("huỳnh", typed("huynhf"))
        assertEquals("huỳnh", typed("huyfnh"))
        assertEquals("huýt", typed("huyts"))
        assertEquals("huýt", typed("huyst"))
        assertEquals("khuýt", typed("khuyts"))
        // Open syllables unchanged.
        assertEquals("khỏe", typed("khoer"))
        assertEquals("thúy", typed("thuys"))
    }

    /** Correction 4 (item 8): after qu the w horns only the o. */
    @Test fun correction8Quow() {
        assertEquals("quơ", typed("quow"))
        assertEquals("quờ", typed("quowf"))
    }

    @Test fun sentenceTypedKeyByKeyWithSpaces() {
        val keys = "Hoom nay tooi khoong ddi hocj, chungs ta ddi uoongs caf phee nhes."
        val word = TelexComposer()
        val out = StringBuilder()
        for (ch in keys) {
            if (ch.isLetter()) word.type(ch) else {
                out.append(word.finishText()); word.reset(); out.append(ch)
            }
        }
        out.append(word.finishText())
        assertEquals("Hôm nay tôi không đi học, chúng ta đi uống cà phê nhé.", out.toString())
        assertTrue(Normalizer.isNormalized(out.toString(), Normalizer.Form.NFC))
    }

    /** Common Vietnamese syllables, each typed tone-last and tone-right-after-the-vowel
     * (the keys generated from the syllable's own letters, marks and tone by [telexKeys]). */
    @Test fun commonSyllablesTypeInBothTonePositions() {
        val syllables = COMMON.split(" ").distinct()
        assertTrue("only ${syllables.size} syllables", syllables.size >= 40)
        for (syllable in syllables) {
            for (afterVowel in listOf(false, true)) {
                val keys = telexKeys(syllable, afterVowel)
                assertEquals("$syllable as $keys", syllable, finished(keys))
            }
        }
    }

    /** The run typed [keys], read at its word's end. */
    private fun finished(keys: String): String {
        val c = TelexComposer()
        for (ch in keys) c.type(ch)
        return c.finishText()
    }

    /** Telex keys for one Vietnamese [syllable]: đ→dd, a doubled or w-shaped vowel for its mark, plain
     * letters as they stand, and its tone key last, or right after the last vowel when [afterVowel]. */
    private fun telexKeys(syllable: String, afterVowel: Boolean): String {
        var tone = 0.toChar()
        val parts = ArrayList<Pair<String, Boolean>>()
        for (ch in syllable) {
            val decomposed = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)
            val base = decomposed[0]
            val marks = decomposed.drop(1)
            for (mark in marks) {
                val key = when (mark) {
                    '́' -> 's'; '̀' -> 'f'; '̉' -> 'r'; '̃' -> 'x'; '̣' -> 'j'
                    else -> 0.toChar()
                }
                if (key != 0.toChar()) tone = key
            }
            val keys = when {
                base == 'đ' -> "dd"
                base in "aeiouy" -> base.toString() + when {
                    marks.contains('̂') -> base.toString()
                    marks.contains('̆') -> "w"
                    marks.contains('̛') -> "w"
                    else -> ""
                }
                else -> base.toString()
            }
            parts += keys to (base in "aeiouy")
        }
        if (tone == 0.toChar()) return parts.joinToString("") { it.first }
        val out = StringBuilder()
        var inserted = false
        val lastVowel = parts.indexOfLast { it.second }
        for ((index, part) in parts.withIndex()) {
            out.append(part.first)
            if (afterVowel && index == lastVowel) { out.append(tone); inserted = true }
        }
        if (!inserted) out.append(tone)
        return out.toString()
    }

    private companion object {
        /** Common Vietnamese syllables for [commonSyllablesTypeInBothTonePositions]. */
        val COMMON = "a bả chi chá chó chạy chịnh cua cù cọc gan giun giạy gán hang hun huýt huỳnh hì hù hạo hỉ học hử khiếu khu khào khìn không khúng khẹ khứ kìa là lạy nghét ngoam ngoạn quơ quờ xoẹt è điệt đèn đúc đắn đống ặ".trimIndent()
    }

    /** Final integration step 3: English wins at the word's end, in any letter case, for these exact
     * keys (which converted before); the tone-last Vietnamese spellings keep working, and sari, mira,
     * these and there keep their Vietnamese reading. USA became ÚA, Boris became Bói before this. */
    @Test fun exactEnglishKeysWinAtWordEndInAnyCase() {
        for (word in listOf("usa", "ira", "ifa", "laura", "gary", "vary", "aura", "torso",
            "boris", "quasi", "terse", "beset", "boson", "afro", "bursa", "defend", "defends",
            "boron", "ursa")) {
            assertEquals(word, finished(word))
        }
        assertEquals("USA", finished("USA"))
        assertEquals("Usa", finished("Usa"))
        assertEquals("usa", finished("usa"))
        assertEquals("Boris", finished("Boris"))
        // Corrected list mistakes: tỏi (garlic) and ủi are common Vietnamese words, so the lower-case
        // keys stay Vietnamese; only the exact all-capitals URI (the technical term) stays as typed.
        assertEquals("tỏi", finished("tori"))
        assertEquals("Tỏi", finished("Tori"))
        assertEquals("ủi", finished("uri"))
        assertEquals("URI", finished("URI"))
        assertEquals("BORIS", finished("BORIS"))
        assertEquals("LaUrA", finished("LaUrA"))
        // Tone key last: the Vietnamese syllable still wins.
        assertEquals("úa", finished("uas"))
        assertEquals("ủi", finished("uir"))
        assertEquals("bối", finished("boois"))
        assertEquals("gảy", finished("gayr"))
        assertEquals("vảy", finished("vayr"))
        assertEquals("tói", finished("tois"))
        assertEquals("tổi", finished("tooir"))
        // Vietnamese keeps these four.
        assertEquals("sải", finished("sari"))
        assertEquals("mỉa", finished("mira"))
        assertEquals("thế", finished("these"))
        assertEquals("thể", finished("there"))
    }

    /** The spellings that must keep working after the step-3 change: Vietnamese mid-tone words live,
     * and the familiar English words still end as typed. */
    @Test fun mustKeepWorkingSpellingsAfterExactEnglishWins() {
        val vietnamese = mapOf(
            "chafo" to "chào", "phari" to "phải", "goji" to "gọi", "nafy" to "này", "cura" to "của",
            "baro" to "bảo", "khore" to "khỏe", "xofe" to "xòe", "ngafy" to "ngày", "vafo" to "vào",
            "nosi" to "nói", "giori" to "giỏi", "giari" to "giải", "khuyru" to "khuỷu",
            "ngoefo" to "ngoèo", "quaju" to "quạu")
        for ((keys, expected) in vietnamese) assertEquals(keys, expected, typed(keys))
        for (word in listOf("those", "nose", "core", "hero", "taxi", "user", "video", "music",
            "using", "basic", "virus", "person", "coffee", "password", "different")) {
            assertEquals(word, finished(word))
        }
    }

    @Test fun outputIsNfc() {
        for (keys in listOf("tieengs", "dduowngf", "nguwowif", "truowngf", "Ddaats", "VIEETJ", "uoongs")) {
            assertTrue("$keys -> ${typed(keys)}", Normalizer.isNormalized(typed(keys), Normalizer.Form.NFC))
        }
    }
}
