package ly.anoma.hex.keyboard

import ly.anoma.hex.cleanup.AiCleanupSnapshot
import ly.anoma.hex.cleanup.CleanupUrls
import ly.anoma.hex.cleanup.ProviderEffective
import ly.anoma.hex.cleanup.ProviderRun
import ly.anoma.hex.cleanup.ProviderStateCache
import ly.anoma.hex.onlinedictation.OnlineSnapshot
import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.SpeechId
import ly.anoma.hex.speech.SpeechOptions
import ly.anoma.hex.speech.Style
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Finding 1: the listening disclosure comes from the exact field and effective routes captured at
 * recording start. An excluded field with online on stays local; Instructions alone shows text only;
 * both show both; a translation stays local; a non-default port is named. */
class DictationRoutesTest {
    private val onlineOn = ProviderEffective(ProviderRun.On, "speech.example.com:8443", "speech.example.com:8443", true)
    private val onlineOff = ProviderEffective(ProviderRun.Off, null, null, false)
    private val textOn = ProviderEffective(ProviderRun.On, "text.example.com", "text.example.com:443", true)
    private val textOff = ProviderEffective(ProviderRun.Off, null, null, false)

    private fun options(online: OnlineSnapshot? = null, cleanup: AiCleanupSnapshot? = null,
                        translate: Boolean = false) = SpeechOptions(
        style = Style.Polished, spoken = DictationLanguage.Vietnamese, clean = false,
        translate = translate, model = SpeechId.Nano, onlineDictation = online, aiCleanup = cleanup)

    private val onlineEligible = OnlineSnapshot(7, fieldEligible = true)
    private val cleanupEligible = AiCleanupSnapshot(7, fieldEligible = true, language = "vi")

    @Test fun excludedFieldWithOnlineDictationOnSaysPhoneOnly() {
        val excluded = onlineEligible.copy(fieldEligible = false)
        val route = dictationRoute(options(online = excluded, cleanup = cleanupEligible.copy(fieldEligible = false)),
            onlineOn, textOn)
        assertEquals(DictationRoute(null, null), route)
        assertEquals(DictationRouteDisclosure.Phone, route.disclosure())
    }

    @Test fun onlineOnWithEligibleFieldNamesTheRecordingDestination() {
        val route = dictationRoute(options(online = onlineEligible), onlineOn, textOff)
        assertEquals(DictationRoute("speech.example.com:8443", null, "speech.example.com:8443", null), route)
        assertEquals(DictationRouteDisclosure.Recording("speech.example.com:8443"), route.disclosure())
    }

    @Test fun onlyInstructionsOnNamesTheTextDestination() {
        val route = dictationRoute(options(cleanup = cleanupEligible), onlineOff, textOn)
        assertEquals(DictationRoute(null, "text.example.com", null, "text.example.com:443"), route)
        assertEquals(DictationRouteDisclosure.Text("text.example.com"), route.disclosure())
    }

    @Test fun bothRoutesNameAudioAndText() {
        val route = dictationRoute(options(online = onlineEligible, cleanup = cleanupEligible), onlineOn, textOn)
        assertEquals(DictationRoute("speech.example.com:8443", "text.example.com",
            "speech.example.com:8443", "text.example.com:443"), route)
        assertEquals(DictationRouteDisclosure.Both("speech.example.com:8443", "text.example.com", false), route.disclosure())
    }

    @Test fun sameHostAndPortIsSameServiceWhilePortDifferenceIsSeparateAndCaseInsensitive() {
        val sameText = ProviderEffective(ProviderRun.On, "speech.example.com:8443", "speech.example.com:8443", true)
        val same = dictationRoute(options(online = onlineEligible, cleanup = cleanupEligible), onlineOn, sameText)
        assertEquals(DictationRouteDisclosure.Both("speech.example.com:8443", "speech.example.com:8443", true), same.disclosure())
        assertTrue(sameService("Speech.Example.COM:8443", "speech.example.com:8443"))
        assertFalse(sameService("speech.example.com:443", "speech.example.com:8443"))

        val portText = ProviderEffective(ProviderRun.On, "speech.example.com:9443", "speech.example.com:9443", true)
        val port = dictationRoute(options(online = onlineEligible, cleanup = cleanupEligible), onlineOn, portText)
        assertEquals(DictationRouteDisclosure.Both("speech.example.com:8443", "speech.example.com:9443", false),
            port.disclosure())

        val normalized = ProviderEffective(ProviderRun.On,
            CleanupUrls.destinationOf("HTTPS://Speech.Example.COM:443/")!!,
            CleanupUrls.bindingOf("HTTPS://Speech.Example.COM:443/")!!, true)
        val upper = dictationRoute(options(online = onlineEligible, cleanup = cleanupEligible), normalized,
            ProviderEffective(ProviderRun.On, "speech.example.com", "speech.example.com:443", true))
        assertEquals(DictationRouteDisclosure.Both("speech.example.com", "speech.example.com", true), upper.disclosure())
    }

    @Test fun translateStaysLocalForAudioButStillNamesInstructionsText() {
        val route = dictationRoute(options(online = onlineEligible, cleanup = cleanupEligible, translate = true),
            onlineOn, textOn)
        assertEquals(DictationRoute(null, "text.example.com", null, "text.example.com:443"), route)
        assertEquals(DictationRouteDisclosure.Text("text.example.com"), route.disclosure())
    }

    @Test fun anOffOrUnusableProviderNeverNamesADestination() {
        val off = ProviderEffective(ProviderRun.KeyUnavailable, "speech.example.com", "speech.example.com:443", false)
        assertEquals(DictationRouteDisclosure.Phone,
            dictationRoute(options(online = onlineEligible, cleanup = cleanupEligible), off, off).disclosure())
    }

    @Test fun pausedProviderNamesNoDestinationAtStartAndKeepsThatRouteLocal() {
        val paused = ProviderEffective(ProviderRun.Paused, "speech.example.com:8443",
            "speech.example.com:8443", false)
        assertNull(routeGrant(paused, fieldEligible = true))
        val route = dictationRoute(options(online = onlineEligible, cleanup = cleanupEligible), paused, textOff)
        assertEquals(DictationRoute(null, null, null, null), route)
        assertEquals(DictationRouteDisclosure.Phone, route.disclosure())
        // Recovery during the recording cannot change the route captured at start.
        assertFalse(route.recordingStillAllowed(onlineOn.binding))
        assertFalse(route.textStillAllowed(textOn.binding))
    }

    @Test fun unknownAtStartNeverSendsAfterLaterResolutionForEitherProvider() {
        val unknown = ProviderStateCache.unknown()
        assertEquals(ProviderRun.Unresolved, unknown.run)
        assertNull(routeGrant(unknown, fieldEligible = true))
        val route = dictationRoute(options(online = onlineEligible, cleanup = cleanupEligible), unknown, unknown)
        assertEquals(DictationRoute(null, null, null, null), route)
        assertEquals(DictationRouteDisclosure.Phone, route.disclosure())
        // Both caches later resolve on and current: the start named no destination, so neither sends.
        assertFalse(route.recordingStillAllowed(onlineOn.binding))
        assertFalse(route.textStillAllowed(textOn.binding))
        assertFalse(CleanupUrls.bindingStillHolds(route.recordingBinding, onlineOn.binding))
        assertFalse(CleanupUrls.bindingStillHolds(route.textBinding, textOn.binding))
        // A later recording started after resolution names both and can send both.
        val later = dictationRoute(options(online = onlineEligible, cleanup = cleanupEligible), onlineOn, textOn)
        assertTrue(later.recordingStillAllowed(onlineOn.binding))
        assertTrue(later.textStillAllowed(textOn.binding))
    }

    @Test fun destinationChangedAfterStartStopsEachRouteIndependently() {
        val route = dictationRoute(options(online = onlineEligible, cleanup = cleanupEligible), onlineOn, textOn)
        assertEquals("speech.example.com:8443", route.recordingBinding)
        assertEquals("text.example.com:443", route.textBinding)
        assertTrue(route.recordingStillAllowed(onlineOn.binding))
        assertTrue(route.textStillAllowed(textOn.binding))
        // Audio moves to another port on the same host; text moves to another host.
        val movedOnline = onlineOn.copy(destination = "speech.example.com", binding = "speech.example.com:443")
        val movedText = textOn.copy(destination = "other.example.com", binding = "other.example.com:443")
        assertFalse(route.recordingStillAllowed(movedOnline.binding))
        assertFalse(route.textStillAllowed(movedText.binding))
        assertFalse(CleanupUrls.bindingStillHolds(route.recordingBinding, movedOnline.binding))
        assertFalse(CleanupUrls.bindingStillHolds(route.textBinding, movedText.binding))
        // Each provider is checked on its own: unchanged audio remains allowed though text moved.
        assertTrue(route.recordingStillAllowed(onlineOn.binding))
        assertTrue(route.textStillAllowed(textOn.binding))
    }

    @Test fun bindingStillHoldsNeedsTheStartAndSameValidDestination() {
        assertTrue(CleanupUrls.bindingStillHolds("api.example.com:443", "api.example.com:443"))
        assertTrue(CleanupUrls.bindingStillHolds("api.example.com:8443", "api.example.com:8443"))
        assertFalse(CleanupUrls.bindingStillHolds(null, "api.example.com:443"))
        assertFalse(CleanupUrls.bindingStillHolds("api.example.com:8443", null))
        assertFalse(CleanupUrls.bindingStillHolds("api.example.com:8443", "api.example.com:443"))
        assertFalse(CleanupUrls.bindingStillHolds("", ""))
    }
}
