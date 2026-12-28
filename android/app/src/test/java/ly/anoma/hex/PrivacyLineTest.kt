package ly.anoma.hex

import ly.anoma.hex.cleanup.ProviderEffective
import ly.anoma.hex.cleanup.ProviderRun
import ly.anoma.hex.cleanup.ProviderStateCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home's privacy line must be true in every state, naming the real host whenever anything
 * is sent: every combination of the online-dictation and Instructions switches and hosts. */
class PrivacyLineTest {
    @Test fun bothOffStaysOnThisPhone() {
        val line = privacyLineState(onlineOn = false, onlineHost = "speech.example.com",
            instructionsOn = false, instructionsHost = "text.example.com")
        assertEquals(PrivacyLine.BothOff, line)
        assertFalse(line.sends())
    }

    @Test fun onlineOnlySendsVoiceToItsHost() {
        val line = privacyLineState(onlineOn = true, onlineHost = "speech.example.com",
            instructionsOn = false, instructionsHost = "text.example.com")
        assertEquals(PrivacyLine.VoiceSent("speech.example.com"), line)
        assertTrue(line.sends())
    }

    @Test fun instructionsOnlySendsTextToItsHost() {
        val line = privacyLineState(onlineOn = false, onlineHost = "speech.example.com",
            instructionsOn = true, instructionsHost = "text.example.com")
        assertEquals(PrivacyLine.TextSent("text.example.com"), line)
        assertTrue(line.sends())
    }

    @Test fun bothOnSameHostSendsBothToThatHost() {
        val line = privacyLineState(onlineOn = true, onlineHost = "api.example.com",
            instructionsOn = true, instructionsHost = "api.example.com")
        assertEquals(PrivacyLine.BothSent("api.example.com"), line)
        assertTrue(line.sends())
    }

    @Test fun onWithMissingOrInvalidAddressReadsAsOff() {
        assertEquals(PrivacyLine.BothOff, privacyLineState(onlineOn = true, onlineHost = null,
            instructionsOn = true, instructionsHost = ""))
        assertEquals(PrivacyLine.TextSent("text.example.com"),
            privacyLineState(onlineOn = true, onlineHost = null,
                instructionsOn = true, instructionsHost = "text.example.com"))
    }

    @Test fun bothOnDifferentHostsNamesBoth() {
        val line = privacyLineState(onlineOn = true, onlineHost = "speech.example.com",
            instructionsOn = true, instructionsHost = "text.example.com")
        assertEquals(PrivacyLine.BothSentTwo("speech.example.com", "text.example.com"), line)
        assertTrue(line.sends())
    }

    @Test fun pausedProviderIsNeitherLocalNorSendingAndOtherProvidersStillNameTheirHost() {
        val off = ProviderEffective(ProviderRun.Off, null, null, false)
        val paused = ProviderEffective(ProviderRun.Paused, "speech.example.com", "speech.example.com:443", false)
        val textPaused = ProviderEffective(ProviderRun.Paused, "text.example.com", "text.example.com:443", false)
        val on = ProviderEffective(ProviderRun.On, "text.example.com", "text.example.com:443", true)
        val voiceOn = ProviderEffective(ProviderRun.On, "speech.example.com", "speech.example.com:443", true)

        val pausedAlone = privacyLineStateFor(paused, true, off, false)
        assertEquals(PrivacyLine.Paused, pausedAlone)
        assertFalse(pausedAlone.sends())
        assertEquals(PrivacyLine.Paused, privacyLineState(onlineOn = false, onlineHost = "speech.example.com",
            instructionsOn = false, instructionsHost = null, onlinePaused = true))
        // No local claim that would become false when recovery resumes sending.
        assertTrue(pausedAlone != PrivacyLine.BothOff)
        // Online paused, Instructions on: names the text host and never says text is not sent now beyond that.
        assertEquals(PrivacyLine.TextSent("text.example.com"), privacyLineStateFor(paused, true, on, true))
        // Voice sending, Instructions paused: names the voice host only.
        assertEquals(PrivacyLine.VoiceSent("speech.example.com"), privacyLineStateFor(voiceOn, true, textPaused, true))
        // Both paused stays paused, not local.
        assertEquals(PrivacyLine.Paused, privacyLineStateFor(paused, true, textPaused, true))
    }

    @Test fun switchOnWithUnresolvedStateMakesNoClaimUntilResolved() {
        val unknown = ProviderStateCache.unknown()
        val off = ProviderEffective(ProviderRun.Off, null, null, false)
        val keyUnavailable = ProviderEffective(ProviderRun.KeyUnavailable, "api.example.com", "api.example.com:443", false)
        val on = ProviderEffective(ProviderRun.On, "api.example.com", "api.example.com:443", true)

        // Switch on with no resolved cache entry: unresolved, never the local claim.
        val voiceUnknown = privacyLineStateFor(unknown, onlineSwitchOn = true, off, instructionsSwitchOn = false)
        assertEquals(PrivacyLine.Unresolved, voiceUnknown)
        assertFalse(voiceUnknown.sends())
        assertEquals(PrivacyLine.Unresolved,
            privacyLineStateFor(off, onlineSwitchOn = false, unknown, instructionsSwitchOn = true))
        assertEquals(PrivacyLine.Unresolved, privacyLineStateFor(on, onlineSwitchOn = true, unknown, instructionsSwitchOn = true))

        // Switch off is known local even before any cache entry exists.
        assertEquals(PrivacyLine.BothOff, privacyLineStateFor(unknown, false, unknown, false))
        // Resolved off/key unavailable is local; resolved on names its host.
        assertEquals(PrivacyLine.BothOff, privacyLineStateFor(off, true, off, true))
        assertEquals(PrivacyLine.BothOff, privacyLineStateFor(keyUnavailable, true, off, true))
        assertEquals(PrivacyLine.VoiceSent("api.example.com"), privacyLineStateFor(on, true, off, true))
    }
}
