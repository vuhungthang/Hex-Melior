package ly.anoma.hex

import java.io.File
import ly.anoma.hex.cleanup.PendingKey
import ly.anoma.hex.cleanup.ProviderDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Finding 13: Privacy navigation returns to the page it was opened from, and an unsaved key draft
 * stays only in plain form memory while the settings screen is open. */
class SettingsNavigationTest {
    private fun source(name: String): String {
        val roots = listOf("src/main/java", "../app/src/main/java", "android/app/src/main/java",
            "../../android/app/src/main/java").map(::File).filter { it.isDirectory }
        assertTrue("main sources not found from ${File("").absolutePath}", roots.isNotEmpty())
        return roots.first().walkTopDown().first { it.name == name }.readText()
    }

    @Test fun backFromPrivacyReturnsToTheOriginatingPage() {
        assertEquals(Page.ProviderOnline, backPage(Page.Policy, Page.ProviderOnline))
        assertEquals(Page.ProviderInstructions, backPage(Page.Policy, Page.ProviderInstructions))
        assertEquals(Page.Privacy, backPage(Page.Policy, Page.Privacy))
        // Other parents stay what they were.
        assertEquals(Page.Privacy, backPage(Page.Licences, Page.ProviderOnline))
        assertEquals(Page.AiCleanup, backPage(Page.ProviderInstructions, Page.ProviderOnline))
        assertEquals(Page.OnlineDictation, backPage(Page.ProviderOnline, Page.ProviderInstructions))
    }

    @Test fun providerNavigationRemembersTheOrigin() {
        val settings = source("HexSettings.kt")
        assertTrue(settings.contains("policyOrigin"))
        assertTrue(settings.contains("var pageName by rememberSaveable { mutableStateOf(Page.SettingsHome.name) }"))
        assertTrue(settings.contains("if (next == Page.Policy) policyOrigin = page.name"))
        assertTrue(settings.contains("pageName = next.name"))
        assertTrue(settings.contains("fun back() { pageName = settingsBackPageName(pageName, policyOrigin) }"))
        assertTrue(settings.contains("ProviderSetupPage(ProviderKind.Online, revision, form) { open(Page.Policy) }"))
        assertTrue(settings.contains("ProviderSetupPage(ProviderKind.Instructions, revision, form) { open(Page.Policy) }"))
    }

    @Test fun activityRecreationRestoresTheSettingsPageNotHome() {
        // Rotation/recreation carries the live page in saved instance state.
        assertEquals(3, restoredMainPage(3, 2))
        assertEquals(3, restoredMainPage(3, 3))
        assertEquals(3, restoredMainPage(3, 4))
        assertEquals(4, restoredMainPage(4, 2))
        assertEquals(1, restoredMainPage(1, 2))
        assertEquals(2, restoredMainPage(2, 3))
        // A fresh launch keeps the old stored-page guard: stored 3 or 4 opens Home.
        assertEquals(2, restoredMainPage(null, 3))
        assertEquals(2, restoredMainPage(null, 4))
        assertEquals(1, restoredMainPage(null, 1))
        assertEquals(2, restoredMainPage(null, 2))

        val main = source("MainActivity.kt")
        assertTrue(main.contains("override fun onSaveInstanceState(outState: Bundle)"))
        assertTrue(main.contains("outState.putInt(STATE_MAIN_PAGE, page)"))
        assertTrue(main.contains("restoredMainPage(savedPage, prefs.getInt(\"page\", 2))"))
        val settings = source("HexSettings.kt")
        assertTrue(settings.contains("rememberSaveable"))
        assertTrue(settings.contains("verticalScroll(rememberScrollState())"))
        val policy = source("PrivacyPolicyPage.kt")
        assertTrue(policy.contains("rememberSaveable"))
    }

    @Test fun policyOpenSectionsSurviveRecreation() {
        assertEquals(setOf("online"), policyOpenFrom(policyOpenSave(setOf("online"))))
        assertEquals(setOf("online", "words"), policyOpenFrom(policyOpenSave(setOf("online", "words"))))
        assertEquals(emptySet<String>(), policyOpenFrom(policyOpenSave(emptySet())))
        assertEquals(setOf("online"), policyOpenFrom("online,unknown,bogus"))
        // Saved state stores ids in reading order, never list positions or text.
        assertEquals("online,words", policyOpenSave(setOf("words", "online")))
        val policy = source("PrivacyPolicyPage.kt")
        assertTrue(policy.contains("policyOpenFrom("))
        assertTrue(policy.contains("policyOpenSave("))
    }

    @Test fun backPathUsesRestoredPageAndOrigin() {
        // After recreation the page name and policy origin come back from saved state; Back keeps
        // the same path it would have taken before rotating.
        assertEquals("ProviderOnline", settingsBackPageName(Page.Policy.name, Page.ProviderOnline.name))
        assertEquals("ProviderInstructions", settingsBackPageName(Page.Policy.name, Page.ProviderInstructions.name))
        assertEquals("Privacy", settingsBackPageName(Page.Policy.name, Page.Privacy.name))
        assertEquals("SettingsHome", settingsBackPageName(Page.Privacy.name, Page.ProviderOnline.name))
        assertEquals(Page.Policy.name, settingsBackPageName(Page.Policy.name, Page.Policy.name))
    }

    @Test fun unsavedKeyDraftStaysOnlyInRememberedFormMemory() {
        val form = ProviderForm("https://api.example.com/v1", "m", false, 4)
        form.pendingKey = ProviderDraft.typed(form.pendingKey, "sk-draft", form.baseUrl)
        assertEquals("sk-draft", form.keyDraft)
        assertEquals("api.example.com:443", form.pendingKey.binding)

        // Owned by a plain remember at the settings screen, never by saved instance state or prefs.
        val settings = source("HexSettings.kt")
        assertTrue(settings.contains("val providerForms = remember { mutableMapOf<ProviderKind, ProviderForm>() }"))
        assertFalse(settings.contains("rememberSaveable { mutableStateOf(ProviderForm"))
        val page = source("ProviderSetupPage.kt")
        assertTrue(page.contains("var pendingKey by mutableStateOf(PendingKey())"))
        assertFalse(page.contains("rememberSaveable"))
        assertFalse(page.contains("putString(\"keyDraft\""))
        assertFalse(page.contains("Log.d") || page.contains("Log.i") || page.contains("Log.w") || page.contains("Log.e"))
    }
}
