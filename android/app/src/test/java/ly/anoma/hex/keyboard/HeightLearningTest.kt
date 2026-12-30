package ly.anoma.hex.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Keyboard height learning (Learn from typing) and the new choice enums' pure rules: the percent is only
 * ever stored, never shown; the learning steps are slow, windowed and clamped to the height's own range. */
class HeightLearningTest {
    @Test fun belowAWindowNothingMoves() {
        assertEquals(100, HeightLearning.next(100, missed = 25, total = HeightLearning.WINDOW - 1))
        assertEquals(90, HeightLearning.next(90, missed = 0, total = 0))
    }

    @Test fun manyMissesGrowTheKeysCleanWindowsEaseThemBack() {
        // 32% corrected -> +2, 16% -> +1, a clean window -> -1, an ordinary rate -> unchanged.
        assertEquals(102, HeightLearning.next(100, missed = 8, total = 25))
        assertEquals(101, HeightLearning.next(100, missed = 4, total = 25))
        assertEquals(99, HeightLearning.next(100, missed = 0, total = 25))
        assertEquals(100, HeightLearning.next(100, missed = 2, total = 25))
    }

    @Test fun learningNeverLeavesTheHeightsRange() {
        assertEquals(CustomHeight.MAX, HeightLearning.next(CustomHeight.MAX, missed = 25, total = 25))
        assertEquals(CustomHeight.MIN, HeightLearning.next(CustomHeight.MIN, missed = 0, total = 25))
        assertEquals(CustomHeight.MIN, HeightLearning.next(10, missed = 0, total = 25).coerceAtLeast(CustomHeight.MIN))
    }

    @Test fun bandsNameHowFarTheHeightHasMoved() {
        assertEquals(0, HeightLearning.band(1f))
        assertEquals(1, HeightLearning.band(1.08f))
        assertEquals(2, HeightLearning.band(1.2f))
        assertEquals(3, HeightLearning.band(1.25f))
        assertEquals(-2, HeightLearning.band(0.94f))
        assertEquals(-3, HeightLearning.band(0.8f))
    }

    @Test fun fontPercentClampsToItsRange() {
        // This line's KeyboardFont clamp keeps a finer stored value inside the range (no step snap);
        // the Font size slider itself only offers stepped values.
        assertEquals(102, KeyboardFont.clamp(102))
        assertEquals(130, KeyboardFont.clamp(999))
        assertEquals(80, KeyboardFont.clamp(0))
        assertEquals(83, KeyboardFont.clamp(83))
        assertEquals(1f, KeyboardFont.clamp(100) / 100f)
    }

    @Test fun unknownChoiceKeysFallBackToTheDefaults() {
        assertEquals(CorrectionStrength.Standard, CorrectionStrength.of(null))
        assertEquals(CorrectionStrength.Standard, CorrectionStrength.of("gibberish"))
        assertEquals(CorrectionStrength.Light, CorrectionStrength.of("light"))
        assertEquals(SwipeSensitivity.Standard, SwipeSensitivity.of(null))
        assertEquals(SwipeSensitivity.Responsive, SwipeSensitivity.of("responsive"))
    }

    @Test fun swipeSensitivityWidensAndTightensTheDecoder() {
        val gentle = SwipeSensitivity.Gentle.parameters()
        val standard = SwipeSensitivity.Standard.parameters()
        val responsive = SwipeSensitivity.Responsive.parameters()
        assertTrue(gentle.startSigma > standard.startSigma && standard.startSigma > responsive.startSigma)
        assertTrue(gentle.nearRadius > standard.nearRadius && standard.nearRadius > responsive.nearRadius)
        assertTrue(gentle.endRadius > responsive.endRadius)
        // Standard is the tuned decoder untouched, and legacy matching is its own flag, off by default.
        assertEquals(ly.anoma.hex.typing.SwipeDecoder.Parameters(), standard)
        assertTrue(!standard.legacy && standard.copy(legacy = true).legacy)
    }
}
