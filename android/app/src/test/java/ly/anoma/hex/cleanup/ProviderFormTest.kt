package ly.anoma.hex.cleanup

import ly.anoma.hex.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The Provider pages' pure choices: what the switch does in each state, the note under it, when
 * the web-address error shows, and when Test may run. The stored-settings behaviours behind them
 * (key deletion, asking again after an address change) are covered in AiCleanupSettingsTest. */
class ProviderFormTest {
    @Test fun tappingOnWithAnIncompleteProviderOpensProviderAndStaysOff() {
        assertEquals(ProviderConsent.ToggleAction.OpenProvider,
            ProviderConsent.toggleAction(true, canEnable = false, needsConfirm = false))
        assertEquals(ProviderConsent.ToggleAction.OpenProvider,
            ProviderConsent.toggleAction(true, canEnable = false, needsConfirm = true))
        assertEquals(ProviderConsent.ToggleAction.TurnOff,
            ProviderConsent.toggleAction(false, canEnable = true, needsConfirm = false))
        assertEquals(ProviderConsent.ToggleAction.Confirm,
            ProviderConsent.toggleAction(true, canEnable = true, needsConfirm = true))
        assertEquals(ProviderConsent.ToggleAction.TurnOn,
            ProviderConsent.toggleAction(true, canEnable = true, needsConfirm = false))
    }

    @Test fun switchNoteNamesTheHostOnlyWhileOnAndComplete() {
        // Text (Instructions): off ready or not says no host; on complete names it.
        assertEquals(R.string.provider_text_to_provider, ProviderConsent.goingNote(false, on = false, host = "api.example.com"))
        assertEquals(R.string.provider_text_to_provider, ProviderConsent.goingNote(false, on = false, host = null))
        assertEquals(R.string.provider_text_to_host, ProviderConsent.goingNote(false, on = true, host = "api.example.com"))
        assertEquals(R.string.provider_text_to_provider, ProviderConsent.goingNote(false, on = true, host = null))
        // Voice (Online dictation) the same, in its own wording.
        assertEquals(R.string.provider_voice_to_provider, ProviderConsent.goingNote(true, on = false, host = "api.example.com"))
        assertEquals(R.string.provider_voice_to_provider, ProviderConsent.goingNote(true, on = false, host = null))
        assertEquals(R.string.provider_voice_to_host, ProviderConsent.goingNote(true, on = true, host = "api.example.com"))
        assertEquals(R.string.provider_voice_to_provider, ProviderConsent.goingNote(true, on = true, host = null))
    }

    @Test fun confirmationDialogAlwaysNamesTheRealHostHoweverLong() {
        val longHost = "a-very-long-subdomain-name-for-a-provider-service.example.com"
        assertEquals(true, longHost.length >= 60)
        assertEquals(longHost, ProviderConsent.confirmHost(longHost))
        assertEquals("api.example.com", ProviderConsent.confirmHost("api.example.com"))
        assertEquals("", ProviderConsent.confirmHost(null))
    }

    @Test fun webAddressErrorShowsOnlyAfterFocusLossWithEditedInvalidContent() {
        val bad = UrlProblem.NotHttps
        // While typing (focused) nothing shows; untouched (saved) fields never flag.
        assertNull(CleanupUrls.visibleUrlProblem(bad, edited = true, focused = true))
        assertNull(CleanupUrls.visibleUrlProblem(bad, edited = false, focused = false))
        assertNull(CleanupUrls.visibleUrlProblem(null, edited = true, focused = false))
        // An empty field shows no error, even just cleared and blurred.
        assertNull(CleanupUrls.visibleUrlProblem(UrlProblem.Blank, edited = true, focused = false))
        assertEquals(bad, CleanupUrls.visibleUrlProblem(bad, edited = true, focused = false))
        // The one short line per problem.
        assertEquals(R.string.provider_url_error_https, ProviderConsent.urlErrorText(UrlProblem.NotHttps))
        assertEquals(R.string.provider_url_error_https, ProviderConsent.urlErrorText(UrlProblem.Malformed))
        assertEquals(R.string.provider_url_error_https, ProviderConsent.urlErrorText(UrlProblem.NoHost))
        assertEquals(R.string.provider_url_error_https, ProviderConsent.urlErrorText(UrlProblem.Blank))
        assertEquals(R.string.provider_url_error_userinfo, ProviderConsent.urlErrorText(UrlProblem.UserInfo))
        assertEquals(R.string.provider_url_error_query, ProviderConsent.urlErrorText(UrlProblem.QueryOrFragment))
    }

    @Test fun testRunsOnlyWithValidAddressModelAndKey() {
        val url = "https://api.example.com/v1"
        assertEquals(true, CleanupUrls.canTestProvider(url, "model", hasKey = true, testing = false))
        assertEquals(true, CleanupUrls.canTestProvider(url, "model", hasKey = true, testing = false))
        assertEquals(false, CleanupUrls.canTestProvider(url, "model", hasKey = false, testing = false))
        assertEquals(false, CleanupUrls.canTestProvider(url, "", hasKey = true, testing = false))
        assertEquals(false, CleanupUrls.canTestProvider("http://api.example.com/v1", "model", hasKey = true, testing = false))
        assertEquals(false, CleanupUrls.canTestProvider("", "model", hasKey = true, testing = false))
        assertEquals(false, CleanupUrls.canTestProvider(url, "model", hasKey = true, testing = true))
    }
}
