package ly.anoma.hex.speech

/** Standard uses Whisper Small or the bundled Tiny. English and Nano share transcribe.cpp;
 * TinyAsr is Telegram TinyASR. An explicit Nano choice outranks the TinyASR default. */
internal enum class Engine { Standard, English, Nano, TinyAsr }

/** Faster English dictation takes English, and only English, decided from the options captured when the dictation
 * started, so changing the language before it finishes doesn't move it. Paste in English (translating Spanish) stays
 * with today's model: the faster one only writes the English it hears. So does Automatic choosing among several
 * languages. Nano can decide between supported languages itself. */
internal fun engineFor(options: SpeechOptions): Engine =
    when {
        options.useNano() -> Engine.Nano
        options.useTinyAsr() -> Engine.TinyAsr
        options.fastEnglish && SpeechId.English.supports(options.languages, options.translate) &&
            options.spoken == DictationLanguage.English && options.candidates.size <= 1 -> Engine.English
        else -> Engine.Standard
    }

/** One shared model compatibility and fallback decision for Setup, Settings and the Speech model
 * page: [offered] is the model Setup should offer (never one that cannot handle [chosen]), [inUse]
 * the engine that will really write for those languages with [translate], and [fallback] when
 * Whisper stands in for the selected model. Pure, for the tests. */
internal data class SpeechModelPlan(val offered: SpeechId, val inUse: SpeechId, val fallback: Boolean)

internal fun speechModelPlan(selected: SpeechId, chosen: List<DictationLanguage>, translate: Boolean,
                             ready: (SpeechId) -> Boolean): SpeechModelPlan {
    val offered = when {
        selected == SpeechId.Tiny ->
            if (SpeechId.Nano.supports(chosen, translate)) SpeechId.Nano else SpeechId.Small
        selected == SpeechId.TinyAsr && !TinyAsrPack.coversAll(chosen) && SpeechId.Nano.supports(chosen, translate) -> SpeechId.Nano
        selected.supports(chosen, translate) && (selected != SpeechId.TinyAsr || TinyAsrPack.coversAll(chosen)) -> selected
        else -> SpeechId.Small
    }
    val inUse = effectiveSpeechModel(selected, chosen, translate, ready)
    return SpeechModelPlan(offered, inUse, fallback = inUse != selected)
}

/** The store setup downloads and watches for [model]: its own, or for TinyASR the pack of the
 * spoken language, since TinyASR has no single file. Whisper Small when the spoken language has
 * no pack, which speechModelPlan's offered choice already excludes for a TinyASR offering. */
internal fun speechModelStore(model: SpeechId, spoken: DictationLanguage): ModelStore =
    model.store ?: TinyAsrPack.packFor(spoken)?.store ?: ModelStore.small

/** How sure the standard model must be, among [languages], before it leaves candidate 0 (the space bar's) for
 * another: 99% under 4 s of audio, 95% from 4 s. The one measured exception is asymmetric: exactly English then
 * Vietnamese (space bar on English) switches at 60% at every length; Vietnamese then English keeps the old rule.
 * Measured on Small and Tiny with 40 Vietnamese and about 20 English real-speech bench clips cut at 1.5/2.5/4/6 s;
 * Vietnamese-accented English was not measured (the English clips are native-US bench speech). Space bar on
 * English at 1.5 s: Vietnamese misses fall from 36/40 to 24/40 on Small (40/40 to 31/40 on Tiny) at 60% against
 * 99%, and no English clip reached even 50% for Vietnamese at any length (the most any reached was 1.4%), so
 * English speech is never falsely switched that way — and the 5.1 s weather clip behind the complaint sits at
 * 64% Vietnamese, under the old 95%. Space bar on Vietnamese: English is found in every clip from 2.5 s even at
 * 99% (Tiny misses one of 20 at 1.5 s either way), so 60% buys nothing there, while at 2.5 s it wrongly switches
 * Vietnamese speech to English in 6/40 clips on both models against 1/40 at 99%. Every other set, in either
 * order and with any third language added, keeps the old rule: no data here weakens them. Pure, so the choice
 * tests on the JVM; hexspeech.cpp only applies the number it is handed. */
internal fun languageSwitchThreshold(samples: Int, languages: List<DictationLanguage>): Float =
    if (languages == listOf(DictationLanguage.English, DictationLanguage.Vietnamese)) 0.60f
    else if (samples < 4 * 16_000) 0.99f
    else 0.95f

/** Why the faster model couldn't run: no verified file (missing, or failing its SHA-256), Android short of memory for
 * it (before loading it, or its load ran out), or a load that failed otherwise. */
internal enum class Unready { NoFile, LowMemory, LoadFailed }

/** What the faster model did with a dictation. */
internal sealed interface EnglishResult {
    data class Text(val text: String, val choice: LanguageChoice? = null) : EnglishResult
    data object Silence : EnglishResult
    data class Unavailable(val why: Unready) : EnglishResult
    /** It ran and failed, or the person discarded the dictation while it ran. */
    data object Failed : EnglishResult
}

/** The model that wrote a dictation, for Labs › Diagnostics' last dictation: today's, the faster one, TinyASR, or
 * today's after one of them couldn't run ([Unready] says why) or failed. */
internal enum class RanOn { Standard, Nano, NanoFallback, NanoLowMemory, Faster, NoFile, LowMemory, LoadFailed, FasterFailed, TinyAsr, TinyAsrFallback, TinyAsrLowMemory, Online, OnlineFallback }

/** What Labs › Automatic listens for the language chose for a dictation among [candidates] (the keyboard's language first):
 * the one it was written in ([chosen], an index), each candidate's probability among them and the choice's microseconds.
 * [probabilities] is null when there was one candidate, so nothing was chosen. */
internal class LanguageChoice(val candidates: List<DictationLanguage>, val chosen: Int, val probabilities: List<Double>?,
                              val micros: Long = 0) {
    val language get() = candidates[chosen]
}

/** A dictation's text (null when it failed), the model that wrote it and, with Labs › Automatic listens for the language,
 * what it chose. */
internal data class Decoded(val text: String?, val ran: RanOn = RanOn.Standard, val choice: LanguageChoice? = null) {
    /** A shortage of memory sent it to today's model. */
    val lowMemory get() = ran == RanOn.LowMemory || ran == RanOn.NanoLowMemory || ran == RanOn.TinyAsrLowMemory
}

/** Runs the non-standard engine on [pcm] when [engine] says so ([fast] is that engine's decode:
 * transcribe.cpp for English/Nano, TinyASR for TinyAsr). When it can't, or it fails, the same audio
 * goes to today's model, so nothing said is lost; only a dictation the person discarded
 * ([abandoned]) is not tried again. */
internal fun transcribe(engine: Engine, pcm: ShortArray, count: Int, abandoned: () -> Boolean,
                        fast: (ShortArray, Int) -> EnglishResult, standard: (ShortArray, Int) -> String?): Decoded {
    if (engine == Engine.Standard) return Decoded(standard(pcm, count))
    val nano = engine == Engine.Nano
    val tinyAsr = engine == Engine.TinyAsr
    val own = when {
        nano -> RanOn.Nano
        tinyAsr -> RanOn.TinyAsr
        else -> RanOn.Faster
    }
    fun fallback(why: RanOn): Decoded {
        if (abandoned()) return Decoded(null, own)
        val text = standard(pcm, count)
        return Decoded(text, when {
            tinyAsr && why == RanOn.LowMemory -> RanOn.TinyAsrLowMemory
            tinyAsr -> RanOn.TinyAsrFallback
            !nano -> why
            why == RanOn.LowMemory -> RanOn.NanoLowMemory
            else -> RanOn.NanoFallback
        })
    }
    return when (val result = fast(pcm, count)) {
        is EnglishResult.Text -> Decoded(result.text, own, result.choice)
        EnglishResult.Silence -> Decoded("", own)
        is EnglishResult.Unavailable -> fallback(when (result.why) {
            Unready.NoFile -> RanOn.NoFile
            Unready.LowMemory -> RanOn.LowMemory
            Unready.LoadFailed -> RanOn.LoadFailed
        })
        EnglishResult.Failed -> fallback(RanOn.FasterFailed)
    }
}

/** Custom vocabulary for today's model: Whisper's initial prompt, as it has always been. The faster model takes the
 * terms themselves. */
internal fun whisperPrompt(vocabulary: List<String>) = vocabulary.takeIf { it.isNotEmpty() }?.joinToString(", ")

/** A dictation shows one note. The 1-minute stop ([recording]) explains words that are missing, so it wins. */
internal fun dictationNote(recording: String?, engine: String?) = recording ?: engine

/** No probability vector is available from Cohere. Never accept a language outside the request. */
internal fun nanoResult(bytes: ByteArray?, languages: List<DictationLanguage>, vocabulary: List<String> = emptyList()): EnglishResult {
    if (bytes == null) return EnglishResult.Failed
    if (bytes.isEmpty()) return EnglishResult.Silence
    val raw = bytes.decodeToString()
    val chosen = languages.indexOfFirst { it.code == raw.substringBefore('\n') }
    val text = raw.substringAfter('\n', "").trim()
    if (chosen < 0 || text.isBlank()) return EnglishResult.Failed
    val formatted = if (languages[chosen] == DictationLanguage.English)
        runCatching { SpokenNumbers.digits(text, vocabulary) }.getOrDefault(text) else text
    return EnglishResult.Text(formatted, LanguageChoice(languages, chosen, null))
}
