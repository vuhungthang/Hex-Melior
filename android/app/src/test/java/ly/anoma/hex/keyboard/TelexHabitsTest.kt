package ly.anoma.hex.keyboard

import java.text.Normalizer
import org.junit.Assert.assertEquals
import org.junit.Test

/** Every Vietnamese rhyme in the ways people really type it, and the words a long text showed going wrong. */
class TelexHabitsTest {
    private fun read(keys: String) = TelexComposer().run { keys.forEach { type(it) }; finishText() }

    private fun check(vararg pairs: Pair<String, String>) =
        assertEquals(pairs.map { "${it.first} ${it.second}" }, pairs.map { "${it.first} ${read(it.first)}" })

    private val rhymes = ("a ai ao au ay ac ach am an ang anh ap at ăc ăm ăn ăng ăp ăt âu ây âc âm ân âng âp ât e eo ec em en eng ep et " +
        "ê êu êch êm ên ênh êp êt i ia iu ich im in inh ip it iêu iêc iêm iên iêng iêp iêt o oi oc om on ong op ot ô ôi ôc ôm ôn " +
        "ông ôp ôt ơ ơi ơm ơn ơp ơt oa oai oay oac oach oan oang oanh oat oăc oăn oăng oăt oe oeo oen oet u ua ui uc um un ung up ut " +
        "ư ưa ưi ưu ưc ưm ưn ưng ưt uâ uây uân uâng uât uê uêch uênh uơ uôi uôc uôm uôn uông uôt ươi ươu ươc ươm ươn ương ươp ươt " +
        "uy uya uyu uynh uyt uych uyên uyêt").split(" ")

    private fun plain(c: Char) = Normalizer.normalize(c.toString(), Normalizer.Form.NFD).first()
    private fun mark(c: Char) = when (c) { 'â' -> "a"; 'ê' -> "e"; 'ô' -> "o"; 'ă', 'ơ', 'ư' -> "w"; else -> "" }

    /** Marks at once, marks at the end of the syllable, and the w of ươ typed once or twice. */
    private fun spellings(rhyme: String): Set<String> {
        val atOnce = rhyme.map { "${plain(it)}${mark(it)}" }.joinToString("")
        val atEnd = rhyme.map(::plain).joinToString("") + rhyme.map(::mark).filter { it.isNotEmpty() }.distinct().joinToString("")
        val out = mutableSetOf(atOnce, atEnd)
        if ("ươ" in rhyme) out += listOf(atOnce.replace("uwow", "uow"), atOnce.replace("uwow", "uwo"))
        return out
    }

    @Test fun everyRhymeReadsTheSameInEveryHabit() {
        val wrong = mutableListOf<String>()
        for (rhyme in rhymes) for (keys in spellings(rhyme)) {
            val stop = rhyme.last() in "cpt" || rhyme.endsWith("ch")
            for (tone in if (stop) "sj" else "sfrxj") {
                val expected = read("t" + spellings(rhyme).first() + tone)
                val bare = Normalizer.normalize(expected, Normalizer.Form.NFD).filter { it !in "\u0301\u0300\u0309\u0303\u0323" }
                if (Normalizer.normalize(bare, Normalizer.Form.NFC) != "t$rhyme") wrong += "t$rhyme+$tone=$expected"
                val got = read("t$keys$tone")
                if (got != expected) wrong += "t$keys$tone=$got, not $expected"
            }
            if (!stop && read("t$keys") != "t$rhyme") wrong += "t$keys=${read("t$keys")}"
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun commonWordsFromALongText() = check(
        "luwu" to "lưu", "luuw" to "lưu", "huwux" to "hữu", "huuwx" to "hữu", "cuwus" to "cứu", "buwu" to "bưu", "LUWU" to "LƯU",
        "chieuef" to "chiều", "chieeuf" to "chiều", "chieufe" to "chiều", "cauaj" to "cậu", "Thayaf" to "Thầy", "roiof" to "rồi",
        "troiwf" to "trời", "nuawx" to "nữa", "guiwr" to "gửi", "ddeefu" to "đều", "nguowfi" to "người", "nguwowfi" to "người",
        "roofi" to "rồi", "mowsi" to "mới", "caaju" to "cậu", "dduwocj" to "được", "thuowr" to "thuở", "quawcj" to "quặc",
        "khuyur" to "khuỷu", "ngoaof" to "ngoào", "quyeenr" to "quyển", "gif" to "gì", "gieengs" to "giếng", "Kroong" to "Krông", "Lawks" to "Lắk")

    @Test fun aLateHornOrBreveSkipsTheGlideOfGiAndQu() = check(
        "giuongwf" to "giường", "giuowngf" to "giường", "giuwowngf" to "giường", "giuongfw" to "giường", "Giuongwf" to "Giường",
        "giuawx" to "giữa", "giuwax" to "giữa", "giuaxw" to "giữa", "gioiws" to "giới", "giowis" to "giới",
        "giuowng" to "giương", "giuowj" to "giuợ", "giaw" to "giă", "giawtj" to "giặt", "giatwj" to "giặt", "giow" to "giơ",
        "giowf" to "giờ", "quangw" to "quăng", "quanwj" to "quặn", "quawnj" to "quặn", "quatws" to "quắt", "QUANGW" to "QUĂNG",
        "quow" to "quơ", "quowr" to "quở", "quaw" to "quă", "guiwr" to "gửi", "giuongww" to "giuongw", "quangww" to "quangw")

    @Test fun deletingBackToQuLeavesNoToneKey() {
        for (keys in listOf("quanwj", "quawnj", "quyeets", "quas", "quowr")) {
            val composer = TelexComposer()
            keys.forEach { composer.type(it) }
            while (composer.text.length > 2) composer.backspace()
            assertEquals(keys, "qu", composer.text)
            composer.type('a')
            assertEquals(keys, "qua", composer.text)
        }
    }

    @Test fun openEoWithTheToneInTheMiddle() = check(
        "dero" to "dẻo", "kero" to "kẻo", "trero" to "trẻo", "sejo" to "sẹo", "ddexo" to "đẽo", "hero" to "hero", "nero" to "nero",
        "zero" to "zero")

    @Test fun abbreviationsKeepTheirStrokedD() = check(
        "ddc" to "đc", "DDT" to "ĐT", "vndd" to "vnđ", "VNDD" to "VNĐ", "BDDS" to "BĐS", "ddk" to "đk", "ko" to "ko", "dc" to "dc",
        "mn" to "mn", "vs" to "vs", "dddc" to "ddc")

    @Test fun englishWordsStayAsTyped() {
        for (word in ("boss pass Miss less class glass staff password Password PASSWORD message office coffee tomorrow different error tour queue user taxi rose visa sofa " +
            "house email meeting deadline Facebook wifi laptop Windows address business website test best post door www deep book " +
            "eye view new review video audio data-free menu house museum base case use used").replace("-free", "x").split(" "))
            if (word != "datax") assertEquals(word, read(word))
        // Typing the tone key twice on purpose still gives one letter.
        check("usser" to "user", "off" to "of", "ass" to "as", "asssus" to "assus")
    }
}
