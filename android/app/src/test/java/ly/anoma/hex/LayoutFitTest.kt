package ly.anoma.hex

import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Findings 10 and 11: available width decides when labels stack; Home allocates height instead
 * of a fixed 240 dp; language labels wrap and native names can sit on a second line; the switching
 * hint and refusal messages follow the chosen count and appear at the tapped row. */
class LayoutFitTest {
    private fun source(name: String): String {
        val roots = listOf("src/main/java", "../app/src/main/java", "android/app/src/main/java",
            "../../android/app/src/main/java").map(::File).filter { it.isDirectory }
        assertTrue("main sources not found from ${File("").absolutePath}", roots.isNotEmpty())
        return roots.first().walkTopDown().first { it.name == name }.readText()
    }

    @Test fun chosenLanguageNamesShareTheSameStartX() {
        val widths = mapOf("1.  " to 10f, "2.  " to 14f, "3.  " to 12f)
        assertEquals(14f, languagePrefixSlotPx { widths.getValue(it) }, 0.0001f)
        val settings = source("HexSettings.kt")
        val entry = settings.substringAfter("private fun LanguageEntry").substringBefore("internal fun Toggle")
        assertTrue(entry.contains("languagePrefixSlotPx"))
        assertTrue(entry.contains("if (prefix != null) Label(\"\$prefix  \", weight = FontWeight.Medium, lines = Int.MAX_VALUE,"))
        assertTrue(entry.contains("mod = Modifier.widthIn(min = with(density) { prefixSlotPx.toDp() })"))
    }

    @Test fun pageTitlesWrapAsTallAsNeeded() {
        assertEquals(Int.MAX_VALUE, PAGE_TITLE_MAX_LINES)
        val settings = source("HexSettings.kt")
        val header = settings.substringAfter("Label(when (page)").substringBefore("if (page == Page.SettingsHome) ThemeButton()")
        assertTrue(header.contains("lines = PAGE_TITLE_MAX_LINES"))
        assertFalse(header.contains("lines = 2"))
        assertFalse(header.contains("TextOverflow"))
    }

    @Test fun unresolvedProviderKeepsClaimSpaceWithoutALocalClaim() {
        val main = source("MainActivity.kt")
        val settings = source("HexSettings.kt")
        assertTrue(main.contains("privacyState is PrivacyLine.Unresolved"))
        assertTrue(main.contains("RESERVED_CLAIM"))
        assertTrue(main.contains("if (privacyState is PrivacyLine.BothOff)"))
        assertTrue(settings.contains("rootLine is PrivacyLine.Unresolved"))
        assertTrue(settings.contains("onlineState.run == ProviderRun.Unresolved && onlineSwitchOn -> RESERVED_CLAIM"))
        assertTrue(settings.contains("cleanupState.run == ProviderRun.Unresolved && cleanupSwitchOn -> RESERVED_CLAIM"))
        assertTrue(settings.contains("PrivacyLine.Unresolved -> RESERVED_CLAIM"))
    }

    @Test fun widthsDecideStackingOnAvailableSpace() {
        assertTrue(fitsOnOneLine(400f, 10f, 150f, 100f))
        assertTrue(fitsOnOneLine(100f, 10f, 100f))
        assertFalse(fitsOnOneLine(400f, 10f, 300f, 100f))
        assertFalse(fitsOnOneLine(0f, 10f, 0f))
        assertFalse(fitsOnOneLine(100f, 0f))
        assertFalse(fitsOnOneLine(100f, 10f, -1f, 10f))
    }

    @Test fun practiceFieldTakesAvailableHeightAndFloorsAtZero() {
        assertEquals(416.dp, practiceFieldHeight(600.dp, 64.dp, 120.dp))
        assertEquals(100.dp, practiceFieldHeight(100.dp, 0.dp, 0.dp))
        assertEquals(0.dp, practiceFieldHeight(200.dp, 150.dp, 100.dp))
        assertEquals(0.dp, practiceFieldHeight(100.dp, 200.dp, 200.dp))
    }

    @Test fun languageNamesWrapNativeNameOnlyWhenNeeded() {
        assertEquals(listOf("English"), languageNameLines("English", "English", true))
        assertEquals(listOf("english"), languageNameLines("english", "English", false))
        assertEquals(listOf("Vietnamese (Tiếng Việt)"), languageNameLines("Vietnamese", "Tiếng Việt", true))
        assertEquals(listOf("Vietnamese", "Tiếng Việt"), languageNameLines("Vietnamese", "Tiếng Việt", false))
        assertEquals(listOf("中文"), languageNameLines("中文", "中文", false))
    }

    @Test fun languageTapsAndSpaceHintFollowChosenCount() {
        assertEquals(LanguageTapNotice.MaxThree, languageTapNotice(3, removing = false))
        assertNull(languageTapNotice(2, removing = false))
        assertEquals(LanguageTapNotice.KeepOne, languageTapNotice(1, removing = true))
        assertNull(languageTapNotice(2, removing = true))
        assertFalse(showsSpaceSwitchHint(1))
        assertTrue(showsSpaceSwitchHint(2))
        assertTrue(showsSpaceSwitchHint(3))
        assertEquals(R.string.languages_choose_hint_one, languagesChooseHintRes(1))
        assertEquals(R.string.languages_choose_hint, languagesChooseHintRes(2))
        assertEquals(R.string.languages_choose_hint, languagesChooseHintRes(3))
    }

    @Test fun layoutSourcesUseAvailableWidthWrappingAndRowFeedback() {
        val main = source("MainActivity.kt")
        assertFalse(main.contains("height(240.dp)"))
        assertTrue(main.contains("heightIn(min = fieldMinHeight)"))
        assertTrue(main.contains("practiceFieldHeight(maxHeight"))
        assertTrue(main.contains("showsSpaceSwitchHint(chosenCount)"))
        assertFalse(main.contains("languagesMessage"))

        val settings = source("HexSettings.kt")
        assertTrue(settings.contains("languagesChooseHintRes(chosenNow.size)"))
        assertTrue(settings.contains("LanguageEntry("))
        assertTrue(settings.contains("liveRegion = LiveRegionMode.Assertive"))
        assertTrue(settings.contains("languageNameLines(local, native, oneLine)"))
        assertTrue(settings.contains("size = 13, lines = Int.MAX_VALUE"))
        assertFalse(settings.contains("languageDisplayName"))

        val models = source("SpeechModelsPage.kt")
        assertTrue(models.contains("fitsOnOneLine(available, gapPx, titlePx, trailingPx)"))
        assertTrue(models.contains("AdaptiveModelHeader"))
        assertFalse(models.contains("models_built_in"))
        // Summary and size line share the common 6 dp gap.
        val details = models.substringAfter("val details:").substringBefore("when {")
        assertTrue(details.contains("Arrangement.spacedBy(UiSpacing.titleToDescription)"))
        assertFalse(details.contains("2.dp"))
    }
}
