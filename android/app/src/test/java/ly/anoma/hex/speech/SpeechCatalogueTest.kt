package ly.anoma.hex.speech

import java.io.File
import java.io.RandomAccessFile
import java.net.URL
import kotlin.io.path.createTempDirectory
import org.junit.Assert.*
import org.junit.Test

class SpeechCatalogueTest {
    private val vi = DictationLanguage.Vietnamese
    private val en = DictationLanguage.English
    private val nano = SpeechOptions(Style.Polished, vi, clean = true, translate = false, model = SpeechId.Nano)
    private val store = ModelStore.nano

    @Test fun catalogueHasStableFilesAndDistinctWhisperIdentities() {
        assertEquals(listOf(SpeechId.Nano, SpeechId.Small, SpeechId.English), SpeechId.downloads)
        assertEquals(listOf(335, 190, 135), SpeechId.downloads.map { it.store!!.megabytes })
        assertEquals(334728224L, store.size)
        assertEquals("96685bb54510d43e6cd7c729d02931a232466721cc4de3cec5d5d4f3438bcf81", store.hash)
        assertEquals("whisper-small-ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb.bin", ModelStore.small.fileName)
        assertEquals(190085487L, ModelStore.small.size)
        for (model in SpeechId.downloads) {
            val file = requireNotNull(model.store)
            assertTrue(file.url.matches(Regex("https://huggingface.co/.+/resolve/[0-9a-f]{40}/[^/]+")))
            assertTrue(file.hash.matches(Regex("[0-9a-f]{64}")))
        }
        assertEquals(0, SpeechId.Tiny.whisperId)
        assertEquals(1, SpeechId.Small.whisperId)
        assertEquals(-1, nano.model.whisperId)
    }

    @Test fun modelRowLanguageNotesComeFromTheCatalogue() {
        // Whisper Small/Tiny cover every dictation language offered; Nano covers 9 of them;
        // Parakeet English only. "All languages" is claimed only when it is true.
        assertEquals(ModelLangNote.All, SpeechId.Small.langNote())
        assertEquals(ModelLangNote.All, SpeechId.Tiny.langNote())
        assertEquals(ModelLangNote.Count, SpeechId.Nano.langNote())
        assertEquals(9, SpeechId.Nano.dictationLanguages().size)
        // The true intersection: offered (15) en es de no fr it nl pt pl ru hu sv tr id vi,
        // Nano's codes (14) ar de el en es fr it ja ko nl pl pt vi zh. In both: these 9.
        // Nano-only (not offered for dictation): ar el ja ko zh. Offered but not recognised: no ru hu sv tr id.
        // Portuguese is one offered entry (Brazil+Portugal) and counts once; Norwegian no/nb/nn is one entry.
        assertEquals(listOf("en", "es", "de", "fr", "it", "nl", "pt", "pl", "vi"),
            SpeechId.Nano.dictationLanguages().map { it.code })
        assertEquals(emptyList<DictationLanguage>(), SpeechId.Nano.unsupportedChosen(listOf(en, vi)))
        assertEquals(listOf(vi), SpeechId.English.unsupportedChosen(listOf(en, vi)))
        assertEquals(listOf(DictationLanguage.Russian), SpeechId.Nano.unsupportedChosen(listOf(DictationLanguage.Russian)))
        assertEquals(ModelLangNote.Single, SpeechId.English.langNote())
        assertEquals(listOf(DictationLanguage.English), SpeechId.English.dictationLanguages())
        assertTrue(SpeechId.Small.supportsEveryDictationLanguage())
        assertFalse(SpeechId.Nano.supportsEveryDictationLanguage())
        // An unsupported chosen language is exactly one outside the model's codes (the row warning).
        assertFalse(SpeechId.English.dictationLanguages().contains(vi))
        assertTrue(SpeechId.Nano.dictationLanguages().contains(vi))
    }

    @Test fun modelRowKindsCoverEveryRowState() {
        val ready = ModelStore.State.Ready
        val available = ModelStore.State.Available
        fun kind(model: SpeechId, state: ModelStore.State, verified: Boolean = true, selected: SpeechId = SpeechId.Small) =
            modelRowKind(model, state, verified, selected)
        // In use and the recommended model when it is not.
        assertEquals(ModelRowKind.InUse, kind(SpeechId.Small, ready))
        assertEquals(ModelRowKind.InUse, kind(SpeechId.Nano, ready, selected = SpeechId.Nano))
        assertEquals(ModelRowKind.Recommended, kind(SpeechId.Nano, ready))
        assertEquals(ModelRowKind.Recommended, kind(SpeechId.Nano, available))
        // Ready to tap and use; still checking its download until verified.
        assertEquals(ModelRowKind.ReadyToUse, kind(SpeechId.English, ready))
        assertEquals(ModelRowKind.Checking, kind(SpeechId.English, ready, verified = false))
        // Not downloaded, downloading, waiting, failed.
        assertEquals(ModelRowKind.NotDownloaded, kind(SpeechId.English, available))
        assertEquals(ModelRowKind.Downloading, kind(SpeechId.Small, ModelStore.State.Loading(42), verified = false))
        assertEquals(ModelRowKind.Waiting, kind(SpeechId.Small, ModelStore.State.WaitingForWifi, verified = false))
        assertEquals(ModelRowKind.Failed, kind(SpeechId.Small, ModelStore.State.Retry(ModelStore.Problem.Connection), verified = false))
    }

    @Test fun oldInstallsRestartMissingFilesAndUnknownChoices() {
        val files = mutableSetOf(SpeechId.Small, SpeechId.English)
        fun read(key: String?, legacy: Boolean = false) = SpeechId.resolve(key, legacy, files::contains)
        // Nothing saved: TinyASR is the default engine (Whisper still writes until its pack is
        // downloaded; see TinyAsrTest). The legacy faster-English opt-in still resolves first.
        assertEquals(SpeechId.TinyAsr, read(null))
        assertEquals(SpeechId.English, read(null, true))
        assertEquals(SpeechId.Small, read("unknown", true))
        assertEquals(SpeechId.Small, read(SpeechId.Nano.key))
        files.add(SpeechId.Nano)
        assertEquals(SpeechId.Small, read(SpeechId.Small.key))
        assertEquals(SpeechId.Nano, read(SpeechId.Nano.key))
        files.remove(SpeechId.Nano)
        assertEquals(SpeechId.Small, read(SpeechId.Nano.key))
        files.clear()
        assertEquals(SpeechId.Tiny, read(SpeechId.Small.key))
        assertEquals(SpeechId.TinyAsr, read(null))
        assertEquals(SpeechId.TinyAsr, read(SpeechId.TinyAsr.key))
    }

    @Test fun aDownloadReplacesOnlyTheBundledFallback() {
        for (asked in SpeechId.downloads) {
            assertEquals(asked, SpeechId.afterDownloadAsked(SpeechId.Tiny, asked))
            for (current in SpeechId.downloads) assertNull(SpeechId.afterDownloadAsked(current, asked))
            // Saved before the file exists: Tiny until then, the asked model afterwards.
            assertEquals(SpeechId.Tiny, SpeechId.resolve(asked.key, false) { false })
            assertEquals(asked, SpeechId.resolve(asked.key, false) { it == asked })
        }
        // Nothing saved: the TinyASR default itself, never a download finishing elsewhere.
        assertEquals(SpeechId.TinyAsr, SpeechId.resolve(null, false) { it == SpeechId.Small })
        // Asking for a download while TinyASR is only the default selects the asked model, as
        // asking while on the bundled Tiny did; a hand-picked model is never replaced.
        for (asked in SpeechId.downloads) {
            assertEquals(asked, SpeechId.afterDownloadAsked(SpeechId.TinyAsr, asked))
        }
        assertEquals(SpeechId.TinyAsr, SpeechId.afterDownloadAsked(SpeechId.Tiny, SpeechId.TinyAsr))
        assertNull(SpeechId.afterDownloadAsked(SpeechId.Small, SpeechId.TinyAsr))
    }

    @Test fun translationAndEveryUnsupportedCandidateGoToWhisper() {
        assertEquals(14, SpeechId.Nano.codes.size)
        for (language in DictationLanguage.entries) {
            val expected = if (language.code in setOf("en","vi","es","de","fr","it","nl","pt","pl","zh")) Engine.Nano else Engine.Standard
            assertEquals(expected, engineFor(nano.copy(spoken = language)))
            assertEquals(expected, engineFor(nano.copy(candidates = listOf(vi, language))))
            assertTrue(SpeechId.Tiny.supports(listOf(language), false))
        }
        assertEquals(Engine.Standard, engineFor(nano.copy(spoken = DictationLanguage.Spanish, translate = true)))
        assertEquals(Engine.Standard, engineFor(nano.copy(model = SpeechId.English, fastEnglish = true)))
        assertEquals(Engine.English, engineFor(nano.copy(spoken = en, model = SpeechId.English, fastEnglish = true)))
    }

    @Test fun automaticKeepsSupportedCandidatesAndFormatsTheDetectedLanguage() {
        assertEquals(listOf(vi), nano.nanoLanguages())
        val automatic = nano.copy(candidates = listOf(vi)).nanoLanguages()
        assertTrue(automatic.containsAll(listOf(en, vi, DictationLanguage.Spanish)))
        assertFalse(DictationLanguage.Russian in automatic)
        assertFalse(DictationLanguage.Chinese in automatic)
        for (pair in listOf(listOf(en, vi), listOf(en, DictationLanguage.Russian))) {
            assertEquals(pair, nano.copy(candidates = pair).nanoLanguages())
        }
        val result = nanoResult("en\ntwenty five dollars".toByteArray(), listOf(vi, en)) as EnglishResult.Text
        assertEquals(en, result.choice!!.language)
        assertEquals("$25", result.text)
        assertEquals(EnglishResult.Failed, nanoResult("fr\nsalut".toByteArray(), listOf(vi, en)))
        assertEquals(EnglishResult.Failed, nanoResult("vi".toByteArray(), listOf(vi)))
    }

    @Test fun captureKeepsItsRouteAndDeletionUsesTheSameAudioForFallback() {
        val recording = nano
        val next = recording.copy(model = SpeechId.Small)
        assertEquals(Engine.Standard, engineFor(next))
        val samples = shortArrayOf(3, 1, 4)
        val result = transcribe(engineFor(recording), samples, 3, { false },
            { _, _ -> EnglishResult.Unavailable(Unready.NoFile) },
            { audio, n -> assertSame(samples, audio); assertEquals(3, n); "fallback" })
        assertEquals(Decoded("fallback", RanOn.NanoFallback), result)
    }

    @Test fun silenceAndCancelledJobsNeverRunWhisperButEmptySpeechDoes() {
        var calls = 0
        fun run(result: EnglishResult, cancelled: Boolean = false) =
            transcribe(Engine.Nano, ShortArray(1), 1, { cancelled }, { _, _ -> result }, { _, _ -> calls++; "" })
        assertEquals("", run(nanoResult(byteArrayOf(), listOf(vi))).text)
        assertNull(run(EnglishResult.Failed, true).text)
        assertEquals(0, calls)
        assertEquals("", run(nanoResult("vi\n ".toByteArray(), listOf(vi))).text)
        assertEquals(1, calls)
        assertTrue(run(EnglishResult.Unavailable(Unready.LowMemory)).lowMemory)
        assertEquals(RanOn.NanoFallback, run(EnglishResult.Unavailable(Unready.LoadFailed)).ran)
        assertEquals(3, calls)
    }

    @Test fun lowMemoryIncludesTheSystemReserve() {
        assertFalse(nanoMemoryAvailable(true, 2_000_000_000L, 100_000_000))
        assertFalse(nanoMemoryAvailable(false, 900_000_000, 100_000_000))
        assertTrue(nanoMemoryAvailable(false, 950_000_000, 100_000_000))
    }

    @Test fun resumeRejectsWrongRangesAndAccountsForThePartialFile() {
        assertFalse(store.hasSpace(store.size + 8_000_000, 0))
        assertTrue(store.hasSpace(store.size, 10_000_000))
        assertTrue(store.resumes("bytes 700-334728223/334728224", 700))
        assertFalse(store.resumes("bytes 0-334728223/334728224", 700))
        assertFalse(store.resumes("bytes 700-334728223/334728225", 700))
        assertFalse(store.resumes(null, 700))
        assertTrue(store.permits(URL(store.url)))
        assertTrue(store.permits(URL("https://us.aws.cdn.hf.co/path")))
        assertFalse(store.permits(URL("https://huggingface.co.invalid/")))
        assertFalse(store.permits(URL("http://huggingface.co/")))
        assertFalse(store.permits(URL("https://wrong@huggingface.co/")))
        assertFalse(store.permits(URL("https://huggingface.co:8888/")))
    }

    @Test fun cancelAndRestartDoNotLetTheOldTransferPublishOrCleanUpTheNewFile() {
        val dir = createTempDirectory().toFile()
        try {
            val old = store.begin()
            store.deleteIn(dir)
            val fresh = store.begin()
            val part = File(dir, store.fileName.substringBeforeLast('.') + ".part")
            store.owned(fresh) { part.writeText("partial") }
            assertThrows(ModelStore.Deleted::class.java) { store.owned(old) { part.delete() } }
            assertTrue(store.endedStopped(old, dir))
            assertEquals("partial", part.readText())
            assertNull(store.installedIn(dir))
            assertFalse(store.endedStopped(fresh, dir))
        } finally { store.deleteIn(dir); dir.delete() }
    }

    @Test fun wrongLengthAndSameSizeCorruptionCannotBeUsed() {
        val dir = createTempDirectory().toFile()
        try {
            val file = File(dir, store.fileName)
            file.writeText("short")
            assertNull(store.verifiedIn(dir))
            RandomAccessFile(file, "rw").use { it.setLength(store.size) }
            assertNotNull(store.installedIn(dir))
            assertNull(store.verifiedIn(dir))
            assertNull(store.installedIn(dir))
            assertEquals(ModelStore.State.Available, store.state.value)
        } finally { store.deleteIn(dir); dir.delete() }
    }
}
