package ly.anoma.hex

import java.io.File
import ly.anoma.hex.speech.ModelStore
import ly.anoma.hex.speech.SpeechId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Finding 7: Practice confirms from the completed dictation's actual engine information; when
 * it is unavailable (or not the built-in model) the attribution is omitted. */
class PracticeNoteTest {
    private fun source(name: String): String {
        val roots = listOf("src/main/java", "../app/src/main/java", "android/app/src/main/java",
            "../../android/app/src/main/java").map(::File).filter { it.isDirectory }
        assertTrue("main sources not found from ${File("").absolutePath}", roots.isNotEmpty())
        return roots.first().walkTopDown().first { it.name == name }.readText()
    }

    @Test fun homeAsksToChooseHexUntilItIsTheSelectedKeyboard() {
        assertEquals(R.string.practice_placeholder_choose, practicePlaceholderRes(keyboardChosen = false))
        assertEquals(R.string.practice_placeholder, practicePlaceholderRes(keyboardChosen = true))
        val base = File("src/main/res/values/strings.xml").readText()
        assertTrue(base.contains("<string name=\"practice_placeholder_choose\">Choose Hex to start</string>"))
        assertTrue(source("MainActivity.kt").contains("practicePlaceholderRes(setup.chosen)"))
    }

    @Test fun practiceNoteUsesTheActualEngineAndOmitsUnknownAttribution() {
        val loading = ModelStore.State.Loading(40)
        val ready = ModelStore.State.Ready
        val available = ModelStore.State.Available
        // Online success, a downloaded model, or an unknown engine: no built-in attribution.
        assertEquals(PracticeNoteKind.Done, practiceNoteKind(null, loading))
        assertEquals(PracticeNoteKind.Done, practiceNoteKind(SpeechId.Nano, loading))
        assertEquals(PracticeNoteKind.Done, practiceNoteKind(SpeechId.Small, available))
        assertEquals(PracticeNoteKind.Done, practiceNoteKind(SpeechId.English, ready))
        // A download finishing during transcription never turns a downloaded dictation into built-in.
        assertEquals(PracticeNoteKind.Done, practiceNoteKind(SpeechId.Nano, ready))
        // The built-in model actually wrote it: say so, with its download state when relevant.
        assertEquals(PracticeNoteKind.BuiltIn, practiceNoteKind(SpeechId.Tiny, available))
        assertEquals(PracticeNoteKind.BuiltInLoading, practiceNoteKind(SpeechId.Tiny, loading))
        assertEquals(PracticeNoteKind.BuiltInReady, practiceNoteKind(SpeechId.Tiny, ready))
    }
}
