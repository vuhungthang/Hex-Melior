package ly.anoma.hex.speech

/** Stable keys in speech preferences. The integer is the Whisper JNI contract, independent of
 * catalogue order. Tiny is bundled and can always handle a translation or a missing download. */
internal enum class SpeechId(val key: String, val title: String, val store: ModelStore?, val codes: Set<String>,
                             val whisperId: Int = -1) {
    Nano("cohere-2-nano", "Cohere Transcribe 2 Nano", ModelStore.nano,
        setOf("ar", "de", "el", "en", "es", "fr", "it", "ja", "ko", "nl", "pl", "pt", "vi", "zh")),
    Small("whisper-small", "Whisper Small", ModelStore.small, DictationLanguage.entries.map { it.code }.toSet(), 1),
    English("parakeet", "Parakeet 110M", ModelStore.english, setOf("en")),
    /** Telegram TinyASR, the default engine where no model was picked by hand: per-language
     * packs (TinyAsrPack), downloaded on request. Its codes are every dictation language's;
     * support is per-pack (TinyAsrPack.coversAll), and until a pack is verified Whisper stands
     * in locally. Like Whisper it cannot translate (whisperId -1). */
    TinyAsr("tinyasr", "TinyASR", null, DictationLanguage.entries.map { it.code }.toSet()),
    Tiny("tiny", "Whisper Tiny", null, Small.codes, 0);

    fun supports(languages: List<DictationLanguage>, translate: Boolean) =
        (!translate || whisperId >= 0) && languages.isNotEmpty() && languages.all { it.code in codes }

    /** The dictation languages this model can write, in catalogue order. */
    fun dictationLanguages(): List<DictationLanguage> =
        DictationLanguage.available.filter { it.code in codes }

    /** Whether this model writes every dictation language the app offers. */
    fun supportsEveryDictationLanguage(): Boolean =
        dictationLanguages().size == DictationLanguage.available.size

    /** The chosen dictation languages this model cannot write (the model row's short warning
     * names these; speech then goes to Whisper instead). */
    fun unsupportedChosen(chosen: List<DictationLanguage>): List<DictationLanguage> =
        chosen.filter { it.code !in codes }

    /** How a model row's note names its languages: [All] only when it truly covers every
     * dictation language offered, [Single] the one language's name, else [Count]. */
    fun langNote(): ModelLangNote = when {
        supportsEveryDictationLanguage() -> ModelLangNote.All
        dictationLanguages().size == 1 -> ModelLangNote.Single
        else -> ModelLangNote.Count
    }

    companion object {
        val downloads = entries.filter { it.store != null }

        /** The choice to save when [asked]'s download starts, or null to keep a working choice as it is.
         * TinyASR is the no-choice default, so (like the bundled Tiny before it) asking for a
         * download while it is only the fallback selects the asked model once that lands. */
        fun afterDownloadAsked(current: SpeechId, asked: SpeechId): SpeechId? =
            asked.takeIf { current == Tiny || current == TinyAsr }

        /** Preserve pre-picker installs and hand-made choices. Download completion alone never
         * overrides a saved preference. With nothing saved (a fresh install, or an upgrade that
         * never reached the picker) TinyASR is the default engine for supported languages;
         * Whisper still writes until its pack is downloaded and verified (effectiveSpeechModel).
         * An unknown saved key keeps the old Whisper fallback rather than guessing. */
        fun resolve(saved: String?, legacyEnglish: Boolean, installed: (SpeechId) -> Boolean): SpeechId {
            if (saved == null) {
                if (legacyEnglish) return English
                return TinyAsr
            }
            val requested = entries.firstOrNull { it.key == saved } ?: return if (installed(Small)) Small else Tiny
            if (requested == Tiny || requested == TinyAsr || installed(requested)) return requested
            return if (installed(Small)) Small else Tiny
        }
    }
}

/** The model is captured with the recording. If any candidate is unsupported, Whisper must
 * decide the language. Dropping a candidate could silently force speech into another language. */
internal fun SpeechOptions.useNano() = model == SpeechId.Nano && model.supports(languages, translate)

/** Whether TinyASR writes this dictation: it is the selected (or default) model, translation is
 * off (TinyASR transcribes only), and every language it may hear has a pack. Which pack is
 * downloaded and verified is a runtime check in SpeechModel, whose failure falls back to
 * Whisper on the same audio, so this stays a pure routing question. */
internal fun SpeechOptions.useTinyAsr() =
    model == SpeechId.TinyAsr && !translate && languages.isNotEmpty() && TinyAsrPack.coversAll(languages)

/** When Automatic has no second language configured, let Nano detect any language Hex
 * can format. Keep the user's explicit choice and multi-language lists unchanged: one
 * language the person chose is passed to Nano exactly as chosen. Only the Nano decoder
 * sees the wider list, and only when no explicit choice was made. Whisper fallback keeps
 * its own candidate limit. */
internal fun SpeechOptions.nanoLanguages(): List<DictationLanguage> =
    if (candidates.size == 1 && useNano() && !languageChosenByPerson) SpeechId.Nano.dictationLanguages()
    else languages

/** Whether the dictation languages were chosen by the person (a pinned language or one saved
 * in Settings), rather than a fresh install's default. Pure, for the tests. */
internal fun languagesChosenByPerson(pinned: DictationLanguage?, savedChosen: Boolean): Boolean =
    pinned != null || savedChosen

internal fun nanoMemoryAvailable(low: Boolean, available: Long, threshold: Long) =
    !low && available - threshold >= 850_000_000L

/** How a model row reads at a glance: in use (the model that will really write the next dictation),
 * selected but not able to handle the chosen languages (or not verified), recommended when it is
 * not, ready to tap and use, still checking its download, not downloaded, downloading, waiting, or
 * failed. Pure (the download state arrives as a value), for the tests. */
internal enum class ModelRowKind { InUse, Selected, Recommended, ReadyToUse, Checking, NotDownloaded, Downloading, Waiting, Failed }

/** Whether [model] is ready to write now: the built-in Tiny always, a download only once verified.
 * TinyASR's [verified] already means its packs for the chosen languages are unpacked and
 * hash-verified (TinyAsrModels.readyFor), so its store state carries nothing. Pure. */
internal fun modelReady(model: SpeechId, state: ModelStore.State, verified: Boolean): Boolean = when (model) {
    SpeechId.Tiny -> true
    SpeechId.TinyAsr -> verified
    SpeechId.Nano, SpeechId.Small, SpeechId.English -> state == ModelStore.State.Ready && verified
}

/** The model that will actually handle the next dictation with [chosen] languages when [selected] is
 * saved: the selected model when its download is verified and it supports the languages, otherwise
 * Whisper Small when verified, else the built-in Whisper Tiny. Never marks an unverified download
 * as active. Pure, for the tests. */
internal fun effectiveSpeechModel(selected: SpeechId, chosen: List<DictationLanguage>, translate: Boolean,
                                  ready: (SpeechId) -> Boolean): SpeechId {
    if (selected == SpeechId.Tiny) return SpeechId.Tiny
    val whisper = if (ready(SpeechId.Small)) SpeechId.Small else SpeechId.Tiny
    if (!ready(selected)) return whisper
    return when (selected) {
        SpeechId.Nano -> if (selected.supports(chosen, translate)) SpeechId.Nano else whisper
        SpeechId.English -> if (chosen.distinct().size == 1 && selected.supports(chosen, translate)) SpeechId.English else whisper
        SpeechId.Small -> if (selected.supports(chosen, translate)) SpeechId.Small else whisper
        SpeechId.TinyAsr -> if (TinyAsrPack.coversAll(chosen) && selected.supports(chosen, translate)) SpeechId.TinyAsr else whisper
        SpeechId.Tiny -> SpeechId.Tiny
    }
}

/** Nano is recommended only when it can handle every chosen language in the real translation
 * state: translating dictation needs a Whisper engine, so Nano is not recommended while on. Pure. */
internal fun nanoRecommended(chosen: List<DictationLanguage>, translate: Boolean = false): Boolean =
    chosen.isNotEmpty() && SpeechId.Nano.supports(chosen, translate)

/** How a model row in [state] presents when [selected] is the saved choice and [inUse] the model
 * that will really handle the next dictation ([verified] = its download's checksum passed). Nano is
 * the recommended model whenever it is not in use or selected, only when [recommendNano] says it
 * supports every chosen language, and except while its download is under way, waiting or failed,
 * where the state speaks instead. */
internal fun modelRowKind(model: SpeechId, state: ModelStore.State, verified: Boolean, selected: SpeechId,
                          inUse: SpeechId = selected, recommendNano: Boolean = true): ModelRowKind {
    val recommended = model == SpeechId.Nano && recommendNano
    return when {
        state is ModelStore.State.Loading -> ModelRowKind.Downloading
        state == ModelStore.State.WaitingForWifi -> ModelRowKind.Waiting
        state is ModelStore.State.Retry -> ModelRowKind.Failed
        model == inUse && state == ModelStore.State.Ready && verified && inUse != SpeechId.Tiny -> ModelRowKind.InUse
        state == ModelStore.State.Ready && model == selected && model != inUse -> ModelRowKind.Selected
        state == ModelStore.State.Ready && !verified -> ModelRowKind.Checking
        state == ModelStore.State.Available -> if (recommended) ModelRowKind.Recommended else ModelRowKind.NotDownloaded
        state == ModelStore.State.Ready -> if (recommended) ModelRowKind.Recommended else ModelRowKind.ReadyToUse
        else -> ModelRowKind.ReadyToUse
    }
}

/** How a model's note names its languages (see [SpeechId.langNote]). */
internal enum class ModelLangNote { All, Single, Count }
