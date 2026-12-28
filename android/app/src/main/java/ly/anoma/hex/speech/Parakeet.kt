package ly.anoma.hex.speech

/** The shared transcribe.cpp library. Null languages request Parakeet with word times.
 * Cohere returns "language\ntext", or an empty array for silence or steady noise. */
internal object Parakeet {
    init { SpeechLibraries.load(SpeechLibraries.ENGLISH_V82, SpeechLibraries.ENGLISH) }
    /** A session, or 0 when it failed ([outOfMemory] says whether memory was why). */
    external fun load(file: String, threads: Int): Long
    external fun outOfMemory(): Boolean
    external fun free(handle: Long)
    /** UTF-8: the text, then one "start\tend\tword" line per word (ms), or null when it failed or [abort] stopped it.
     * [vocabulary] is the person's own words, in order. */
    external fun decode(handle: Long, pcm: ShortArray, count: Int, vocabulary: Array<String>?, job: Long,
                        languages: Array<String>? = null): ByteArray?
    external fun abort(job: Long)
}
