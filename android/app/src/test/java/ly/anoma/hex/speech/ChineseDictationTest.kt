package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class ChineseDictationTest {
    private fun format(text: String, style: Style, clean: Boolean = true) = SpokenText.format(text,
        SpeechOptions(style, DictationLanguage.Chinese, clean = clean, translate = false, formatLists = true, spokenPunctuation = true))

    @Test fun chineseIsAbsentFromPickersModelsAndSpaceSwitching() {
        val zh = DictationLanguage.Chinese
        val en = DictationLanguage.English
        val vi = DictationLanguage.Vietnamese
        assertNull(DictationLanguage.matching("zh"))
        assertEquals(DictationLanguage.entries - zh, DictationLanguage.available)
        assertEquals(DictationLanguage.available, DictationLanguage.recentFirst(listOf(zh)))
        for (model in SpeechId.entries) assertEquals(false, zh in model.dictationLanguages())
        assertEquals(vi, DictationLanguage.nextChosen(listOf(en, zh, vi), en))
        assertNull(DictationLanguage.nextChosen(listOf(en, zh), en))
        assertEquals(listOf(en, vi), DictationLanguage.orderedChosen(listOf(en, zh, vi), zh))
    }

    @Test fun automaticSkipsChineseOnAChinesePhone() {
        val en = DictationLanguage.English
        assertEquals(DictationLanguage.German, DictationLanguage.automatic(null, listOf("zh", "de")))
        assertEquals(en, phoneLanguage(null, null, listOf(Locale.TRADITIONAL_CHINESE)).spoken)
        val fresh = DictationLanguage.freshChosen(listOf(DictationLanguage.Chinese))
        assertEquals(listOf(en), fresh)
        assertEquals(en, phoneLanguageForChosen(fresh, en, listOf(Locale.SIMPLIFIED_CHINESE)).spoken)
    }

    @Test fun chineseTextKeepsItsWordsAndPunctuation() {
        assertEquals("我明天去北京开会。", format("我明天去北京开会", Style.Polished))
        assertEquals("你今天来吗？", format("你今天来吗？", Style.Polished))
        assertEquals("用iPhone发邮件。", format("用iPhone发邮件", Style.Polished))
        assertEquals("好的，明天见", format("好的，明天见。", Style.Casual))
        assertEquals("我明天去北京开会", format("我明天去北京开会", Style.Verbatim))
    }
}
