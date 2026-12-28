package ly.anoma.hex.keyboard

import java.io.File
import ly.anoma.hex.speech.SpeechPhase
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelViewAttachmentTest {
    private fun source(name: String) =
        File("src/main/java/ly/anoma/hex/keyboard/$name").readText()

    private fun privateViewFields(source: String): List<String> {
        val viewInitializers = listOf(
            "FrameLayout(", "LinearLayout(", "TextView(", "View(", "ImageView(", "ProgressBar(",
            "DotScopeView(", "ScrollView(", "HorizontalScrollView(",
            "List(3) { FrameLayout(", "List(3) { Word(", "List(2) { View(",
            "toolButton(",
        )
        return source.lineSequence().mapNotNull { line ->
            val match = Regex("""^\s*private val (\w+)\s*=\s*(.+)$""").find(line) ?: return@mapNotNull null
            val name = match.groupValues[1]
            val body = match.groupValues[2].trimStart()
            if (viewInitializers.any { body.startsWith(it) }) name else null
        }.toList()
    }

    private fun addedViewFields(source: String): Set<String> {
        val added = HashSet<String>()
        Regex("""addView\s*\(\s*(\w+)""").findAll(source).forEach { added += it.groupValues[1] }
        Regex("""listOf\(([^)]*)\)\.forEach\s*\{[^}]*addView\(it""", RegexOption.DOT_MATCHES_ALL)
            .findAll(source).forEach { match ->
                match.groupValues[1].split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { added += it }
            }
        return added
    }

    @Test fun everyPrivateViewFieldInPanelAndStripIsAdded() {
        for (file in listOf("ListeningPanel.kt", "StripView.kt")) {
            val text = source(file)
            val fields = privateViewFields(text)
            assertTrue("$file should declare its private views", fields.isNotEmpty())
            val added = addedViewFields(text)
            val missing = fields.filterNot { it in added }
            assertTrue("$file has private views never added to a parent: $missing", missing.isEmpty())
        }
    }

    @Test fun panelAttachesItsWaveformDirectlyAndKeepsTextDrawingOrder() {
        val panel = source("ListeningPanel.kt")
        assertTrue(panel.contains("addView(scope, LayoutParams(-1, -2))"))
        val init = panel.substringAfter("init {").substringBefore("fun configureHeight")
        val scopeAt = init.indexOf("addView(scope")
        val scrollAt = init.indexOf("addView(scroll")
        val gestureAt = init.indexOf("addView(gestureText")
        assertTrue("panel waveform must be attached first", scopeAt >= 0 && scopeAt < scrollAt)
        assertTrue("scroll order kept", scrollAt < gestureAt)
        assertTrue("destination text lives in the scrolled column", init.contains("textColumn.addView(detailText"))
    }

    @Test fun transcribingSpinnerIsIndeterminateTintedAndHasNoFilledButtonCircle() {
        val strip = source("StripView.kt")
        assertTrue("spinner must be explicitly indeterminate",
            strip.contains("spinner.isIndeterminate = true"))
        assertTrue("spinner uses the theme ink tint",
            strip.contains("spinner.indeterminateTintList = ColorStateList.valueOf(ink)"))
        val showState = strip.substringAfter("private fun showState()").substringBefore("fun cancelGestures")
        assertTrue("transcribing keeps the circle transparent",
            showState.contains("idle || processing -> pressable(android.graphics.Color.TRANSPARENT)"))
        assertFalse("transcribing must not fill the circle with the key colour",
            showState.contains("else -> pressable(key)") && showState.indexOf("else -> pressable(key)") < showState.indexOf("recording && !calm"))
        val voice = source("VoiceBarView.kt")
        assertTrue("voice bar spinner must also be indeterminate",
            voice.contains("spinner.isIndeterminate = true"))
    }

    @Test fun openKeyboardThemeChangesRebuildImmediatelyWhenNoHeldFingerIsDown() {
        assertTrue(themeRebuildAllowed(SpeechPhase.Idle, held = false))
        assertTrue(themeRebuildAllowed(SpeechPhase.Transcribing, held = false))
        assertTrue(themeRebuildAllowed(SpeechPhase.Opening, held = false))
        assertTrue(themeRebuildAllowed(SpeechPhase.Listening, held = false))
        assertFalse(themeRebuildAllowed(SpeechPhase.Opening, held = true))
        assertFalse(themeRebuildAllowed(SpeechPhase.Listening, held = true))
        assertTrue(themeRebuildAllowed(SpeechPhase.Idle, held = true))
        assertTrue(themeRebuildAllowed(SpeechPhase.Transcribing, held = true))

        val keyboard = source("HexKeyboard.kt")
        val themeListener = keyboard.substringAfter("private val themeChanged")
            .substringBefore("private val packsChanged")
        assertTrue(themeListener.contains("rebuildThemeIfChanged()"))
        assertFalse("theme change must not wait for idle", keyboard.contains("capture.phase == SpeechPhase.Idle &&"))
        assertTrue(keyboard.contains("ThemeChoice.effectiveDark(this)"))
        val helper = keyboard.substringAfter("private fun rebuildThemeIfChanged")
            .substringBefore("private fun matchNavigationBar")
        assertTrue(helper.contains("themeRebuildAllowed(phase, pushToTalk)"))
        assertTrue(helper.contains("rebuildView()"))
        val status = keyboard.substringAfter("private fun showStatus")
            .substringBefore("private fun voiceStatus")
        assertTrue("phase changes after a held recording pick up the theme too",
            status.contains("rebuildThemeIfChanged(phase)"))
    }
}
