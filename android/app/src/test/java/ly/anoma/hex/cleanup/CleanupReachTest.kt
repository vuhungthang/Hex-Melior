package ly.anoma.hex.cleanup

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R2 structurally: the practice field (MainActivity), QuickDictation, SpeechRequest and
 * SpeechRecognizerService can never reach the clean-up client. Only the keyboard submits
 * dictations to the coordinator, and only the keyboard and AI clean-up's own settings page
 * (its Test button) may touch the client at all. Online dictation's settings page is the one
 * deliberate addition: like HexSettings it may read AI clean-up's settings (its copy action's
 * snapshot, on tap only), but the assertion below keeps it from ever reaching the client,
 * the coordinator or the transport — the purpose (other-app routes never reach the network
 * for clean-up) is unchanged. */
class CleanupReachTest {
    private fun mainSources(): List<File> {
        val roots = listOf("src/main/java", "../app/src/main/java", "android/app/src/main/java",
            "../../android/app/src/main/java").map(::File).filter { it.isDirectory }
        assertTrue("main sources not found from ${File("").absolutePath}", roots.isNotEmpty())
        return roots.first().walkTopDown().filter { it.extension == "kt" }.toList()
    }

    @Test fun onlyTheKeyboardAndTheSettingsTestMayReachCleanUp() {
        // HexSettings only reads the on/off state for its Dictation row and opens the page.
        // ProviderSetupPage is the settings Test's home since the Provider sub-page split
        // (Instructions' Test lives there; AiCleanupPage itself no longer reaches the client).
        val allowed = setOf("HexKeyboard.kt", "AiCleanupPage.kt", "HexSettings.kt", "ProviderSetupPage.kt")
        for (file in mainSources()) {
            if (file.path.contains("/cleanup/")) continue
            val text = file.readText()
            val reaches = "CleanupCoordinator" in text || "CleanupClient" in text ||
                "HttpCleanupTransport" in text || "AiCleanupSettings" in text
            if (file.name in allowed) continue
            // Online dictation's settings page may read the copy snapshot (AiCleanupSettings) on tap,
            // but must never reach the clean-up client, coordinator or transport itself.
            if (file.name == "OnlineDictationPage.kt") {
                assertFalse("OnlineDictationPage.kt reaches CleanupCoordinator", "CleanupCoordinator" in text)
                assertFalse("OnlineDictationPage.kt reaches CleanupClient", "CleanupClient" in text)
                assertFalse("OnlineDictationPage.kt reaches HttpCleanupTransport", "HttpCleanupTransport" in text)
                continue
            }
            assertFalse("${file.name} must not reach AI clean-up", reaches)
        }
    }

    @Test fun theExcludedDictationPlacesNeverAttachASnapshot() {
        // The snapshot is attached only in HexKeyboard's start paths; the other places build
        // their options without it, so their dictations can never be cleaned up.
        for (file in mainSources()) {
            if (file.name in setOf("QuickDictation.kt", "SpeechRequest.kt", "SpeechRecognizerService.kt",
                    "MainActivity.kt", "MicCapture.kt")) {
                assertFalse("${file.name} attaches a clean-up snapshot",
                    "aiCleanup" in file.readText() || "AiCleanupSnapshot" in file.readText() ||
                        "withAiCleanupSnapshot" in file.readText())
                // Online dictation is keyboard-only too (D1): those places never attach its snapshot either.
                assertFalse("${file.name} attaches an online-dictation snapshot",
                    "onlineDictation" in file.readText() || "OnlineSnapshot" in file.readText() ||
                        "OnlineSpeech" in file.readText() || "OnlineDictationSettings" in file.readText())
            }
        }
    }

    @Test fun neitherProviderSettingsPageFeedsEitherService() {
        // Finding 1 (source-level, no emulator here): dictating into the ONLINE dictation page's plain
        // fields must never reach AI clean-up either — the keyboard's clean-up snapshot at start and its
        // recheck before sending/insertion both exclude the online page, as they exclude its own.
        val keyboard = mainSources().single { it.name == "HexKeyboard.kt" }.readText()
        fun region(from: String, to: String): String {
            val start = keyboard.indexOf(from)
            assertTrue("missing $from", start >= 0)
            val end = keyboard.indexOf(to, start)
            return keyboard.substring(start, if (end >= 0) end else keyboard.length)
        }
        val snapshot = region("private fun withAiCleanupSnapshot", "private fun onlineEligibleNow")
        val eligibleAt = snapshot.indexOf("val eligible =")
        assertTrue("missing clean-up eligibility at snapshot", eligibleAt >= 0)
        assertTrue("clean-up snapshot must exclude the online page",
            snapshot.substring(eligibleAt, minOf(snapshot.length, eligibleAt + 320))
                .contains("OnlineDictationPageState.showing"))
        val recheck = region("private fun cleanupEligibleNow", "private fun commitSpeech")
        assertTrue("clean-up recheck must exclude the online page",
            recheck.contains("OnlineDictationPageState.showing"))
    }

    @Test fun theKeyboardIsTheOnlySubmitter() {
        val submitters = mainSources().filter { "cleanupCoordinator.submit" in it.readText() }
        assertEquals(listOf("HexKeyboard.kt"), submitters.map { it.name })
    }

    // Repair round 2, items 5 and 8 (source-level: no emulator here): the hosting view is
    // excluded from autofill while the page shows, and the never-send flag follows the
    // foreground (focus effect in the page, cleared on pause/focus loss in MainActivity),
    // so Home/Recents/Back cannot strand it.
    @Test fun autofillOptOutIsAtTheHostingViewNotADetachedTree() {
        val page = mainSources().single { it.name == "HexSettings.kt" }.readText()
        assertTrue(page.contains("IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS"))
        assertFalse(page.contains("AutofillTree"))
        assertFalse(page.contains("LocalAutofillTree"))
    }

    @Test fun pageShowingFlagFollowsTheForeground() {
        val page = mainSources().single { it.name == "AiCleanupPage.kt" }.readText()
        assertTrue(page.contains("isWindowFocused"))
        assertTrue(page.contains("LaunchedEffect(windowFocused)"))
        val main = mainSources().single { it.name == "MainActivity.kt" }.readText()
        assertTrue(main.contains("override fun onPause()"))
        assertTrue(main.contains("AiCleanupPageState.showing = false"))
    }

    @Test fun noUnsafeReflectionInProductionCleanUp() {
        for (file in mainSources().filter { it.path.contains("/cleanup/") }) {
            val text = file.readText()
            assertFalse("${file.name} uses Unsafe", "sun.misc.Unsafe" in text || "unsafeInstance" in text)
            assertFalse("${file.name} uses reflective socket close", "closeSocketQuietly" in text || "forceClose" in text)
        }
    }

    private fun assertEquals(expected: Any?, actual: Any?) =
        org.junit.Assert.assertEquals(expected, actual)
}
