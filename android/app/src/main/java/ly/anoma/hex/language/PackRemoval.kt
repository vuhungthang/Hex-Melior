package ly.anoma.hex.language

import ly.anoma.hex.speech.DictationLanguage

/** The language choices after removing a pack: unchanged. Polish stays in the chosen languages because
 * dictation and plain typing still work without its download, and an active Polish typing choice stays
 * Polish: the keyboard simply reads no pack and returns to the stand-in behaviour it had before install. */
internal data class PackRemovalPlan(
    val chosenLanguages: List<DictationLanguage>,
    val typingLanguage: DictationLanguage,
)

/** Plans removal: language choices are kept exactly as they were, whatever language is active. Pure. */
internal fun planPackRemoval(
    chosen: List<DictationLanguage>,
    typingLanguage: DictationLanguage,
): PackRemovalPlan = PackRemovalPlan(DictationLanguage.chosenLimited(chosen), typingLanguage)

/** Removes [id]'s downloaded files. It never edits language preferences and is never refused while the
 * language is active; the keyboard listens for the changed pack revision and drops its cached pack model. */
internal fun removePack(store: LanguagePackStore, id: String): PackResult = store.remove(id)
