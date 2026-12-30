package ly.anoma.hex.speech

import org.junit.Assert.*
import org.junit.Test

/** Telegram TinyASR as the default offline engine: pack coverage for every dictation language
 * Hex offers, routing that preserves hand-made choices, Whisper fallback while a pack is not
 * downloaded, and the pieces-to-text reading the JNI decode returns. */
class TinyAsrTest {
    private val en = DictationLanguage.English
    private val vi = DictationLanguage.Vietnamese
    private val tinyAsr = SpeechOptions(Style.Polished, vi, clean = true, translate = false, model = SpeechId.TinyAsr)

    @Test fun everyOfferedLanguageHasAPackAndEnglishPrefersTheEuropeanOne() {
        for (language in DictationLanguage.available) {
            assertNotNull("no TinyASR pack for ${language.code}", TinyAsrPack.packFor(language))
        }
        assertEquals(TinyAsrPack.EnEsItPt, TinyAsrPack.packFor(en))
        assertEquals(TinyAsrPack.Vi, TinyAsrPack.packFor(vi))
        assertEquals(TinyAsrPack.EnRuUk, TinyAsrPack.packFor(DictationLanguage.Russian))
        assertEquals(TinyAsrPack.NlSvNoDaIsAf, TinyAsrPack.packFor(DictationLanguage.Norwegian))
        assertEquals(TinyAsrPack.FrDe, TinyAsrPack.packFor(DictationLanguage.German))
        assertEquals(TinyAsrPack.IdMs, TinyAsrPack.packFor(DictationLanguage.Indonesian))
        // Chinese dictation stays disabled in Hex, and has no pack here either.
        assertNull(TinyAsrPack.packFor(DictationLanguage.Chinese))
        assertTrue(TinyAsrPack.coversAll(listOf(vi, en)))
        assertFalse(TinyAsrPack.coversAll(listOf(DictationLanguage.Chinese)))
        assertEquals(listOf(TinyAsrPack.EnEsItPt, TinyAsrPack.Vi), TinyAsrPack.packsFor(listOf(vi, en)))
        assertEquals(9, TinyAsrPack.offered.size)
    }

    @Test fun packsComponentsAndVadArePinnedDownloads() {
        val pinned = Regex("https://huggingface\\.co/TelegramMessenger/TinyASR/resolve/[0-9a-f]{40}/models/[^/]+")
        for (pack in TinyAsrPack.entries) {
            assertTrue(pack.store.url.matches(pinned))
            assertTrue(pack.store.hash.matches(Regex("[0-9a-f]{64}")))
            assertTrue(pack.store.size > 0)
            assertTrue(pack.unpackedSha256.matches(Regex("[0-9a-f]{64}")))
            assertTrue(pack.unpackedSize > pack.store.size)
            assertTrue(pack.store.fileName.endsWith(".tzf.gz"))
        }
        for (store in listOf(TinyAsrComponents.vad, TinyAsrComponents.lid)) {
            assertTrue(store.url.matches(pinned))
            assertTrue(store.hash.matches(Regex("[0-9a-f]{64}")))
        }
        // The catalogue entry itself is no single download, writes every language, never translates.
        assertNull(SpeechId.TinyAsr.store)
        assertTrue(SpeechId.TinyAsr.supportsEveryDictationLanguage())
        assertEquals(ModelLangNote.All, SpeechId.TinyAsr.langNote())
        assertTrue(SpeechId.TinyAsr.supports(listOf(en, vi), false))
        assertFalse(SpeechId.TinyAsr.supports(listOf(en), true))
        assertEquals(SpeechId.TinyAsr, SpeechId.resolve(SpeechId.TinyAsr.key, false) { false })
        assertFalse(SpeechId.TinyAsr in SpeechId.downloads)
    }

    @Test fun routingDefaultsToTinyAsrAndKeepsExplicitChoices() {
        assertEquals(Engine.TinyAsr, engineFor(tinyAsr))
        assertEquals(Engine.TinyAsr, engineFor(tinyAsr.copy(candidates = listOf(vi, en))))
        assertEquals(Engine.TinyAsr, engineFor(tinyAsr.copy(spoken = en, candidates = listOf(en, DictationLanguage.Russian))))
        // Translation needs Whisper.
        assertEquals(Engine.Standard, engineFor(tinyAsr.copy(spoken = DictationLanguage.Spanish, translate = true)))
        // A language with no pack (Chinese here) goes to Whisper.
        assertEquals(Engine.Standard, engineFor(tinyAsr.copy(spoken = DictationLanguage.Chinese)))
        // Hand-picked models keep their routes, Nano outranking the TinyASR default.
        assertEquals(Engine.Standard, engineFor(tinyAsr.copy(model = SpeechId.Small)))
        assertEquals(Engine.Standard, engineFor(tinyAsr.copy(model = SpeechId.Tiny)))
        assertEquals(Engine.Nano, engineFor(tinyAsr.copy(model = SpeechId.Nano)))
        assertEquals(Engine.English, engineFor(tinyAsr.copy(spoken = en, model = SpeechId.English, fastEnglish = true)))
    }

    @Test fun planFallsBackToWhisperUntilThePackIsVerified() {
        val chosen = listOf(vi, en)
        assertEquals(SpeechId.TinyAsr, effectiveSpeechModel(SpeechId.TinyAsr, chosen, false) { true })
        assertEquals(SpeechId.Small, effectiveSpeechModel(SpeechId.TinyAsr, chosen, false) { it == SpeechId.Small })
        assertEquals(SpeechId.Tiny, effectiveSpeechModel(SpeechId.TinyAsr, chosen, false) { false })
        // Translating never runs TinyASR even when its pack is ready.
        assertEquals(SpeechId.Small, effectiveSpeechModel(SpeechId.TinyAsr, chosen, true) { true })
        val ready = speechModelPlan(SpeechId.TinyAsr, chosen, false) { true }
        assertEquals(SpeechId.TinyAsr, ready.offered)
        assertEquals(SpeechId.TinyAsr, ready.inUse)
        assertFalse(ready.fallback)
        val notReady = speechModelPlan(SpeechId.TinyAsr, chosen, false) { it == SpeechId.Small }
        assertEquals(SpeechId.TinyAsr, notReady.offered)
        assertEquals(SpeechId.Small, notReady.inUse)
        assertTrue(notReady.fallback)
        // Setup watches the spoken pack's store for TinyASR, the model's own otherwise.
        assertEquals(TinyAsrPack.Vi.store, speechModelStore(SpeechId.TinyAsr, vi))
        assertEquals(TinyAsrPack.EnEsItPt.store, speechModelStore(SpeechId.TinyAsr, en))
        assertEquals(ModelStore.small, speechModelStore(SpeechId.Small, vi))
        assertEquals(ModelStore.small, speechModelStore(SpeechId.TinyAsr, DictationLanguage.Chinese))
        // Readiness: verified packs, whatever the (absent) single store says.
        assertTrue(modelReady(SpeechId.TinyAsr, ModelStore.State.Available, verified = true))
        assertFalse(modelReady(SpeechId.TinyAsr, ModelStore.State.Ready, verified = false))
    }

    @Test fun transcribeFallsBackToWhisperOnTheSameAudio() {
        val samples = shortArrayOf(1, 2, 3)
        fun run(result: EnglishResult, cancelled: Boolean = false): Decoded {
            var standardCalls = 0
            val decoded = transcribe(Engine.TinyAsr, samples, 3, { cancelled }, { audio, n ->
                assertSame(samples, audio); assertEquals(3, n); result
            }, { _, _ -> standardCalls++; "whisper" })
            assertEquals(if (result is EnglishResult.Text || result == EnglishResult.Silence || cancelled) 0 else 1, standardCalls)
            return decoded
        }
        assertEquals(Decoded("xin chao", RanOn.TinyAsr, null), run(EnglishResult.Text("xin chao")))
        assertEquals(Decoded("", RanOn.TinyAsr), run(EnglishResult.Silence))
        assertEquals(Decoded("whisper", RanOn.TinyAsrFallback), run(EnglishResult.Unavailable(Unready.NoFile)))
        assertEquals(Decoded("whisper", RanOn.TinyAsrFallback), run(EnglishResult.Unavailable(Unready.LoadFailed)))
        assertEquals(Decoded("whisper", RanOn.TinyAsrFallback), run(EnglishResult.Failed))
        val lowMemory = run(EnglishResult.Unavailable(Unready.LowMemory))
        assertEquals(RanOn.TinyAsrLowMemory, lowMemory.ran)
        assertTrue(lowMemory.lowMemory)
        // Discarded while TinyASR ran or failed: nothing is retried on Whisper.
        assertEquals(Decoded(null, RanOn.TinyAsr), run(EnglishResult.Failed, cancelled = true))
        assertEquals(Decoded(null, RanOn.TinyAsr), run(EnglishResult.Unavailable(Unready.NoFile), cancelled = true))
    }

    @Test fun piecesBecomeWordsWithPunctuationAndEscapesIntact() {
        // The shape libhextinyasr returns, from the host inference run: one JSON array per line.
        val json = """[{"text":"And","start":0.44,"end":0.48},{"text":"so","start":0.76,"end":0.8}]""" + "\n" +
            """[{"text":"my","start":1.08,"end":1.12},{"text":"fellow","start":1.28,"end":1.44},{"text":"Americans.","start":1.64,"end":2.2}]""" + "\n"
        assertEquals("And so my fellow Americans.", TinyAsrText.textFromPieces(json.toByteArray()))
        val vietnamese = """[{"text":"H\u00f4m","start":0.0,"end":0.04},{"text":"nay","start":0.24,"end":0.28},{"text":"nh\u00e9.","start":3.04,"end":3.08}]"""
        assertEquals("H\u00f4m nay nh\u00e9.", TinyAsrText.textFromPieces(vietnamese.toByteArray()))
        val escaped = """[{"text":"say \"hi\" \\ now","start":0.0,"end":1.0},{"text":"\ud83d\ude00","start":1.0,"end":2.0}]"""
        assertEquals("say \"hi\" \\ now \ud83d\ude00", TinyAsrText.textFromPieces(escaped.toByteArray()))
        assertEquals("", TinyAsrText.textFromPieces(ByteArray(0)))
        assertEquals("", TinyAsrText.textFromPieces("[]\n[]\n".toByteArray()))
        // A "text" mention inside a word is not a field; an unterminated tail is still read.
        assertEquals("context", TinyAsrText.textFromPieces("""[{"text":"context"""".toByteArray()))
    }
}
