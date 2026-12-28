package ly.anoma.hex

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
private fun ScaleResetSlot(mod: Modifier, changed: Boolean, resetLabel: String, onReset: () -> Unit) {
    Box(mod.heightIn(min = 48.dp), contentAlignment = Alignment.CenterEnd) {
        if (changed) {
            Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clickable(role = Role.Button, onClick = onReset), contentAlignment = Alignment.CenterEnd) {
                Label(resetLabel, size = 14, muted = true, lines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun ScaleValueSlot(width: Dp, shown: String) {
    Box(Modifier.width(width).heightIn(min = 48.dp), contentAlignment = Alignment.CenterEnd) {
        Label(shown, size = 15, muted = true, lines = 1)
    }
}

@Composable
internal fun KeyboardSettingSlider(
    name: String, shown: String, value: Int, min: Int, max: Int, step: Int,
    baseline: Int, resetLabel: String,
    change: (Int) -> Unit, done: () -> Unit, onReset: () -> Unit,
) {
    val ink = colorResource(R.color.ink)
    val track = colorResource(R.color.modifier)
    val fontScale = LocalConfiguration.current.fontScale
    val stacked = fontScale >= 1.5f
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val available = maxWidth
        val resetWidth = minOf(96.dp * fontScale, available * 0.55f)
        val valueWidth = minOf(64.dp * fontScale, available * 0.35f)
        val stackedValueWidth = minOf(64.dp * fontScale, available * 0.30f)
        val changed = value != baseline
        Column(Modifier.fillMaxWidth().padding(top = UiSpacing.rowTop, bottom = UiSpacing.rowVertical)) {
            if (!stacked) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Label(name, weight = FontWeight.Medium, mod = Modifier.weight(1f))
                    ScaleResetSlot(Modifier.width(resetWidth), changed, resetLabel, onReset)
                    ScaleValueSlot(valueWidth, shown)
                }
            } else {
                Label(name, weight = FontWeight.Medium, mod = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    ScaleResetSlot(Modifier.weight(1f), changed, resetLabel, onReset)
                    ScaleValueSlot(stackedValueWidth, shown)
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Slider(value = value.toFloat(),
                    onValueChange = { v ->
                        val n = ((v - min) / step).roundToInt() * step + min
                        if (n != value) change(n.coerceIn(min, max))
                    },
                    onValueChangeFinished = done,
                    valueRange = min.toFloat()..max.toFloat(),
                    steps = 0,
                    colors = SliderDefaults.colors(thumbColor = ink, activeTrackColor = ink, inactiveTrackColor = track),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
                        contentDescription = "$name, $shown"
                        stateDescription = shown
                    })
            }
        }
    }
}
