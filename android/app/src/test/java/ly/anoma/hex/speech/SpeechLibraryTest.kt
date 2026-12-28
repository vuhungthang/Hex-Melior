package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechLibraryTest {
    // A Pixel 7 (Tensor G2): every core advertises the dot-product and half-precision features.
    private val pixel7 = """
        processor	: 0
        BogoMIPS	: 38.40
        Features	: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm lrcpc dcpop asimddp asimdfhm

        processor	: 1
        Features	: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm lrcpc dcpop asimddp asimdfhm

        processor	: 8
        Features	: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm lrcpc dcpop asimddp asimdfhm
    """

    // An armv8.0 phone (e.g. a Cortex-A73): no dot product, no half precision, no atomics.
    private val armv8_0 = """
        processor	: 0
        Features	: fp asimd evtstrm aes pmull sha1 sha2 crc32 cpuid asimdrdm

        processor	: 1
        Features	: fp asimd evtstrm aes pmull sha1 sha2 crc32 cpuid asimdrdm
    """

    @Test fun pixel7SupportsTheNewerProcessorBuild() {
        assertTrue(SpeechLibraries.supportsV82(pixel7))
        assertEquals(3, SpeechLibraries.featuresByProcessor(pixel7).size)
        assertTrue("asimddp" in SpeechLibraries.featuresByProcessor(pixel7)[0])
    }

    @Test fun armv80PhoneStaysOnTheBaseline() {
        assertFalse(SpeechLibraries.supportsV82(armv8_0))
    }

    @Test fun oneCoreWithoutTheFeaturesKeepsEveryCoreOnTheBaseline() {
        // Mixed set: the big cores have everything, one little core lacks the dot product.
        val mixed = pixel7 + """
            processor	: 9
            Features	: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm lrcpc dcpop
        """
        assertFalse(SpeechLibraries.supportsV82(mixed))
        // And a core with the dot product but only scalar half precision is not enough either.
        val scalarOnly = """
            processor	: 0
            Features	: fp asimd atomics fphp asimddp
        """
        assertFalse(SpeechLibraries.supportsV82(scalarOnly))
    }

    @Test fun emptyOrOddInputStaysOnTheBaseline() {
        assertFalse(SpeechLibraries.supportsV82(""))
        assertFalse(SpeechLibraries.supportsV82("not cpuinfo at all\njust some words\n"))
        assertFalse(SpeechLibraries.supportsV82("processor\t: 0\nBogoMIPS\t: 38.40\n"))
        assertFalse(SpeechLibraries.supportsV82("processor\t: 0\nFeatures\t:\n"))
        assertFalse(SpeechLibraries.supportsV82("Features\t: fp asimd evtstrm\n"))
    }

    @Test fun spelledOutFeatureNamesAlsoCount() {
        val spelled = "processor\t: 0\nFeatures\t: fp asimd atomics asimdrdm crc32 dotprod fp16\n"
        assertTrue(SpeechLibraries.supportsV82(spelled))
    }

    @Test fun oneCoreMissingRoundingOrCrc32KeepsEveryCoreOnTheBaseline() {
        // The armv8.2-a+dotprod+fp16 build may also use rounding double-multiply and CRC32, so
        // either one missing on even a single core is enough to stay on the baseline.
        val noRdm = pixel7 + """
            processor	: 9
            Features	: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid lrcpc dcpop asimddp asimdfhm
        """
        assertFalse(SpeechLibraries.supportsV82(noRdm))
        val noCrc32 = pixel7 + """
            processor	: 9
            Features	: fp asimd evtstrm aes pmull sha1 sha2 atomics fphp asimdhp cpuid asimdrdm lrcpc dcpop asimddp asimdfhm
        """
        assertFalse(SpeechLibraries.supportsV82(noCrc32))
    }

    @Test fun supportedPhoneLoadsTheFasterLibrary() {
        val tried = mutableListOf<String>()
        val chosen = SpeechLibraries.choose(true, SpeechLibraries.SPEECH_V82, SpeechLibraries.SPEECH) { name ->
            tried += name; name == SpeechLibraries.SPEECH_V82
        }
        assertEquals(SpeechLibraries.SPEECH_V82, chosen)
        assertEquals(listOf(SpeechLibraries.SPEECH_V82), tried)
    }

    @Test fun aFasterLibraryThatFailsToLoadFallsBackToTheBaseline() {
        val tried = mutableListOf<String>()
        val chosen = SpeechLibraries.choose(true, SpeechLibraries.SPEECH_V82, SpeechLibraries.SPEECH) { name ->
            tried += name; name == SpeechLibraries.SPEECH
        }
        assertEquals(SpeechLibraries.SPEECH, chosen)
        assertEquals(listOf(SpeechLibraries.SPEECH_V82, SpeechLibraries.SPEECH), tried)
    }

    @Test fun unsupportedPhoneNeverTriesTheFasterLibrary() {
        val tried = mutableListOf<String>()
        val chosen = SpeechLibraries.choose(false, SpeechLibraries.SPEECH_V82, SpeechLibraries.SPEECH) { name ->
            tried += name; true
        }
        assertEquals(SpeechLibraries.SPEECH, chosen)
        assertEquals(listOf(SpeechLibraries.SPEECH), tried)
    }

    @Test fun noLibraryLoadingAtAllChoosesNothing() {
        assertNull(SpeechLibraries.choose(true, SpeechLibraries.ENGLISH_V82, SpeechLibraries.ENGLISH) { false })
        // A tryLoad that throws (a LinkageError on device) is a failed load, not a crash.
        val chosen = SpeechLibraries.choose(true, SpeechLibraries.ENGLISH_V82, SpeechLibraries.ENGLISH) { name ->
            if (name == SpeechLibraries.ENGLISH_V82) throw UnsatisfiedLinkError(name)
            true
        }
        assertEquals(SpeechLibraries.ENGLISH, chosen)
    }
}
