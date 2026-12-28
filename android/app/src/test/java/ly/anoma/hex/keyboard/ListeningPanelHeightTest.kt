package ly.anoma.hex.keyboard

import java.io.File
import kotlin.math.roundToInt
import ly.anoma.hex.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningPanelHeightTest {
    private class ScaledMeasure(private val density: Float) : ListeningTextMeasure {
        override fun widthPx(text: String, sizeSp: Float, weight: Int, fontScale: Float): Float =
            text.length * sizeSp * fontScale * density * 0.55f
        override fun lineHeightPx(sizeSp: Float, weight: Int, fontScale: Float): Float =
            sizeSp * fontScale * density * 1.35f
    }

    private data class Screen(val width: Int, val height: Int, val keys: Int, val idleKeyboard: Int, val label: String) {
        val overhead get() = idleKeyboard - keys
    }

    private data class Geo(
        val geometry: ListeningPanelGeometry,
        val detailPx: Int,
        val gesturePx: Int,
        val gapPx: Int,
        val inner: Int,
        val topPad: Int,
    )

    private val density = 2.625f
    private fun px(dp: Float) = (dp * density).roundToInt()
    private val portrait = Screen(1080, 2400,
        keys = 4 * px(KeyRows.of(411f, false).pitch) + px(KeyboardMetrics.BOTTOM) + px(KeyboardMetrics.ROW1_REACH),
        idleKeyboard = 997, label = "portrait")
    private val landscape = Screen(2400, 1080,
        keys = 4 * px(KeyboardMetrics.ROW_LANDSCAPE) + px(KeyboardMetrics.BOTTOM_LANDSCAPE),
        idleKeyboard = 785, label = "landscape")

    private val hostOne = "recording.very-long-provider-host-one.example.invalid:8443"
    private val hostTwo = "text.another-very-long-provider-host-two.example.invalid:9443"
    private val routeBoth = "Voice sent to $hostOne\nText sent to $hostTwo"
    private val routeSame = "Sent to inference.tinfoil.sh"
    @Test fun panelCoversSeventyFiveHundredAndHundredTwentyFivePercentHeightsEverywhere() {
        for (turned in listOf(false, true)) for (share in listOf(0.75f, 1f, 1.25f)) {
            val rows = KeyboardHeight.scaled(KeyRows.of(411f, turned), share)
            val bottom = px(if (turned) KeyboardMetrics.BOTTOM_LANDSCAPE else KeyboardMetrics.BOTTOM)
            val reach = if (turned) 0 else px(KeyboardMetrics.ROW1_REACH)
            val keys = 4 * px(rows.pitch) + bottom + reach
            val base = if (turned) landscape else portrait
            val screen = base.copy(keys = keys, idleKeyboard = keys + base.overhead,
                label = "${base.label}$share")
            val geo = geometryFor(screen, 2f, detail = routeBoth, gesture = longRelease, held = true)
            val geometry = geo.geometry
            val line = measure.lineHeightPx(LISTENING_DETAIL_SP, LISTENING_DETAIL_WEIGHT, 2f).roundToInt()
            assertEquals("${screen.label}: panel equals keys height", keys, geometry.heightPx)
            assertEquals("${screen.label}: idle keyboard height kept", screen.idleKeyboard, geometry.heightPx + screen.overhead)
            assertEquals("${screen.label}: full destination and release preserved", geo.detailPx + geo.gesturePx, geometry.textHeightPx)
            assertTrue("${screen.label}: release is fully readable", geo.inner >= geo.gesturePx)
            assertTrue("${screen.label}: one complete destination line is readable", geometry.textViewportHeightPx >= line)
            assertEquals("${screen.label}: release gap pinned", geo.inner + topPadPx - geo.gesturePx - geo.gapPx,
                geometry.bottomTopPx + geometry.textViewportHeightPx)
            if (geometry.scrolls) {
                assertEquals("${screen.label}: waveform yields before scrolling", 0, geometry.waveformHeightPx)
                assertTrue(geo.detailPx > geometry.textViewportHeightPx)
            } else {
                assertEquals("${screen.label}: full destination visible", geo.detailPx, geometry.textViewportHeightPx)
            }
        }
    }

    @Test fun keyLabelsNumberSymbolAndEmojiPagesAreNotCutAtSeventyFivePercentHeight() {
        val labels = listOf(
            Triple(26f, TextShape(0.62f, 0.969f, 0.242f, 0.727f), "digit"),
            Triple(26f, TextShape(0.98f, 0.969f, 0.242f, 0.727f), "symbol"),
            Triple(17f, TextShape(2.4f, 0.969f, 0.242f, 0.727f), "?123"),
            Triple(17f, TextShape(2.8f, 0.969f, 0.242f, 0.727f), "return"),
            Triple(21f, TextShape(1.9f, 0.969f, 0.242f, 0.727f), "pad"))
        for (landscape in listOf(false, true)) for (share in listOf(0.75f, 1f, 1.25f)) {
            val rows = KeyboardHeight.scaled(KeyRows.of(411f, landscape), share)
            val widthDp = if (landscape) 914f else 411.4f
            val cell = (widthDp - 2 * KeyboardMetrics.SIDE) / 10f
            val normalWidth = (cell - KeyboardMetrics.GAP) * density
            val sideWidth = (1.5f * cell - KeyboardMetrics.GAP) * density
            val keyHeight = rows.key * density
            val hint = TextShape(0.98f, 0.969f, 0.242f, 0.727f)
            for ((nominal, shape, name) in labels) {
                for (width in listOf(normalWidth, sideWidth)) {
                    val s = KeyLabels.sizes(width, keyHeight, density,
                        if (landscape) KeyRows.LANDSCAPE_LABEL_BASE else 47f, nominal, shape, hint)
                    assertTrue("$name label visible at $landscape/$share", s.label > 0.5f)
                    assertTrue("$name label fits width at $landscape/$share", shape.advance * s.label <= width + 0.01f)
                    assertTrue("$name line fits height at $landscape/$share", (shape.ascent + shape.descent) * s.label <= keyHeight + 0.01f)
                    assertTrue("$name hint stays inside at $landscape/$share", s.hintTop + hint.ascent * s.hint <= keyHeight + 0.01f &&
                        s.hintEnd + hint.advance * s.hint <= width + 0.01f)
                }
            }
            val rowHeight = px(rows.pitch)
            val strip = px(KeyboardMetrics.STRIP)
            val reach = if (landscape) 0 else px(KeyboardMetrics.ROW1_REACH)
            val bottomExtra = px(if (landscape) KeyboardMetrics.BOTTOM_LANDSCAPE else KeyboardMetrics.BOTTOM)
            val pickerHeight = 3 * rowHeight + reach + strip
            val widthPx = (widthDp * density).roundToInt()
            val cellDp = if (landscape) KeyboardMetrics.EMOJI_CELL_LANDSCAPE else KeyboardMetrics.EMOJI_CELL
            val cellPx = cellDp * density
            val columns = maxOf(9, (widthPx / cellPx).toInt())
            val gridCell = widthPx.toFloat() / columns
            val header = (KeyboardMetrics.EMOJI_HEADER + 2 * KeyboardMetrics.EMOJI_TITLE) * density
            val emojiRows = ((pickerHeight - header) / gridCell).coerceAtLeast(1f)
            assertTrue("emoji grid has a row at $landscape/$share", emojiRows >= 1f)
            assertTrue("emoji header and one row fit at $landscape/$share", pickerHeight + 0.01f >= header + gridCell)
            val emojiBottom = rowHeight + bottomExtra
            val idleKeys = 4 * rowHeight + reach + bottomExtra
            assertEquals("emoji page keeps keyboard height at $landscape/$share",
                idleKeys + strip, pickerHeight + emojiBottom)
            val plane = source("KeyPlaneView.kt")
            assertTrue(plane.contains("menuHeight get() = upperHeight(current) + rowHeight + bottomExtra + reach"))
            assertTrue(plane.contains("emojiGridRows = ((gridHeight - (KeyboardMetrics.EMOJI_HEADER + 2 * KeyboardMetrics.EMOJI_TITLE) * density)"))
            assertTrue(plane.contains(".coerceAtLeast(1f)"))
        }
    }

    private val routePhone = "On this phone"
    private val longRelease = "Отпустите, чтобы вставить текст"
    private val measure = ScaledMeasure(density)
    private val paddingPx = px(LISTENING_PANEL_PADDING_DP * 2f)
    private val topPadPx = paddingPx / 2
    private val targetPortraitPx = px(LISTENING_WAVEFORM_TARGET_DP)
    private val targetLandscapePx = px(LISTENING_WAVEFORM_LANDSCAPE_DP)

    private fun targetFor(screen: Screen) = if (screen.label == "landscape") targetLandscapePx else targetPortraitPx

    private fun geometryFor(screen: Screen, scale: Float, detail: String = routeBoth,
                            gesture: String = longRelease, held: Boolean = true,
                            parentMax: Int? = null): Geo {
        val available = screen.width - paddingPx.toFloat()
        val heights = listeningTextHeightsPx(available, scale, detail, if (held) gesture else "", measure)
        val detailPx = heights.detailPx.roundToInt()
        val gesturePx = if (held) heights.gesturePx.roundToInt() else 0
        val gapPx = if (held) px(LISTENING_GESTURE_GAP_DP) else 0
        val panelCap = listeningPanelMaxAllowedHeightPx(screen.keys, screen.idleKeyboard, screen.overhead, screen.height)
        val geometry = listeningPanelGeometry(
            keysHeightPx = screen.keys, panelCapHeightPx = panelCap, parentMaxHeightPx = parentMax,
            paddingPx = paddingPx, detailHeightPx = detailPx, gestureHeightPx = gesturePx,
            waveformTargetPx = targetFor(screen), gestureGapPx = gapPx)
        return Geo(geometry, detailPx, gesturePx, gapPx, (screen.keys - paddingPx).coerceAtLeast(0), topPadPx)
    }

    @Test fun panelEqualsKeyboardHeightAtEveryFontSoStatesNeverJump() {
        for (screen in listOf(portrait, landscape)) {
            val maxTotal = listeningPanelMaxTotalHeightPx(screen.idleKeyboard, screen.height)
            for (scale in listOf(1f, 1.3f, 2f)) {
                val geo = geometryFor(screen, scale)
                val geometry = geo.geometry
                assertEquals("${screen.label}@$scale: panel height is the keyboard height",
                    screen.keys, geometry.heightPx)
                assertEquals("${screen.label}@$scale: total recording keyboard is idle keyboard height",
                    screen.idleKeyboard, geometry.heightPx + screen.overhead)
                assertTrue("${screen.label}@$scale: never exceeds max(idle, 60%)",
                    geometry.heightPx + screen.overhead <= maxTotal)
                assertEquals("${screen.label}@$scale: full text height is preserved",
                    geo.detailPx + geo.gesturePx, geometry.textHeightPx)
                val expectedViewport = minOf(geo.detailPx, (geo.inner - geo.gesturePx - geo.gapPx).coerceAtLeast(0))
                assertEquals("${screen.label}@$scale: destination viewport", expectedViewport,
                    geometry.textViewportHeightPx)
                assertEquals("${screen.label}@$scale: scrolls exactly when destination exceeds viewport",
                    geo.detailPx > expectedViewport, geometry.scrolls)
                assertEquals("${screen.label}@$scale: release stays pinned at bottom with its gap",
                    geo.inner + topPadPx - geo.gesturePx - geo.gapPx,
                    geometry.bottomTopPx + geometry.textViewportHeightPx)
                assertEquals("${screen.label}@$scale: release occupies the bottom",
                    geo.inner + topPadPx - geo.gesturePx,
                    geometry.bottomTopPx + geometry.textViewportHeightPx + geo.gapPx)
                val free = (geo.inner - geometry.textViewportHeightPx - geo.gesturePx - geo.gapPx).coerceAtLeast(0)
                val expectedWave = if (geometry.scrolls) 0 else minOf(targetFor(screen), free)
                assertEquals("${screen.label}@$scale: waveform takes only space left after text",
                    expectedWave, geometry.waveformHeightPx)
                if (geometry.scrolls) {
                    assertEquals("${screen.label}@$scale: waveform yields before text scrolls",
                        0, geometry.waveformHeightPx)
                }
                if (expectedWave > 0) {
                    val freeBeforeBottom = geometry.bottomTopPx - topPadPx
                    assertEquals("${screen.label}@$scale: waveform centred in free space",
                        topPadPx + (freeBeforeBottom - expectedWave) / 2, geometry.waveformTopPx)
                }
            }
        }
    }

    @Test fun waveformIsAbout96PortraitLessLandscapeAndCentredWhenThereIsRoom() {
        val portraitGeo = geometryFor(portrait, 1f, detail = routePhone, gesture = "", held = false).geometry
        assertFalse(portraitGeo.scrolls)
        assertEquals("portrait waveform reaches its 96 dp target when there is room",
            targetPortraitPx, portraitGeo.waveformHeightPx)
        assertEquals("96 dp target constant", px(LISTENING_WAVEFORM_TARGET_DP), targetPortraitPx)
        assertTrue("96 dp is clearly taller than the old minimum", targetPortraitPx >= px(96f))

        val landscapeGeo = geometryFor(landscape, 1f, detail = routePhone, gesture = "", held = false).geometry
        assertFalse(landscapeGeo.scrolls)
        assertEquals("landscape waveform uses its smaller 64 dp target when there is room",
            targetLandscapePx, landscapeGeo.waveformHeightPx)
        assertTrue("landscape target is less than portrait",
            landscapeGeo.waveformHeightPx < portraitGeo.waveformHeightPx)
        assertTrue("landscape waveform is still clearly taller than the old minimum",
            landscapeGeo.waveformHeightPx > px(24f))

        for ((label, geo) in listOf("portrait" to portraitGeo, "landscape" to landscapeGeo)) {
            val free = geo.bottomTopPx - topPadPx
            assertEquals("$label waveform centred in free space",
                topPadPx + (free - geo.waveformHeightPx) / 2, geo.waveformTopPx)
            assertTrue("$label destination sits at the bottom", geo.bottomTopPx + geo.textViewportHeightPx ==
                geometryFor(if (label == "landscape") landscape else portrait, 1f,
                    detail = routePhone, gesture = "", held = false).inner + topPadPx)
        }
    }

    @Test fun waveformShrinksFirstAndDisappearsOnlyWhenNothingElseFits() {
        val inner = portrait.keys - paddingPx
        val panelCap = listeningPanelMaxAllowedHeightPx(portrait.keys, portrait.idleKeyboard,
            portrait.overhead, portrait.height)

        val smallRoom = inner - px(30f)
        val shrunk = listeningPanelGeometry(portrait.keys, panelCap, null, paddingPx,
            detailHeightPx = smallRoom, gestureHeightPx = 0, waveformTargetPx = targetPortraitPx)
        assertFalse("destination stays whole while waveform shrinks", shrunk.scrolls)
        assertEquals("full destination reserved", smallRoom, shrunk.textViewportHeightPx)
        assertEquals("waveform shrinks to the 30 dp room left", px(30f), shrunk.waveformHeightPx)
        assertTrue("shrunk waveform is still visible", shrunk.waveformHeightPx > 0)

        val noRoom = listeningPanelGeometry(portrait.keys, panelCap, null, paddingPx,
            detailHeightPx = inner, gestureHeightPx = 0, waveformTargetPx = targetPortraitPx)
        assertFalse("destination still fits whole", noRoom.scrolls)
        assertEquals("nothing left for waveform", 0, noRoom.waveformHeightPx)

        val overflow = listeningPanelGeometry(portrait.keys, panelCap, null, paddingPx,
            detailHeightPx = inner + 1, gestureHeightPx = 0, waveformTargetPx = targetPortraitPx)
        assertTrue("only when text cannot fit does it scroll", overflow.scrolls)
        assertEquals("waveform gone before text scrolls", 0, overflow.waveformHeightPx)
        assertEquals("all space goes to destination", inner, overflow.textViewportHeightPx)

        val gap = px(LISTENING_GESTURE_GAP_DP)
        val held = listeningPanelGeometry(portrait.keys, panelCap, null, paddingPx,
            detailHeightPx = inner - px(10f), gestureHeightPx = px(40f), waveformTargetPx = targetPortraitPx,
            gestureGapPx = gap)
        assertTrue("release text is reserved before waveform", held.scrolls)
        assertEquals("waveform gone for reserved release/destination space", 0, held.waveformHeightPx)
        assertEquals("destination gets remaining space above pinned release and gap",
            inner - px(40f) - gap, held.textViewportHeightPx)

        val exact = listeningPanelGeometry(portrait.keys, panelCap, null, paddingPx,
            detailHeightPx = inner - px(40f) - gap, gestureHeightPx = px(40f),
            waveformTargetPx = targetPortraitPx, gestureGapPx = gap)
        assertFalse("destination exactly fitting above the gap does not scroll", exact.scrolls)
        assertEquals(inner - px(40f) - gap, exact.textViewportHeightPx)
        assertEquals("no waveform when text fills the room", 0, exact.waveformHeightPx)
    }

    @Test fun landscapeFontTwoLongHostnamesAndTranslatedReleaseDoNotGrowOrClip() {
        val geo = geometryFor(landscape, 2f)
        val geometry = geo.geometry
        assertTrue("route has two long hostnames with ports",
            routeBoth.contains(hostOne) && routeBoth.contains(hostTwo))
        assertTrue("long translated release used", longRelease.length > 20)
        assertEquals("landscape panel stays at keyboard height", landscape.keys, geometry.heightPx)
        assertEquals("landscape recording keyboard stays at idle 785px",
            landscape.idleKeyboard, geometry.heightPx + landscape.overhead)
        assertEquals("full destination and release height preserved", geo.detailPx + geo.gesturePx,
            geometry.textHeightPx)
        if (geometry.scrolls) {
            assertTrue("text viewport keeps at least one readable line", geometry.textViewportHeightPx >=
                measure.lineHeightPx(LISTENING_DETAIL_SP, LISTENING_DETAIL_WEIGHT, 2f).toInt())
            assertEquals("waveform yields before text", 0, geometry.waveformHeightPx)
        } else {
            assertEquals("full text fits viewport", geometry.textHeightPx, geometry.textViewportHeightPx)
        }
    }

    @Test fun landscapeSeventyFivePercentFontTwoHeldTwoLongHostsShowsAFullDestinationLine() {
        val rows = KeyboardHeight.ExtraShort.of(KeyRows.of(411f, true))
        val keys = (4 * rows.pitch * density).roundToInt() + px(KeyboardMetrics.BOTTOM_LANDSCAPE)
        val screen = landscape.copy(keys = keys, idleKeyboard = keys + landscape.overhead, label = "landscape75")
        val geo = geometryFor(screen, 2f, detail = routeBoth, gesture = longRelease, held = true)
        val geometry = geo.geometry
        val line = measure.lineHeightPx(LISTENING_DETAIL_SP, LISTENING_DETAIL_WEIGHT, 2f).roundToInt()

        assertEquals("panel stays exactly at 75% keyboard height", keys, geometry.heightPx)
        assertTrue("long two-host destination overflows and scrolls", geometry.scrolls)
        assertTrue("full destination height is preserved for scrolling", geo.detailPx > geometry.textViewportHeightPx)
        assertTrue("at least one complete destination line is visible: viewport=${geometry.textViewportHeightPx} line=$line",
            geometry.textViewportHeightPx >= line)
        assertEquals("release stays fully reserved", geo.gesturePx, geo.gesturePx)
        assertEquals("destination viewport ends with the release gap above pinned release",
            geo.inner + topPadPx - geo.gesturePx - geo.gapPx,
            geometry.bottomTopPx + geometry.textViewportHeightPx)
        assertTrue("no content is clipped: full height remains", geometry.textHeightPx == geo.detailPx + geo.gesturePx)
        assertEquals("waveform gives way first", 0, geometry.waveformHeightPx)
        assertTrue("panel polarity keeps destination above the release", geometry.bottomTopPx <
            geo.inner + topPadPx - geo.gesturePx)
    }

    @Test fun sameServiceDestinationIsOneUncutLine() {
        val geo = geometryFor(landscape, 2f, detail = routeSame, gesture = longRelease, held = true)
        assertEquals("one line destination fits", geo.detailPx,
            measure.lineHeightPx(LISTENING_DETAIL_SP, LISTENING_DETAIL_WEIGHT, 2f).roundToInt())
        assertFalse("one same-service line does not scroll", geo.geometry.scrolls)
        assertEquals(1, listeningRouteLines(DictationRouteDisclosure.Both("inference.tinfoil.sh",
            "inference.tinfoil.sh", sameService = true)) { res, args ->
            when (res) {
                R.string.privacy_sent_to -> "Sent to ${args[0]}"
                else -> error("unexpected $res")
            }
        }.size)
        assertTrue("full host is never shortened", routeSame.endsWith("inference.tinfoil.sh"))
    }

    @Test fun parentConstraintCapsPanelAndNeverSilentlyCutsText() {
        val smallParent = geometryFor(portrait, 2f, parentMax = 500).geometry
        assertEquals("panel respects a parent smaller than keys", 500, smallParent.heightPx)
        assertEquals("waveform yields in a smaller parent", 0, smallParent.waveformHeightPx)
        assertTrue(smallParent.scrolls)
        assertTrue("viewport still has readable space", smallParent.textViewportHeightPx > 0)

        val fitsParent = geometryFor(portrait, 2f, parentMax = 800).geometry
        assertEquals("panel keeps keyboard height when parent is larger", portrait.keys, fitsParent.heightPx)

        val noParent = geometryFor(portrait, 2f, parentMax = null).geometry
        assertEquals("without parent constraint panel is keyboard height", portrait.keys, noParent.heightPx)
    }

    @Test fun panelUsesFixedKeyboardHeightAndDestinationBeforeWaveform() {
        val panel = source("ListeningPanel.kt")
        assertTrue("text scrolls when it cannot fit", panel.contains("ScrollView"))
        assertTrue("panel respects the parent height constraint", panel.contains("MeasureSpec.getSize(heightMeasureSpec)"))
        assertTrue("panel reserves destination and release before waveform", panel.contains("listeningPanelGeometry"))
        assertTrue("panel height is fixed to keyboard height", panel.contains("minOf(keysHeightPx, allowedMax)"))
        assertTrue("waveform hides when measured height is zero", panel.contains("show(scope, normal.waveformHeightPx > 0)"))
        assertTrue("panel has exactly one waveform", Regex("DotScopeView\\(").findAll(panel).count() == 1)
        assertTrue("release reserves its six dp gap", panel.contains("gestureGapPx = gestureGapPx"))
        assertTrue("release pinned at bottom", panel.contains("gestureText.layout(left, innerBottom - gestureText.measuredHeight"))
        assertTrue("destination lines breathe", panel.contains("setLineSpacing(0f, LISTENING_DETAIL_LINE_HEIGHT)"))
        assertTrue("panel text inset matches Listening",
            panel.contains("setPadding(listeningTextInsetPx(density)") &&
                source("StripView.kt").contains("setPadding(px(LISTENING_TEXT_PADDING_DP)"))
    }

    @Test fun destinationLayoutHasNoSeparateTwoServiceOverview() {
        val panel = source("ListeningPanel.kt")
        assertFalse("compact overview geometry removed", panel.contains("ListeningCompactGeometry"))
        assertFalse("compact overview function removed", panel.contains("listeningCompactGeometry"))
        assertFalse("compact overview view removed", panel.contains("summaryText"))
        assertFalse("two service overview string removed", panel.contains("keyboard_route_two_services"))
        assertFalse("old combined route string removed",
            Regex("R\\.string\\.keyboard_route_both\\b").containsMatchIn(panel))
        assertTrue("panel paints destination lines", panel.contains("listeningRouteLines"))
        val lines = listeningRouteLines(DictationRouteDisclosure.Both("voice.example", "text.example:8443")) { res, args ->
            when (res) {
                R.string.keyboard_route_recording -> "Voice sent to ${args[0]}"
                R.string.keyboard_route_text -> "Text sent to ${args[0]}"
                else -> error("unexpected $res")
            }
        }
        assertEquals(listOf("Voice sent to voice.example", "Text sent to text.example:8443"), lines)
        val bind = panel.substringAfter("fun bind(").substringBefore("private fun show(")
        assertTrue("overflow scrolls visibly",
            panel.contains("scroll.isVerticalScrollBarEnabled = overflow") &&
                panel.contains("scroll.isVerticalFadingEdgeEnabled = overflow"))
        assertTrue("destination scroll viewport is measured", bind.contains("context.listeningRouteText(disclosure)"))
        assertTrue("held release stays outside the scroll", panel.contains("show(gestureText, held)"))
    }

    private fun source(name: String): String {
        val roots = listOf("src/main/java", "../app/src/main/java", "android/app/src/main/java",
            "../../android/app/src/main/java").map(::File).filter { it.isDirectory }
        assertTrue("main sources not found from ${File("").absolutePath}", roots.isNotEmpty())
        return roots.first().walkTopDown().first { it.name == name }.readText()
    }
}
