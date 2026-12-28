package ly.anoma.hex.speech

import android.util.Log
import java.io.File

/** Which build of a speech library this phone runs, chosen before anything loads it.
 *
 * Two static builds ship: the baseline (armv8-a, as before) and a newer-processor build
 * (armv8.2-a+dotprod+fp16, file names carry "v82" so Labs › Diagnostics names it). The faster
 * code is only sound where every core that may run a decode thread has the dot-product and
 * half-precision instructions it uses, so the choice reads each processor's Features line in
 * /proc/cpuinfo and requires them on all of them; anything unreadable or mixed falls back to
 * the baseline, which every supported phone (minSdk 31, arm64) can run. A faster library that
 * fails to load likewise falls back. No illegal instruction can be reached by construction:
 * the baseline contains none of those instructions, and the faster one is loaded only when
 * every core advertises them. */
internal object SpeechLibraries {
    const val SPEECH = "hexspeech"
    const val SPEECH_V82 = "hexspeech_v82"
    const val ENGLISH = "hexenglish"
    const val ENGLISH_V82 = "hexenglish_v82"

    /** The features one processor advertises, one set per processor block in [cpuinfo]. A block
     * with no Features line yields an empty set; text with neither yields an empty list. */
    internal fun featuresByProcessor(cpuinfo: String): List<Set<String>> {
        val blocks = mutableListOf<MutableSet<String>>()
        var current: MutableSet<String>? = null
        for (line in cpuinfo.lineSequence()) {
            val trimmed = line.trim()
            val colon = trimmed.indexOf(':')
            if (colon < 0) continue
            val key = trimmed.substring(0, colon).trim().lowercase()
            when (key) {
                "processor" -> {
                    current = mutableSetOf()
                    blocks += current
                }
                "features" -> {
                    val features = current ?: mutableSetOf<String>().also { blocks += it; current = it }
                    for (token in trimmed.substring(colon + 1).split(Regex("\\s+"))) {
                        if (token.isNotEmpty()) features.add(token.lowercase())
                    }
                }
            }
        }
        return blocks
    }

    /** Whether every processor in [cpuinfo] has what the newer-processor build needs:
     * Advanced SIMD dot product ("asimddp", also spelled "dotprod"), half precision in both
     * its scalar ("fphp") and vector ("asimdhp") forms (or "fp16"), and the large-system
     * atomics ("atomics"), rounding double-multiply ("asimdrdm") and CRC32 ("crc32") that an
     * armv8.2-a+dotprod+fp16 build may use. The Pixel 7's cores all advertise these; an
     * armv8.0 phone's advertise none of the dot-product or half-precision ones. */
    internal fun supportsV82(cpuinfo: String): Boolean {
        val blocks = featuresByProcessor(cpuinfo)
        return blocks.isNotEmpty() && blocks.all { features ->
            "asimddp" in features || "dotprod" in features
        } && blocks.all { features ->
            "fp16" in features || ("fphp" in features && "asimdhp" in features)
        } && blocks.all { features ->
            "atomics" in features && "asimdrdm" in features && "crc32" in features
        }
    }

    /** The library to load, trying [fast] first only when the phone supports it: [tryLoad]
     * reports whether [name] loaded. Returns the name loaded, or null when neither loaded.
     * Pure, for the unit tests: it touches no Android API. */
    internal fun choose(supportsFast: Boolean, fast: String, baseline: String, tryLoad: (String) -> Boolean): String? {
        if (supportsFast && runCatching { tryLoad(fast) }.getOrDefault(false)) return fast
        return if (runCatching { tryLoad(baseline) }.getOrDefault(false)) baseline else null
    }

    /** Read once per process, shared by both speech libraries. */
    private val cpuSupportsV82: Boolean by lazy {
        supportsV82(runCatching { File("/proc/cpuinfo").readText() }.getOrDefault(""))
    }

    /** Loads [fast] when this phone supports it, else (or when that fails) [baseline], and
     * logs the variant by name — never any private data. Throws when the baseline will not
     * load, as loading the one library used to. */
    internal fun load(fast: String, baseline: String): String {
        val loaded = choose(cpuSupportsV82, fast, baseline) { name ->
            try {
                System.loadLibrary(name)
                true
            } catch (e: LinkageError) {
                false
            }
        } ?: throw UnsatisfiedLinkError(baseline)
        Log.i("HexSpeech", "speech library: $loaded")
        return loaded
    }
}
