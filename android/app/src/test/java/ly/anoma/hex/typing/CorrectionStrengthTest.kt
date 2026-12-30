package ly.anoma.hex.typing

import java.io.File
import ly.anoma.hex.keyboard.CorrectionStrength
import org.junit.Assert.assertEquals
import org.junit.Test

/** Keyboard › Typing › Correction › Correction strength: Light ends single-word spellings only, so the
 * multi-word reading a missed space gives ("thebcat" tapped low over the bar -> "the cat") stays as typed;
 * Standard makes it, as always. */
class CorrectionStrengthTest {
    private fun grid(): KeyGrid {
        val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        val pitch = 39.5
        val centres = LinkedHashMap<Char, KeyPoint>()
        for ((r, letters) in rows.withIndex()) for ((i, c) in letters.withIndex())
            centres[c] = KeyPoint(201 + (i - (letters.length - 1) / 2.0) * pitch, 66.5 + 56 * r)
        return KeyGrid(centres, pitch, 56.0, KeyRect(64.76, 212.0, 303.1, 257.0))
    }

    private val model by lazy { TypingModel.file(File("src/main/assets/typing/en.hextm"), "en") }

    private fun finish(strength: CorrectionStrength): String {
        val g = grid()
        val word = TypingWord(SpatialDecoder(model), spatial = true)
        word.letterSpaces = true
        word.correctionStrength = strength
        word.reset("")
        val bottom = g.centres.getValue('b').y
        for (c in "thebcat") {
            val p = g.centres.getValue(c)
            word.letter(c.toString(), p.x, p.y + if (c == 'b') 20.0 else 0.0, g)
        }
        @Suppress("UNUSED_EXPRESSION") bottom
        return word.finish(' ', KeyPoint(184.0, 234.5), g)?.replacement ?: "thebcat"
    }

    @Test fun lightLeavesAMultiWordReadingAsTypedStandardMakesIt() {
        assertEquals("the cat", finish(CorrectionStrength.Standard))
        assertEquals("thebcat", finish(CorrectionStrength.Light))
    }
}
