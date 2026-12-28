package ly.anoma.hex.keyboard

import java.io.File
import ly.anoma.hex.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Finding 9 and the one-wave redesign: the live region announces the full destination and finish
 * action through all four route disclosures, while the panel itself shows only the quiet destination
 * (plus Release while held); the talk row has "Listening"/transcribing and the actions, never a
 * second waveform or a second progress sign; the single panel waveform is 96/64 dp and scales with
 * fonts up to 2.0; and every panel string exists in all shipped locales. */
class ListeningAnnouncementTest {
    private fun phrase(res: Int, args: List<String>): String = when (res) {
        R.string.keyboard_route_phone -> "On this phone"
        R.string.keyboard_route_recording -> "Voice sent to ${args[0]}"
        R.string.keyboard_route_text -> "Text sent to ${args[0]}"
        R.string.privacy_sent_to -> "Sent to ${args[0]}"
        R.string.keyboard_route_both_sent -> "Voice and text sent to ${args[0]}"
        R.string.keyboard_release_insert -> "Lift to insert"
        R.string.keyboard_tap_insert -> "Tap ✓ to insert"
        else -> error("unexpected resource $res")
    }

    private fun source(name: String): String {
        val roots = listOf("src/main/java", "../app/src/main/java", "android/app/src/main/java",
            "../../android/app/src/main/java").map(::File).filter { it.isDirectory }
        assertTrue("main sources not found from ${File("").absolutePath}", roots.isNotEmpty())
        return roots.first().walkTopDown().first { it.name == name }.readText()
    }

    private fun resDir(): File {
        val roots = listOf("src/main/res", "../app/src/main/res", "android/app/src/main/res",
            "../../android/app/src/main/res").map(::File).filter { it.isDirectory }
        assertTrue("resources not found from ${File("").absolutePath}", roots.isNotEmpty())
        return roots.first()
    }

    private fun keysIn(dir: File): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (file in dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".xml") }.sortedBy { it.name }) {
            val regex = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            for (match in regex.findAll(file.readText())) out[match.groupValues[1]] = match.groupValues[2]
        }
        return out
    }

    @Test fun liveRegionAnnouncesDestinationAndFinishForEveryRoute() {
        // Offline (on this phone): both finish forms.
        assertEquals("On this phone. Lift to insert",
            listeningAnnouncement(DictationRouteDisclosure.Phone, held = true) { res, args -> phrase(res, args) })
        assertEquals("On this phone. Tap ✓ to insert",
            listeningAnnouncement(DictationRouteDisclosure.Phone, held = false) { res, args -> phrase(res, args) })
        // Voice only: recording destination named.
        assertEquals("Voice sent to speech.example.com:8443. Lift to insert",
            listeningAnnouncement(DictationRouteDisclosure.Recording("speech.example.com:8443"), held = true) { res, args ->
                phrase(res, args)
            })
        // Text only: Instructions destination named.
        assertEquals("Text sent to text.example.com. Tap ✓ to insert",
            listeningAnnouncement(DictationRouteDisclosure.Text("text.example.com"), held = false) { res, args ->
                phrase(res, args)
            })
        // Two different services: both full destinations named.
        assertEquals("Voice sent to speech.example.com:8443. Text sent to text.example.com. Lift to insert",
            listeningAnnouncement(DictationRouteDisclosure.Both("speech.example.com:8443", "text.example.com"),
                held = true) { res, args -> phrase(res, args) })
        // One service for both: TalkBack still hears voice, text and the full host.
        assertEquals("Voice and text sent to inference.tinfoil.sh. Lift to insert",
            listeningAnnouncement(DictationRouteDisclosure.Both("inference.tinfoil.sh", "inference.tinfoil.sh",
                sameService = true), held = true) { res, args -> phrase(res, args) })
        assertEquals("Lift to insert", listeningFinishText(held = true) { res, args -> phrase(res, args) })
        assertEquals("Tap ✓ to insert", listeningFinishText(held = false) { res, args -> phrase(res, args) })
    }

    @Test fun panelDestinationCopyNamesSameServiceOnceAndKeepsFullHostsForDifferentServices() {
        val same = DictationRoute("inference.tinfoil.sh", "inference.tinfoil.sh",
            "inference.tinfoil.sh:443", "inference.tinfoil.sh:443")
        val sameDisclosure = same.disclosure()
        assertEquals(DictationRouteDisclosure.Both("inference.tinfoil.sh", "inference.tinfoil.sh", true), sameDisclosure)
        assertEquals(listOf("Sent to inference.tinfoil.sh"),
            listeningRouteLines(sameDisclosure) { res, args -> phrase(res, args) })
        assertEquals("Sent to inference.tinfoil.sh",
            listeningRouteText(sameDisclosure) { res, args -> phrase(res, args) })

        val upper = DictationRoute("inference.tinfoil.sh", "inference.tinfoil.sh",
            "Inference.Tinfoil.SH:443", "inference.tinfoil.sh:443")
        assertTrue("same service ignores case after normalization", sameService(upper.recordingBinding, upper.textBinding))
        assertTrue(upper.disclosure() is DictationRouteDisclosure.Both && (upper.disclosure() as DictationRouteDisclosure.Both).sameService)

        val differentPort = DictationRoute("inference.tinfoil.sh", "inference.tinfoil.sh",
            "inference.tinfoil.sh:443", "inference.tinfoil.sh:8443")
        val portDisclosure = differentPort.disclosure()
        assertEquals(DictationRouteDisclosure.Both("inference.tinfoil.sh:443", "inference.tinfoil.sh:8443", false),
            portDisclosure)
        assertEquals(listOf("Voice sent to inference.tinfoil.sh:443", "Text sent to inference.tinfoil.sh:8443"),
            listeningRouteLines(portDisclosure) { res, args -> phrase(res, args) })

        val differentHosts = DictationRoute("speech.example.com:8443", "text.example.com",
            "speech.example.com:8443", "text.example.com:443")
        val different = differentHosts.disclosure()
        assertEquals(DictationRouteDisclosure.Both("speech.example.com:8443", "text.example.com", false), different)
        assertEquals(listOf("Voice sent to speech.example.com:8443", "Text sent to text.example.com"),
            listeningRouteLines(different) { res, args -> phrase(res, args) })
        assertEquals("Voice sent to speech.example.com:8443\nText sent to text.example.com",
            listeningRouteText(different) { res, args -> phrase(res, args) })
    }

    @Test fun compactOverflowSeparatesRoutesAndKeepsFullAddressesInAnnouncement() {
        val both = DictationRouteDisclosure.Both("recording.long-host.example:8443", "text.long-host.example:9443")
        assertEquals(listOf("Voice sent to recording.long-host.example:8443", "Text sent to text.long-host.example:9443"),
            listeningRouteLines(both) { res, args -> phrase(res, args) })
        assertEquals("Voice sent to recording.long-host.example:8443\nText sent to text.long-host.example:9443",
            listeningRouteText(both) { res, args -> phrase(res, args) })
        val announcement = listeningAnnouncement(both, held = false) { res, args -> phrase(res, args) }
        assertTrue("full recording address in announcement", announcement.contains("recording.long-host.example:8443"))
        assertTrue("full text address in announcement", announcement.contains("text.long-host.example:9443"))
        assertTrue(announcement.contains("Tap ✓ to insert"))
        assertEquals(listOf("On this phone"),
            listeningRouteLines(DictationRouteDisclosure.Phone) { res, args -> phrase(res, args) })
        assertEquals(listOf("Voice sent to speech.example.com:8443"),
            listeningRouteLines(DictationRouteDisclosure.Recording("speech.example.com:8443")) { res, args -> phrase(res, args) })
        assertEquals(listOf("Text sent to text.example.com"),
            listeningRouteLines(DictationRouteDisclosure.Text("text.example.com")) { res, args -> phrase(res, args) })
    }

    @Test fun panelShowsDestinationOnlyForHandsFreeAndReleaseOnlyWhenHeld() {
        assertNull("hands-free panel paints no finish instruction",
            listeningVisibleFinishText(held = false) { res, args -> phrase(res, args) })
        assertEquals("Lift to insert",
            listeningVisibleFinishText(held = true) { res, args -> phrase(res, args) })
        // TalkBack still keeps the full finish wording for hands-free.
        assertEquals("Tap ✓ to insert", listeningFinishText(held = false) { res, args -> phrase(res, args) })

        val panel = source("ListeningPanel.kt")
        val bind = panel.substringAfter("fun bind(").substringBefore("private fun show(")
        assertTrue("panel binds destination text", bind.contains("context.listeningRouteText(disclosure)"))
        assertTrue("panel paints release only while held", bind.contains("listeningVisibleFinishText(held)"))
        assertFalse("hands-free panel never paints the tap instruction", bind.contains("listeningFinishText(held)"))
        assertTrue("gesture view visibility follows held", panel.contains("show(gestureText, held)"))
        assertFalse("large Listening heading removed from panel", panel.contains("languageText"))
        assertFalse("removed heading string is gone", panel.contains("R.string.keyboard_listening"))
        assertFalse("panel never uses the removed tap row visibly", bind.contains("keyboard_tap_insert"))
        assertFalse("no two-service overview line remains", panel.contains("keyboard_route_two_services"))
        assertFalse("no compact overview view remains", panel.contains("summaryText") || panel.contains("listeningCompact"))
        assertTrue("release has its own small gap from destination",
            panel.contains("LISTENING_GESTURE_GAP_DP") && panel.contains("gestureGapPx"))
        assertTrue("destination line height breathes", panel.contains("setLineSpacing(0f, LISTENING_DETAIL_LINE_HEIGHT)"))
        assertTrue("panel text aligns with Listening",
            panel.contains("setPadding(listeningTextInsetPx(density)") &&
                source("StripView.kt").contains("setPadding(px(LISTENING_TEXT_PADDING_DP)"))
    }

    @Test fun talkRowShowsListeningAndPrimaryCheckWithNoWaveform() {
        val strip = source("StripView.kt")
        assertFalse("no waveform exists in the top row", strip.contains("DotScopeView"))
        assertFalse("no top-row waveform scope", strip.contains("private val scope"))
        assertFalse("no old waveform well", strip.contains("private val well"))
        assertTrue("talk row shows Listening from the localized recording string",
            strip.contains("R.string.keyboard_recording"))
        assertTrue("talk row shows transcribing status after recording",
            strip.contains("R.string.keyboard_transcribing"))
        assertTrue("talk row text is normal row text size",
            strip.contains("setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)"))
        assertTrue("check is the filled primary action (ink in dark, dark in light)",
            strip.contains("recording && !calm -> pressable(color(R.color.ink))"))
        assertTrue("check icon uses the contrasting page colour",
            strip.contains("check.imageTintList = ColorStateList.valueOf(page)"))
        assertTrue("cancel stays the quiet modifier circle",
            strip.contains("background = pressable(color(R.color.modifier))"))
        assertTrue("X keeps its clear label", strip.contains("R.string.keyboard_cancel_dictation"))
        assertTrue("check key keeps its clear finish label",
            strip.contains("else -> R.string.keyboard_finish_dictation"))
    }

    @Test fun everyStateHasAtMostOneWaveformAndOneProgressSign() {
        val strip = source("StripView.kt")
        val panel = source("ListeningPanel.kt")
        val voice = source("VoiceBarView.kt")
        assertEquals("strip has no waveform", 0, Regex("DotScopeView\\(").findAll(strip).count())
        assertEquals("panel has exactly one waveform", 1, Regex("DotScopeView\\(").findAll(panel).count())
        assertEquals("voice-only bar (separate mode) has one waveform", 1, Regex("DotScopeView\\(").findAll(voice).count())
        assertEquals("top row has one progress spinner", 1, Regex("private val spinner = ProgressBar\\(").findAll(strip).count())
        assertEquals("panel has no spinner", 0, Regex("ProgressBar\\(").findAll(panel).count())
        assertTrue("recording shows check and hides spinner",
            strip.contains("check.visibility = if (recording && !calm) VISIBLE else GONE") &&
                strip.contains("spinner.visibility = if (processing && !calm) VISIBLE else GONE"))
        assertTrue("transcribing shows one spinner and no check/mark",
            strip.contains("mark.visibility = if (idle || (recording && calm)) VISIBLE else GONE"))
        assertTrue("strip text and action rows switch with state",
            strip.contains("listeningRow.visibility = if (!idle) VISIBLE else GONE"))
        assertTrue("error/idle returns to the idle row (notes shown there)",
            strip.contains("idleRow.visibility = if (idle && !calm) VISIBLE else GONE"))
        assertTrue("panel waveform hides when it has no space",
            panel.contains("show(scope, normal.waveformHeightPx > 0)"))
        assertTrue("waveform is still under reduced motion",
            panel.contains("scope.reducedMotion = !ValueAnimator.areAnimatorsEnabled()"))
        val keyboard = source("KeyboardView.kt")
        val status = keyboard.substringAfter("fun status(").substringBefore("private fun cue")
        assertTrue("panel only shows while hearing",
            status.contains("val hearing = phase == SpeechPhase.Opening || phase == SpeechPhase.Listening"))
        assertTrue("keys give way to the panel while hearing", status.contains("keys.visibility = GONE"))
        assertTrue("panel hides after recording with keys returning", status.contains("listening.visibility = GONE"))
        assertTrue("strip no longer receives waveform levels",
            keyboard.contains("if (listening.visibility == VISIBLE) listening.setLevel(value)"))
        assertFalse("no strip waveform level call", keyboard.contains("strip.setLevel(value)"))
    }

    @Test fun panelTextsExistInAllShippedLocalesAndRemovedStringIsGone() {
        val required = listOf(
            "keyboard_recording", "keyboard_transcribing", "keyboard_route_phone", "keyboard_route_recording",
            "keyboard_route_text", "keyboard_route_both_sent", "privacy_sent_to",
            "keyboard_release_insert", "keyboard_tap_insert", "keyboard_finish_dictation",
            "keyboard_cancel_dictation",
        )
        val dirs = listOf("values", "values-de", "values-ru", "values-tr", "values-zh-rCN", "values-vi")
        for (dir in dirs) {
            val keys = keysIn(File(resDir(), dir))
            for (key in required) {
                assertTrue("missing $key in $dir", key in keys)
                assertTrue("blank $key in $dir", keys.getValue(key).replace("\\n", "").isNotBlank())
            }
            assertFalse("unused removed heading string still in $dir", "keyboard_listening" in keys)
            assertFalse("retired two-service overview still in $dir", "keyboard_route_two_services" in keys)
            assertFalse("retired combined route still in $dir", "keyboard_route_both" in keys)
        }
    }

    @Test fun liveRegionStaysVisibleWhileHoldingAndVoiceBarNamesTheDestination() {
        val strip = source("StripView.kt")
        assertTrue(strip.contains("private val liveRegion = View(context)"))
        assertTrue(strip.contains("liveRegion.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES"))
        assertTrue(strip.contains("liveRegion.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE"))
        assertTrue(strip.contains("addView(liveRegion, LayoutParams(dp(1), dp(1)))"))
        assertFalse(strip.contains("liveRegion.visibility"))
        val voice = source("VoiceBarView.kt")
        assertTrue(voice.contains("fun status(phase: SpeechPhase, message: String, route: String? = null)"))
        assertTrue(voice.contains("voiceBarVisible(message, destination)"))
        assertTrue(voice.contains("voiceBarAnnouncement(message, destination)"))
        assertEquals("Listening…\nRecording → host", voiceBarVisible("Listening…", "Recording → host"))
        assertEquals("Listening…. Recording → host", voiceBarAnnouncement("Listening…", "Recording → host"))
        assertEquals("Listening…\nOn this phone", voiceBarVisible("Listening…", "On this phone"))
        assertEquals("Listening…\nText → host", voiceBarVisible("Listening…", "Text → host"))
        assertEquals("Listening…\nRecording → a · Text → b", voiceBarVisible("Listening…", "Recording → a · Text → b"))
        assertEquals("Listening…", voiceBarVisible("Listening…", null))
        assertEquals("Listening…. On this phone", voiceBarAnnouncement("Listening…", "On this phone"))
        assertEquals("Listening…. Text → host", voiceBarAnnouncement("Listening…", "Text → host"))
        assertEquals("Listening…. Recording → a · Text → b", voiceBarAnnouncement("Listening…", "Recording → a · Text → b"))
        assertEquals("Hint", voiceBarAnnouncement("Hint", null))
        assertTrue(voice.contains("COMPLEX_UNIT_SP"))
        assertTrue(voice.contains("maxLines = Int.MAX_VALUE"))
        assertTrue(voice.contains("minimumHeight = pill"))
        assertTrue(voice.contains("statusText.contentDescription = voiceBarAnnouncement(message, destination)"))
        val keyboard = source("HexKeyboard.kt")
        assertTrue(keyboard.contains("private fun voiceStatus(voice: VoiceBarView, phase: SpeechPhase, message: String)"))
        assertTrue(keyboard.contains("listeningRouteText(route.disclosure())"))
        assertTrue(keyboard.contains("voiceStatus(voice, phase, spoken ?: barText(phase))"))
    }

    @Test fun stripLiveRegionAndPanelUseTheSharedAnnouncementAndScaledText() {
        val strip = source("StripView.kt")
        val status = strip.substringAfter("fun status(phase: SpeechPhase").substringBefore("fun prepare")
        assertTrue(status.contains("context.listeningAnnouncement(ime.dictationRoute().disclosure(), ime.pushToTalk)"))
        assertTrue(strip.contains("private val liveRegion = View(context)"))
        assertTrue(strip.contains("liveRegion.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES"))
        assertTrue(strip.contains("liveRegion.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE"))
        assertTrue(strip.contains("addView(liveRegion, LayoutParams(dp(1), dp(1)))"))
        assertTrue(strip.contains("liveRegion.postDelayed(publish, 200)"))
        assertFalse(strip.contains("liveRegion.visibility"))

        val panel = source("ListeningPanel.kt")
        assertTrue(panel.contains("context.listeningRouteText(disclosure)"))
        assertTrue(panel.contains("context.listeningVisibleFinishText(held)"))
        assertTrue(panel.contains("COMPLEX_UNIT_SP"))
        assertFalse(panel.contains("COMPLEX_UNIT_DIP"))
        assertFalse(panel.contains("maxLines = 1"))
        assertTrue(panel.contains("maxLines = Int.MAX_VALUE"))
        assertFalse("no weighted height child fills the screen", panel.contains("LayoutParams(-1, 0, 1f)"))
        val keyboard = source("KeyboardView.kt")
        assertTrue(keyboard.contains("private fun updateListeningLimits()"))
        assertTrue(keyboard.contains("listening.configureHeight(keys.menuHeight, strip.stripHeight + paddingTop + paddingBottom)"))
        assertFalse(keyboard.contains("listening.minimumHeight = keys.menuHeight"))
        assertTrue(keyboard.contains("addView(listening, LayoutParams(-1, LayoutParams.WRAP_CONTENT))"))
    }
}
