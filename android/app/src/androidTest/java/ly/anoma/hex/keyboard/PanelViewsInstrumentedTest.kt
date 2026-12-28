package ly.anoma.hex.keyboard

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.ProgressBar
import java.lang.reflect.Field
import kotlin.math.pow
import kotlin.math.roundToInt
import ly.anoma.hex.R
import ly.anoma.hex.speech.SpeechPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelViewsInstrumentedTest {
    companion object {
        lateinit var targetContext: Context
    }

    private fun themed(dark: Boolean, landscape: Boolean, fontScale: Float): Context {
        val config = Configuration(targetContext.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            (if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
        config.orientation = if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
        config.fontScale = fontScale
        return targetContext.createConfigurationContext(config)
    }

    private fun descendants(view: ViewGroup): List<View> {
        val result = ArrayList<View>()
        for (index in 0 until view.childCount) {
            val child = view.getChildAt(index)
            result += child
            if (child is ViewGroup) result += descendants(child)
        }
        return result
    }

    private fun draw(view: View): Bitmap {
        val bitmap = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return bitmap
    }

    private fun painted(bitmap: Bitmap): Int {
        var count = 0
        for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
            if (Color.alpha(bitmap.getPixel(x, y)) > 0) count++
        }
        return count
    }

    private fun samePixels(a: Bitmap, b: Bitmap): Boolean {
        if (a.width != b.width || a.height != b.height) return false
        for (y in 0 until a.height) for (x in 0 until a.width) {
            if (a.getPixel(x, y) != b.getPixel(x, y)) return false
        }
        return true
    }

    private fun brightestRowAlpha(bitmap: Bitmap, from: Int, to: Int): Int {
        var best = 0
        for (y in from..to) for (x in 0 until bitmap.width) best = maxOf(best, Color.alpha(bitmap.getPixel(x, y)))
        return best
    }

    private fun luminance(color: Int): Double {
        fun channel(value: Int): Double {
            val c = value / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(Color.red(color)) + 0.7152 * channel(Color.green(color)) + 0.0722 * channel(Color.blue(color))
    }

    private fun contrast(a: Int, b: Int): Double {
        val la = luminance(a); val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    @Test fun listeningPanelHasOneAttachedVisibleMovingWaveformInEveryState() {
        for (dark in listOf(false, true)) for (landscape in listOf(false, true)) for (held in listOf(false, true)) {
            val context = themed(dark, landscape, 1f)
            val density = context.resources.displayMetrics.density
            val panel = ListeningPanel(context)
            panel.configureHeight((if (landscape) 200 else 300).let { (it * density).roundToInt() },
                (48 * density).roundToInt())
            panel.bind(DictationRouteDisclosure.Phone, held)
            val width = ((if (landscape) 720 else 360) * density).roundToInt()
            panel.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)

            val scopes = descendants(panel).filterIsInstance<DotScopeView>()
            assertEquals("light=$dark landscape=$landscape held=$held", 1, scopes.size)
            val scope = scopes.single()
            assertSame(panel, scope.parent)
            assertEquals(View.VISIBLE, scope.visibility)
            assertTrue("scope width", scope.width > 0)
            assertTrue("scope height", scope.height > 0)
            assertTrue("scope inside panel horizontally", scope.left >= 0 && scope.right <= panel.width)
            assertTrue("scope inside panel vertically", scope.top >= 0 && scope.bottom <= panel.height)

            val silent = draw(scope)
            assertTrue("silent dot row is visible", painted(silent) > 0)
            val center = silent.height / 2
            val middle = brightestRowAlpha(silent, (center - 2).coerceAtLeast(0), (center + 2).coerceAtMost(silent.height - 1))
            val outer = maxOf(brightestRowAlpha(silent, 0, 1), brightestRowAlpha(silent, silent.height - 2, silent.height - 1))
            assertTrue("brighter middle line: middle=$middle outer=$outer", middle > outer)

            panel.setLevel(0.9f)
            val moving = draw(scope)
            assertFalse("waveform must move with real levels", samePixels(silent, moving))
        }
    }

    @Test fun transcribingSpinnerIsAttachedVisibleAndContrastsWithItsBackground() {
        for (dark in listOf(false, true)) {
            val context = themed(dark, landscape = false, fontScale = 1f)
            val ime = HexKeyboard()
            val attach = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            attach.isAccessible = true
            attach.invoke(ime, context)
            val view = KeyboardView(context, ime, compact = false)
            view.status(SpeechPhase.Transcribing, "Turning speech into text…")
            val density = context.resources.displayMetrics.density
            val width = (360 * density).roundToInt()
            val height = (620 * density).roundToInt()
            view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)

            val spinners = descendants(view).filterIsInstance<ProgressBar>()
            assertEquals("one transcribing spinner (dark=$dark)", 1, spinners.size)
            val spinner = spinners.single()
            assertNotNull("spinner must have a parent", spinner.parent)
            assertEquals(View.VISIBLE, spinner.visibility)
            assertTrue("spinner must have a non-zero size", spinner.width > 0 && spinner.height > 0)
            assertTrue("spinner must be indeterminate", spinner.isIndeterminate)

            val tint = spinner.indeterminateTintList?.defaultColor
            assertNotNull("spinner must be tinted", tint)
            val background = context.getColor(R.color.keyboard)
            assertNotEquals("spinner colour must differ from its background (dark=$dark)", tint, background)
            assertTrue("spinner contrast (dark=$dark, tint=$tint, background=$background)",
                contrast(tint!!, background) >= 3.0)

            val hexKey = spinner.parent as ViewGroup
            val face = hexKey.getChildAt(0)
            val faceBackground = face.background
            assertNotNull("Hex key face has its state background", faceBackground)
            val sample = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
            faceBackground.setBounds(0, 0, 40, 40)
            faceBackground.draw(Canvas(sample))
            assertEquals("transcribing circle must not be a filled button (dark=$dark)",
                0, Color.alpha(sample.getPixel(20, 20)))
        }
    }

    @Test fun rebuildThemeHelperRespectsHeldPushToTalk() {
        for (dark in listOf(false, true)) {
            val context = themed(dark, landscape = false, fontScale = 1f)
            val ime = HexKeyboard()
            val attach = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            attach.isAccessible = true
            attach.invoke(ime, context)
            val view = KeyboardView(context, ime, compact = false)
            view.status(SpeechPhase.Transcribing, "Turning speech into text…")
            val density = context.resources.displayMetrics.density
            view.measure(MeasureSpec.makeMeasureSpec((360 * density).roundToInt(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec((620 * density).roundToInt(), MeasureSpec.EXACTLY))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            assertEquals(context.getColor(R.color.keyboard), (view.background as android.graphics.drawable.ColorDrawable).color)
            val ink = context.getColor(R.color.ink)
            val spinner = descendants(view).filterIsInstance<ProgressBar>().single()
            assertEquals(ink, spinner.indeterminateTintList?.defaultColor)
        }
    }
}
