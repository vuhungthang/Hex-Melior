package ly.anoma.hex.speech

import java.io.File
import kotlin.io.path.createTempDirectory
import ly.anoma.hex.R
import ly.anoma.hex.modelSummaryRes
import org.junit.Assert.*
import org.junit.Test

/** Findings 5, 6 and 12: what the model rows say about the real next dictation, selection that
 * follows download completion, and a single person-chosen language passed to Nano unchanged. */
class SecondAuditSpeechTest {
    private val en = DictationLanguage.English
    private val vi = DictationLanguage.Vietnamese

    private fun source(name: String): String {
        val roots = listOf("src/main/java", "../app/src/main/java", "android/app/src/main/java",
            "../../android/app/src/main/java").map(::File).filter { it.isDirectory }
        assertTrue("main sources not found from ${File("").absolutePath}", roots.isNotEmpty())
        return roots.first().walkTopDown().first { it.name == name }.readText()
    }

    private fun resource(path: String): String = File("src/main/res/$path").readText()

    @Test fun parakeetPickedWithEnglishPlusVietnameseShowsSelectedAndWhisperInUse() {
        val readyAll = { _: SpeechId -> true }
        // Parakeet handles English alone only: another chosen language sends dictation to Whisper.
        assertEquals(SpeechId.Small, effectiveSpeechModel(SpeechId.English, listOf(en, vi), false, readyAll))
        assertEquals(SpeechId.English, effectiveSpeechModel(SpeechId.English, listOf(en), false, readyAll))
        assertEquals(ModelRowKind.Selected, modelRowKind(SpeechId.English, ModelStore.State.Ready,
            verified = true, selected = SpeechId.English, inUse = SpeechId.Small, recommendNano = false))
        assertEquals(ModelRowKind.InUse, modelRowKind(SpeechId.Small, ModelStore.State.Ready,
            verified = true, selected = SpeechId.English, inUse = SpeechId.Small, recommendNano = false))
        assertEquals(SpeechId.Tiny, effectiveSpeechModel(SpeechId.English, listOf(en), false) { false })
    }

    @Test fun nanoIsRecommendedOnlyWhenItSupportsEveryChosenLanguageAndNeverUnverified() {
        val nano = SpeechId.Nano
        val es = DictationLanguage.Spanish
        assertTrue(nanoRecommended(listOf(en, vi)))
        assertTrue(nanoRecommended(listOf(es)))
        assertTrue(nanoRecommended(listOf(es), translate = false))
        assertFalse("Nano cannot translate, so not recommended while translating", nanoRecommended(listOf(es), translate = true))
        assertFalse(nanoRecommended(listOf(en, DictationLanguage.Russian)))
        assertFalse(nanoRecommended(listOf(DictationLanguage.Russian)))
        assertFalse(nanoRecommended(emptyList()))
        // The row is ready-to-use/download, not Recommended, while Spanish translation is on.
        val notRecommendedTranslating = nanoRecommended(listOf(es), translate = true)
        assertEquals(ModelRowKind.ReadyToUse, modelRowKind(nano, ModelStore.State.Ready, verified = true,
            selected = SpeechId.Small, inUse = SpeechId.Small, recommendNano = notRecommendedTranslating))
        assertEquals(ModelRowKind.NotDownloaded, modelRowKind(nano, ModelStore.State.Available, verified = false,
            selected = SpeechId.Small, inUse = SpeechId.Small, recommendNano = notRecommendedTranslating))
        // Incompatible Nano is not recommended, while downloaded it is simply ready to use.
        assertEquals(ModelRowKind.ReadyToUse, modelRowKind(nano, ModelStore.State.Ready, verified = true,
            selected = SpeechId.Small, inUse = SpeechId.Small, recommendNano = false))
        assertEquals(ModelRowKind.NotDownloaded, modelRowKind(nano, ModelStore.State.Available, verified = false,
            selected = SpeechId.Small, inUse = SpeechId.Small, recommendNano = false))
        // An unverified download is never marked In use.
        assertEquals(SpeechId.Tiny, effectiveSpeechModel(nano, listOf(en), false) { false })
        assertEquals(ModelRowKind.Selected, modelRowKind(nano, ModelStore.State.Ready, verified = false,
            selected = nano, inUse = SpeechId.Tiny, recommendNano = true))
        assertNotEquals(ModelRowKind.InUse, modelRowKind(nano, ModelStore.State.Ready, verified = false,
            selected = nano, inUse = SpeechId.Tiny, recommendNano = true))
        // Compatible Nano runs it; a translation or an unsupported language sends it to Whisper.
        val readyNano = { m: SpeechId -> m == nano || m == SpeechId.Small }
        assertEquals(nano, effectiveSpeechModel(nano, listOf(en, vi), false, readyNano))
        assertEquals(SpeechId.Small, effectiveSpeechModel(nano, listOf(en, vi), true, readyNano))
        assertEquals(SpeechId.Small, effectiveSpeechModel(nano, listOf(en, DictationLanguage.Russian), false, readyNano))
        // "Works in every language" is true for the languages Hex offers.
        assertTrue(SpeechId.Small.supportsEveryDictationLanguage())
        assertTrue(SpeechId.Tiny.supportsEveryDictationLanguage())
        assertEquals(9, nano.dictationLanguages().size)
    }

    @Test fun modelSummariesAreShortAndCarryTheTruth() {
        assertEquals(R.string.models_summary_nano, modelSummaryRes(SpeechId.Nano))
        assertEquals(R.string.models_summary_small, modelSummaryRes(SpeechId.Small))
        assertEquals(R.string.models_summary_english, modelSummaryRes(SpeechId.English))
        assertEquals(R.string.models_summary_tiny, modelSummaryRes(SpeechId.Tiny))
        val base = resource("values/strings.xml")
        assertTrue(base.contains("<string name=\"models_summary_nano\">Needs more memory</string>"))
        assertTrue(base.contains("<string name=\"models_summary_small\">All supported languages</string>"))
        assertTrue(base.contains("<string name=\"models_summary_english\">Light, English only</string>"))
        assertTrue(base.contains("<string name=\"models_summary_tiny\">Built in, less accurate</string>"))
        assertTrue(base.contains("<string name=\"models_selected\">Selected</string>"))
        assertTrue(base.contains("<string name=\"models_recommended\">Recommended</string>"))
        // No warning sentence remains on the page.
        val page = source("SpeechModelsPage.kt")
        assertFalse(page.contains("models_no_languages"))
        assertFalse(page.contains("unsupportedChosen"))
        assertFalse(page.contains("models_needs_memory"))
    }

    @Test fun singleLanguageChosenByPersonReachesNanoUnchanged() {
        val nano = SpeechOptions(Style.Polished, vi, clean = true, translate = false, model = SpeechId.Nano)
        val chosen = nano.copy(candidates = listOf(vi), languageChosenByPerson = true)
        assertEquals(listOf(vi), chosen.nanoLanguages())
        val pinned = nano.copy(languageChosenByPerson = true)
        assertEquals(listOf(vi), pinned.nanoLanguages())
        // No explicit choice yet keeps broader automatic detection.
        val automatic = nano.copy(candidates = listOf(vi))
        assertTrue(automatic.nanoLanguages().containsAll(listOf(en, vi, DictationLanguage.Spanish)))
        assertFalse(languagesChosenByPerson(null, false))
        assertTrue(languagesChosenByPerson(null, true))
        assertTrue(languagesChosenByPerson(vi, false))
        assertTrue(languagesChosenByPerson(vi, true))
        assertTrue(source("SpeechOptions.kt").contains(
            "languageChosenByPerson = languagesChosenByPerson(language, prefs.contains(\"chosenLanguages\"))"))
        // Routing thresholds and direction stay untouched.
        assertEquals(0.60f, languageSwitchThreshold(2_000, listOf(en, vi)))
        assertEquals(0.99f, languageSwitchThreshold(2_000, listOf(vi, en)))
        assertEquals(0.95f, languageSwitchThreshold(64_000, listOf(en, vi, DictationLanguage.Spanish)))
    }

    @Test fun downloadFinishingWhileSettingsIsOpenRecomputesSelection() {
        // Saved intent is Nano before its file exists; completion + verification installs it.
        val saved = SpeechId.Nano.key
        var installed = emptySet<SpeechId>()
        assertEquals(SpeechId.Tiny, SpeechId.resolve(saved, false) { it in installed })
        installed = setOf(SpeechId.Nano) // download verified and installed
        assertEquals(SpeechId.Nano, SpeechId.resolve(saved, false) { it in installed })
        // The Settings/Home observers follow both the preference revision and install/verify state.
        val page = source("SpeechModelsPage.kt")
        assertTrue(page.contains("internal fun selectedSpeechModel"))
        assertTrue(page.contains("ModelStore.nano.state.collectAsState()"))
        assertTrue(page.contains("ModelStore.small.state.collectAsState()"))
        assertTrue(page.contains("ModelStore.english.state.collectAsState()"))
        assertTrue(page.contains("ModelStore.nano.installTicks.collectAsState()"))
        assertTrue(page.contains("remember(revision, nanoState"))
        assertTrue(source("HexSettings.kt").contains("selectedSpeechModel(speech, revision)"))
        assertTrue(source("MainActivity.kt").contains("selectedSpeechModel(speech, page)"))
    }

    @Test fun modelPlanIsSharedBySetupSettingsAndSpeechModelPage() {
        val ru = DictationLanguage.Russian
        val no = DictationLanguage.Norwegian
        val allReady = { _: SpeechId -> true }

        // Setup never offers a model that cannot handle the chosen languages: Norwegian with Tiny
        // offers Whisper Small, never Nano (which does not support Norwegian).
        val tinyNo = speechModelPlan(SpeechId.Tiny, listOf(no), false, allReady)
        assertEquals(SpeechId.Small, tinyNo.offered)
        assertNotEquals(SpeechId.Nano, tinyNo.offered)
        assertTrue(tinyNo.offered.supports(listOf(no), false))
        assertEquals(SpeechId.Tiny, tinyNo.inUse)
        assertFalse(tinyNo.fallback)
        // Compatible Tiny still offers Nano as before.
        assertEquals(SpeechId.Nano, speechModelPlan(SpeechId.Tiny, listOf(en, vi), false, allReady).offered)
        for (selected in SpeechId.entries) {
            for (chosen in listOf(listOf(en), listOf(en, vi), listOf(no), listOf(ru),
                listOf(DictationLanguage.Chinese), listOf(DictationLanguage.German))) {
                for (translate in listOf(false, true)) {
                    val plan = speechModelPlan(selected, chosen, translate, allReady)
                    assertNotEquals(SpeechId.Tiny, plan.offered)
                    assertTrue("$selected offered ${plan.offered} for $chosen (translate=$translate)",
                        plan.offered.supports(chosen, translate))
                }
            }
        }

        // Settings names the engine really used and notes Whisper fallback.
        val fallbackSmall = speechModelPlan(SpeechId.Nano, listOf(ru), false, allReady)
        assertEquals(SpeechId.Small, fallbackSmall.inUse)
        assertEquals("Whisper Small", fallbackSmall.inUse.title)
        assertTrue(fallbackSmall.fallback)
        val fallbackTiny = speechModelPlan(SpeechId.Nano, listOf(ru), false) { it == SpeechId.Nano }
        assertEquals(SpeechId.Tiny, fallbackTiny.inUse)
        assertTrue(fallbackTiny.fallback)
        val parakeetVi = speechModelPlan(SpeechId.English, listOf(en, vi), false, allReady)
        assertEquals(SpeechId.Small, parakeetVi.offered)
        assertEquals(SpeechId.Small, parakeetVi.inUse)
        assertTrue(parakeetVi.fallback)
        val englishOnly = speechModelPlan(SpeechId.English, listOf(en), false, allReady)
        assertEquals(SpeechId.English, englishOnly.offered)
        assertEquals(SpeechId.English, englishOnly.inUse)
        assertFalse(englishOnly.fallback)
        assertFalse(speechModelPlan(SpeechId.Tiny, listOf(no), false, allReady).fallback)

        // Readiness: Tiny always, a download only once verified and ready.
        assertTrue(modelReady(SpeechId.Tiny, ModelStore.State.Available, verified = false))
        assertFalse(modelReady(SpeechId.Nano, ModelStore.State.Ready, verified = false))
        assertFalse(modelReady(SpeechId.Small, ModelStore.State.Available, verified = true))
        assertTrue(modelReady(SpeechId.English, ModelStore.State.Ready, verified = true))

        // One shared call feeds Setup, Settings and the Speech model page.
        val setup = source("MainActivity.kt")
        assertTrue(setup.contains("val setupPlan = speechModelPlan(savedModel, speech.chosenLanguages"))
        assertTrue(setup.contains("val setupModel = setupPlan.offered"))
        val settings = source("HexSettings.kt")
        assertTrue(settings.contains("speechModelPlan(selectedModel, chosenNow, translate, ready)"))
        assertTrue(settings.contains("modelPlan.inUse.title"))
        assertTrue(settings.contains("R.string.languages_using_whisper"))
        assertFalse(settings.contains("languages_model_missing"))
        val page = source("SpeechModelsPage.kt")
        assertTrue(page.contains("speechModelPlan(selected, chosen, translate, ready).inUse"))
    }

    @Test fun recommendationPassesTheRealTranslationState() {
        val page = source("SpeechModelsPage.kt")
        assertTrue(page.contains("nanoRecommended(chosen, translate)"))
        val catalogue = source("SpeechCatalogue.kt")
        assertTrue(catalogue.contains("internal fun nanoRecommended(chosen: List<DictationLanguage>, translate: Boolean"))
        assertFalse(catalogue.contains("SpeechId.Nano.supports(chosen, false)"))
    }

    @Test fun installOrDeleteBumpsTheInstallTicksObserversWatch() {
        val dir = createTempDirectory().toFile()
        try {
            val store = ModelStore.english
            val before = store.installTicks.value
            store.deleteIn(dir)
            assertTrue(store.installTicks.value > before)
        } finally {
            dir.delete()
        }
    }
}
