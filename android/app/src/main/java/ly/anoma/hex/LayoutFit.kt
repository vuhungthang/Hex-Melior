package ly.anoma.hex

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Whether the item widths fit on one line in [availableWidth] with [gap] between each. An unknown,
 * zero or negative width says no: stack so nothing is squeezed or cut off. Pure, for the tests. */
internal fun fitsOnOneLine(availableWidth: Float, gap: Float, vararg widths: Float): Boolean =
    availableWidth > 0f && widths.isNotEmpty() && widths.all { it >= 0f } &&
        widths.sum() + gap * (widths.size - 1) <= availableWidth

/** The practice field's minimum height: the space left in [viewport] after [header] and [footer],
 * never negative. The page keeps scrolling when the content needs more. Pure, for the tests. */
internal fun practiceFieldHeight(viewport: Dp, header: Dp, footer: Dp): Dp {
    val left = viewport - header - footer
    return if (left > 0.dp) left else 0.dp
}

/** Why a language tap was refused, shown at the tapped row and announced. */
internal enum class LanguageTapNotice { KeepOne, MaxThree }

internal fun languageTapNotice(chosenCount: Int, removing: Boolean): LanguageTapNotice? = LanguageTapNotice.entries
    .firstOrNull {
        when (it) {
            LanguageTapNotice.KeepOne -> removing && chosenCount <= 1
            LanguageTapNotice.MaxThree -> !removing && chosenCount >= 3
        }
    }

/** Holding the space bar switches languages only when more than one is chosen. */
internal fun showsSpaceSwitchHint(chosenCount: Int): Boolean = chosenCount > 1

/** The Languages page intro: the switching hint only when switching is possible. */
internal fun languagesChooseHintRes(chosenCount: Int): Int =
    if (showsSpaceSwitchHint(chosenCount)) R.string.languages_choose_hint else R.string.languages_choose_hint_one

/** A language's visible name lines: its own name alone, the phone-language and native names
 * together on one line when they fit, or the native name on a second line when required. Pure. */
internal fun languageNameLines(local: String, native: String, inlineFits: Boolean): List<String> = when {
    local.equals(native, ignoreCase = true) -> listOf(local)
    inlineFits -> listOf("$local ($native)")
    else -> listOf(local, native)
}
