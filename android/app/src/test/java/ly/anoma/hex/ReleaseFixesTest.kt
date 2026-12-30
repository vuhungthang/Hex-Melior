package ly.anoma.hex

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** HEX040-VIS-002..005, 007: the visual gate's confirmed defects, as source guards in the
 * repo's usual style. Each names the finding it keeps from returning. */
class ReleaseFixesTest {
    private fun source(name: String): String {
        val roots = listOf("src/main/java", "../app/src/main/java", "android/app/src/main/java",
            "../../android/app/src/main/java").map(::File).filter { it.isDirectory }
        assertTrue("main sources not found from ${File("").absolutePath}", roots.isNotEmpty())
        return roots.first().walkTopDown().first { it.name == name }.readText()
    }

    /** VIS-002: the Hex menu is gone on this line (KeyboardView.openMenu is a no-op), so the
     * Voice page must not offer the Volume-in-the-menu switch that only pretended to act. */
    @Test fun voicePageHasNoDeadVolumeToggle() {
        val hub = source("KeyboardHubPages.kt")
        assertFalse(hub.contains("R.string.volume_in_menu"))
        assertFalse(hub.contains("typing.volumeInMenu ="))
        assertFalse(hub.contains("volumeInMenu }"))
        // The menu really is gone, which is why the switch has nothing to act on.
        assertTrue(source("KeyboardView.kt").contains("fun openMenu() = Unit"))
        // The preference itself stays stored (harmless, backward compatible).
        assertTrue(source("TypingPreferences.kt").contains("var volumeInMenu"))
    }

    /** VIS-003: helper copy must not ellipsize. RowTitle/Entry/Toggle default to unwrapped
     * notes, and no hub helper note caps its lines below that. */
    @Test fun helperCopyWrapsInsteadOfEllipsizing() {
        val settings = source("HexSettings.kt")
        assertTrue(settings.contains("RowScope.RowTitle(title: String, note: String?, noteLines: Int = Int.MAX_VALUE"))
        assertTrue(settings.contains("noteLines: Int = Int.MAX_VALUE) {"))
        assertFalse(settings.contains("noteLines: Int = 2"))
        val hub = source("KeyboardHubPages.kt")
        assertFalse(hub.contains("lines = 2"))
    }

    /** VIS-004: the height drag handle sits in the flow above the preview, not over its
     * top row of keys. */
    @Test fun heightHandleDoesNotOverlayThePreview() {
        val hub = source("KeyboardHubPages.kt")
        assertFalse(hub.contains("align(Alignment.TopCenter)"))
        val handle = hub.indexOf("The drag handle")
        val preview = hub.indexOf("KeyboardPreview(percent / 100f)", handle)
        assertTrue(handle > 0 && preview > handle)
    }

    /** VIS-005: hub section labels, ChoiceRow titles and secondary labels start at the page
     * container's edge like the rows, with no extra 16dp start inset. */
    @Test fun hubLabelsAlignWithRows() {
        val hub = source("KeyboardHubPages.kt")
        assertFalse(hub.contains("padding(start = 16.dp"))
        assertFalse(hub.contains("padding(start = 16"))
    }

    /** VIS-006: every string the hub/settings/model pages reference exists in the locales
     * that share the complete upstream translation (de, ru, tr, zh-rCN), so those screens
     * never mix raw English fallback into a translated page. (es/fr/it/nb/vi ship partial
     * upstream translations by design and are outside this guard.) */
    @Test fun hubReferencedStringsExistInDeRuTrZh() {
        val resRoots = listOf("src/main/res", "../app/src/main/res", "android/app/src/main/res",
            "../../android/app/src/main/java").map(::File).filter { it.isDirectory }
        val res = resRoots.first { File(it, "values").isDirectory }
        fun keysIn(dir: File): Set<String> =
            dir.listFiles().orEmpty().filter { it.extension == "xml" }
                .flatMap { Regex("""<(?:string|plurals) name="([^"]+)"""").findAll(it.readText()).map { m -> m.groupValues[1] } }
                .toSet()
        val base = keysIn(File(res, "values"))
        val referenced = listOf("KeyboardHubPages.kt", "HexSettings.kt", "SpeechModelsPage.kt", "MainActivity.kt")
            .flatMap { name ->
                Regex("""R\.(?:string|plurals)\.(\w+)""").findAll(source(name)).map { it.groupValues[1] }
            }.toSet() intersect base
        assertTrue("referenced set too small to be meaningful: ${referenced.size}", referenced.size > 200)
        for (locale in listOf("de", "ru", "tr", "zh-rCN")) {
            val missing = referenced - keysIn(File(res, "values-$locale"))
            assertTrue("values-$locale misses hub-referenced strings: ${missing.sorted()}", missing.isEmpty())
        }
    }

    /** VIS-007: the Voice page's speech-model row names the model that will really write the
     * next dictation (as Settings home does), not a hard-coded "On-device". */
    @Test fun voicePageNamesTheRealSpeechModel() {
        val hub = source("KeyboardHubPages.kt")
        assertFalse(hub.contains("R.string.speech_model_on_device"))
        assertTrue(hub.contains("speechInUse.title"))
        assertTrue(hub.contains("speechModelPlan(speechSelected"))
    }
}
