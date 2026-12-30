package ly.anoma.hex.keyboard

import kotlin.math.roundToInt
import ly.anoma.hex.typing.SwipeDecoder

/** Keyboard › Typing › Correction › Correction strength: how much a space or closing mark may change the word
 * it ends. Light corrects single-word spellings only (no joins, no revisions of the word before, no multi-word
 * splits); Standard is today's behaviour; Strong also revises the word before even when it was typed with an
 * apostrophe of its own. Standard until another is chosen. */
internal enum class CorrectionStrength(val key: String) {
    Light("light"), Standard("standard"), Strong("strong");

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: Standard
    }
}

/** Keyboard › Swipe typing › Swipe sensitivity: how loosely a swipe's path may stray from a word's keys.
 * Standard is the tuned decoder's own spread; Gentle widens every spread (looser swipes read more words),
 * Responsive tightens them (only swipes close to the keys count). */
internal enum class SwipeSensitivity(val key: String) {
    Gentle("gentle"), Standard("standard"), Responsive("responsive");

    fun parameters(): SwipeDecoder.Parameters = when (this) {
        Gentle -> SwipeDecoder.Parameters(
            startRadius = 2.0, endRadius = 2.5, nearRadius = 1.8,
            startSigma = 0.42, endSigma = 0.42, startStraySigma = 1.1, endStraySigma = 1.2)
        Standard -> SwipeDecoder.Parameters()
        Responsive -> SwipeDecoder.Parameters(
            startRadius = 1.3, endRadius = 1.7, nearRadius = 1.25,
            startSigma = 0.22, endSigma = 0.22, startStraySigma = 0.55, endStraySigma = 0.65)
    }

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: Standard
    }
}

/** Keyboard height's learned share, in the same 75–125 range as [CustomHeight] but never shown as a number:
 * typing signals (words ended, and among them the ones autocorrect had to fix) move it slowly, a point or two
 * at a time, and only once enough words have been typed since the last move or manual drag to read as a
 * signal at all. Many fixes mean keys are being missed, so the keys grow; a long run without a fix eases
 * them back toward the middle. */
internal object HeightLearning {
    /** Words typed between evaluations: below this, no signal is read yet. */
    const val WINDOW = 25
    const val HIGH_RATE = 0.30
    const val MID_RATE = 0.15

    /** The next percent for [current] after [total] words of which [missed] were corrected: unchanged below
     * [WINDOW] words, +2 when at least 30% needed fixing, +1 at 15%, −1 after a clean window (under 2%
     * corrected), else unchanged; always inside [CustomHeight]'s range. */
    fun next(current: Int, missed: Int, total: Int): Int {
        val from = CustomHeight.clamp(current)
        if (total < WINDOW) return from
        val rate = missed.toDouble() / total
        val delta = when {
            rate >= HIGH_RATE -> 2
            rate >= MID_RATE -> 1
            rate < 0.02 -> -1
            else -> 0
        }
        return CustomHeight.clamp(from + delta)
    }

    /** How far [share] sits from the middle (1), as a band the height row's summary names: −3..−1 shorter,
     * 0 the middle itself, 1..3 taller. Bands are wide, so ordinary learning reads as "Auto" until it has
     * clearly moved. */
    fun band(share: Float): Int = when {
        share < 0.875f -> -3
        share < 0.97f -> -2
        share < 1.03f -> 0
        share < 1.13f -> 1
        share < 1.22f -> 2
        else -> 3
    }

    /** [percent] as a share, for [band]. */
    fun share(percent: Int) = CustomHeight.clamp(percent) / 100f

    /** A percent as a share, rounded, for comparing against a built keyboard's share. */
    fun percentOf(share: Float) = (share * 100).roundToInt()
}
