package ly.anoma.hex

import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import ly.anoma.hex.keyboard.CustomHeight
import ly.anoma.hex.typing.TypingPreferences

@Composable
internal fun KeyboardHeightRow(typing: TypingPreferences, revision: Int, divider: Boolean = false) {
    val stored = remember(revision) { typing.heightPercent }
    var percent by remember(revision) { mutableIntStateOf(stored) }
    KeyboardSettingSlider(
        stringResource(R.string.settings_keyboard_height),
        stringResource(R.string.custom_height_percent, percent),
        percent, CustomHeight.MIN, CustomHeight.MAX, CustomHeight.STEP,
        baseline = 100,
        resetLabel = stringResource(R.string.settings_reset),
        change = { percent = it },
        done = { if (percent != stored) typing.heightPercent = percent },
        onReset = { percent = 100; typing.heightPercent = 100 })
    if (divider) Rule()
}
