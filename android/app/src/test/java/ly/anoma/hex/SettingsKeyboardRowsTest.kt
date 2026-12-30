package ly.anoma.hex

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings home keeps the setup checklist and the Keyboard hub clearly separate: the setup row
 * appears only while setup is incomplete and is named for the whole flow ("Set up Hex"), while
 * the Keyboard row describes the customization hub beside it. */
class SettingsKeyboardRowsTest {
    private fun source(name: String): String {
        val roots = listOf("src/main/java", "../app/src/main/java", "android/app/src/main/java",
            "../../app/src/main/java").map(::File).filter { it.isDirectory }
        assertTrue("main sources not found from ${File("").absolutePath}", roots.isNotEmpty())
        return roots.first().walkTopDown().first { it.name == name }.readText()
    }

    private fun res(): File {
        val roots = listOf("src/main/res", "../app/src/main/res", "android/app/src/main/res",
            "../../app/src/main/res").map(::File).filter { File(it, "values").isDirectory }
        assertTrue("resources not found from ${File("").absolutePath}", roots.isNotEmpty())
        return roots.first()
    }

    private fun keysIn(dir: File): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (file in dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".xml") }.sortedBy { it.name }) {
            val text = file.readText()
            val regex = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            for (match in regex.findAll(text)) out[match.groupValues[1]] = match.groupValues[2]
        }
        return out
    }

    private fun homeRows(): String {
        val settings = source("HexSettings.kt")
        return settings.substringAfter("Page.SettingsHome ->").substringBefore("PracticeSectionLabel(\"02")
    }

    @Test fun setupRowIsOnlyShownWhileIncompleteAndNamedForTheWholeSetup() {
        val home = homeRows()
        assertTrue(home.contains("if (!setup.ready) {"))
        assertTrue(Regex("""FlatEntry\(stringResource\(R\.string\.setup_title\),\s*stringResource\(setup\.next\.label\), null, action = openSetup\)""")
            .containsMatchIn(home))
        assertFalse(home.contains("R.string.settings_keyboard_setup"))
    }

    @Test fun keyboardRowDescribesTheCustomizationHub() {
        val home = homeRows()
        assertTrue(Regex("""FlatEntry\(stringResource\(R\.string\.settings_keyboard\),\s*stringResource\(R\.string\.settings_keyboard_summary\), null,\s*divider = hasSaved\) \{ open\(Page\.Keyboard\) \}""")
            .containsMatchIn(home))
        assertFalse(home.contains("FlatEntry(stringResource(R.string.settings_keyboard), null"))
    }

    @Test fun setupOpenedFromSettingsReturnsToSettingsAndClearsOriginOnEveryExit() {
        val main = source("MainActivity.kt")
        assertTrue(main.contains("var setupFromSettings by rememberSaveable { mutableStateOf(false) }"))
        assertTrue(main.contains("BackHandler(page == 1 && (setup.ready || setupFromSettings))"))
        assertTrue(main.contains("if (setupFromSettings) { setupFromSettings = false; go(3) } else go(2)"))
        assertTrue(main.contains("val leaveSetup: (Int) -> Unit = { target -> setupFromSettings = false; go(target) }"))
        assertTrue(main.contains("SetupScreen(setup, leaveSetup, ::askForMic,"))
        assertTrue(main.contains("{ setupFromSettings = true; go(1) }"))
        assertTrue(main.contains("openSetup = { setupFromSettings = false; go(1) }"))
    }

    @Test fun keyboardSummaryIsTranslatedInEveryShippedLanguage() {
        assertEquals("Typing, appearance, tools and layouts",
            keysIn(res().resolve("values")).getValue("settings_keyboard_summary"))
        // Full translations: de/ru/tr/zh-CN live in strings.xml; vi in strings_minimal.xml.
        for (locale in listOf("de", "ru", "tr", "zh-rCN", "vi")) {
            val keys = keysIn(res().resolve("values-$locale"))
            assertTrue("values-$locale missing settings_keyboard_summary", "settings_keyboard_summary" in keys)
            assertTrue("values-$locale has blank settings_keyboard_summary",
                keys.getValue("settings_keyboard_summary").isNotBlank())
        }
        // Partial hub locales carry the summary too.
        for (locale in listOf("es", "fr", "it", "nb")) {
            val keys = keysIn(res().resolve("values-$locale"))
            assertTrue("values-$locale missing settings_keyboard_summary", "settings_keyboard_summary" in keys)
        }
    }
}
