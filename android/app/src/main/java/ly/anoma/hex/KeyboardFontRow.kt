package ly.anoma.hex

import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import ly.anoma.hex.keyboard.KeyboardFont
import ly.anoma.hex.typing.TypingPreferences

@Composable
internal fun KeyboardFontRow(typing: TypingPreferences, revision: Int, divider: Boolean = false) {
    val stored = remember(revision) { typing.keyboardFontPercent }
    var percent by remember(revision) { mutableIntStateOf(stored) }
    KeyboardSettingSlider(
        stringResource(R.string.settings_keyboard_font_size),
        stringResource(R.string.custom_height_percent, percent),
        percent, KeyboardFont.MIN, KeyboardFont.MAX, KeyboardFont.STEP,
        baseline = KeyboardFont.DEFAULT,
        resetLabel = stringResource(R.string.settings_reset),
        change = { percent = it },
        done = { if (percent != stored) typing.keyboardFontPercent = percent },
        onReset = { percent = KeyboardFont.DEFAULT; typing.keyboardFontPercent = KeyboardFont.DEFAULT })
    if (divider) Rule()
}
