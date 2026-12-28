package ly.anoma.hex.keyboard

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.children
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import ly.anoma.hex.R
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.typing.TypingPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real KeyPlaneView/KeyRowLayout/KeyCap path: Shift and language changes must not move planned corner hints,
 * and every visible digit must clear the ink actually drawn in both cases inside the rounded key. */
class HintShiftInstrumentedTest {
    companion object {
        lateinit var targetContext: Context
    }

    private class MemoryPrefs(initial: Map<String, Any?>) : SharedPreferences {
        private val values = HashMap<String, Any?>(initial)
        override fun getAll(): MutableMap<String, *> = HashMap(values)
        override fun getString(key: String, def: String?): String? = values[key] as? String ?: def
        override fun getStringSet(key: String, def: Set<String>?): MutableSet<String>? =
            (values[key] as? Set<String>)?.toMutableSet() ?: def?.toMutableSet()
        override fun getInt(key: String, def: Int): Int = values[key] as? Int ?: def
        override fun getLong(key: String, def: Long): Long = values[key] as? Long ?: def
        override fun getFloat(key: String, def: Float): Float = values[key] as? Float ?: def
        override fun getBoolean(key: String, def: Boolean): Boolean = values[key] as? Boolean ?: def
        override fun contains(key: String): Boolean = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = HashMap<String, Any?>()
            private val removed = HashSet<String>()
            private var clear = false
            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, value: Set<String>?) = apply { pending[key] = value }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun remove(key: String) = apply { removed.add(key); pending.remove(key) }
            override fun clear() = apply { clear = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clear) values.clear()
                for (k in removed) values.remove(k)
                for ((k, v) in pending) if (v == null) values.remove(k) else values[k] = v
            }
        }
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private class TypingContext(base: Context, private val typed: MemoryPrefs) : ContextWrapper(base) {
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            if (name == "typing") typed else super.getSharedPreferences(name, mode)
    }

    private fun themed(landscape: Boolean): Context {
        val config = Configuration(targetContext.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            Configuration.UI_MODE_NIGHT_NO
        config.orientation = if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
        config.fontScale = 1f
        return targetContext.createConfigurationContext(config)
    }

    private fun attach(ime: HexKeyboard, base: Context) {
        val method = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
        method.isAccessible = true
        method.invoke(ime, base)
    }

    private fun page(language: Spoken = Spoken.English, shifted: Boolean = false, locked: Boolean = false,
                     kind: FieldKind = FieldKind.Text) =
        KeyboardPage(language, symbols = false, more = false, shifted = shifted, locked = locked,
            enter = EnterKey(null, EnterKey.RETURN), kind = kind)

    private class ViewBox(val view: KeyboardView, val context: Context, val density: Float, val landscape: Boolean)

    private fun makeView(fontPercent: Int, heightPercent: Int, landscape: Boolean): ViewBox {
        val context = themed(landscape)
        val prefs = MemoryPrefs(mapOf(
            TypingPreferences.CUSTOM_HEIGHT to true,
            TypingPreferences.CUSTOM_HEIGHT_PERCENT to heightPercent,
            TypingPreferences.KEYBOARD_FONT_PERCENT to fontPercent,
        ))
        val ime = HexKeyboard()
        attach(ime, TypingContext(context, prefs))
        val view = KeyboardView(context, ime, compact = false)
        val density = context.resources.displayMetrics.density
        val w = ((if (landscape) 720 else 360) * density).roundToInt()
        val h = (620 * density).roundToInt()
        view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return ViewBox(view, context, density, landscape)
    }

    private fun measureLayout(box: ViewBox) {
        val density = box.density
        val w = ((if (box.landscape) 720 else 360) * density).roundToInt()
        val h = (620 * density).roundToInt()
        box.view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        box.view.layout(0, 0, box.view.measuredWidth, box.view.measuredHeight)
    }

    private fun descendants(view: ViewGroup): List<View> {
        val out = ArrayList<View>()
        for (i in 0 until view.childCount) {
            val child = view.getChildAt(i)
            out += child
            if (child is ViewGroup) out += descendants(child)
        }
        return out
    }

    private class Snap(
        val index: Int,
        val labelText: String,
        val hintText: String,
        val visible: Boolean,
        val size: Float,
        val baseline: Float,
        val inset: Float,
        val hintInk: RectF,
        val labelInk: RectF,
        val faceW: Float,
        val faceH: Float,
        val radius: Float,
        val inside: Boolean,
        val clearance: Float,
    )

    private fun inkBox(view: TextView): RectF {
        val bmp = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val pixels = IntArray(bmp.width * bmp.height)
        bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        var minX = bmp.width; var minY = bmp.height; var maxX = -1; var maxY = -1
        for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
            if (Color.alpha(pixels[y * bmp.width + x]) > 0) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        bmp.recycle()
        if (maxX < minX) return RectF()
        val ox = view.left + view.translationX
        val oy = view.top + view.translationY
        return RectF(ox + minX, oy + minY, ox + maxX + 1f, oy + maxY + 1f)
    }

    private fun insideRounded(r: RectF, w: Float, h: Float, radius: Float): Boolean {
        fun inside(x: Float, y: Float): Boolean {
            if (x < -0.01f || y < -0.01f || x > w + 0.01f || y > h + 0.01f) return false
            val rr = min(radius, min(w, h) / 2f)
            if (x < rr && y < rr && (x - rr) * (x - rr) + (y - rr) * (y - rr) > rr * rr + 0.02f) return false
            if (x > w - rr && y < rr && (x - (w - rr)) * (x - (w - rr)) + (y - rr) * (y - rr) > rr * rr + 0.02f) return false
            if (x < rr && y > h - rr && (x - rr) * (x - rr) + (y - (h - rr)) * (y - (h - rr)) > rr * rr + 0.02f) return false
            if (x > w - rr && y > h - rr && (x - (w - rr)) * (x - (w - rr)) + (y - (h - rr)) * (y - (h - rr)) > rr * rr + 0.02f) return false
            return true
        }
        return inside(r.left, r.top) && inside(r.right, r.top) && inside(r.left, r.bottom) && inside(r.right, r.bottom)
    }

    private fun boxGap(a: RectF, b: RectF): Float {
        val dx = maxOf(0f, maxOf(a.left - b.right, b.left - a.right))
        val dy = maxOf(0f, maxOf(a.top - b.bottom, b.top - a.bottom))
        return hypot(dx, dy)
    }

    private fun snapshot(view: KeyboardView): List<Snap> {
        val density = view.resources.displayMetrics.density
        val caps = descendants(view).filterIsInstance<KeyCap>()
            .filter { cap ->
                val label = cap.label
                label != null && (cap.face as ViewGroup).children.filterIsInstance<TextView>().any { it !== label }
            }
            .sortedWith(compareBy<KeyCap> { (it.parent as View).top }.thenBy { it.left })
        return caps.mapIndexed { index, cap ->
            val label = cap.label!!
            val hint = (cap.face as ViewGroup).children.filterIsInstance<TextView>().first { it !== label }
            val face = cap.face
            val visible = hint.visibility == View.VISIBLE
            val radius = minOf(KeyboardMetrics.CORNER * density, cap.height / 2f)
            if (!visible) {
                return@mapIndexed Snap(index, label.text.toString(), hint.text.toString(), false, 0f, 0f, 0f,
                    RectF(), RectF(), face.width.toFloat(), face.height.toFloat(), radius, true, Float.MAX_VALUE)
            }
            val baseline = (hint.top + hint.totalPaddingTop + (hint.layout?.getLineBaseline(0) ?: 0)).toFloat()
            val inset = face.width - hint.right.toFloat()
            val hi = inkBox(hint)
            val li = inkBox(label)
            Snap(index, label.text.toString(), hint.text.toString(), true, hint.textSize, baseline, inset,
                hi, li, face.width.toFloat(), face.height.toFloat(), radius,
                insideRounded(hi, face.width.toFloat(), face.height.toFloat(), radius), boxGap(hi, li))
        }
    }

    private fun assertRow(label: String, snaps: List<Snap>, density: Float) {
        assertEquals("$label: ten hinted row keys", 10, snaps.size)
        val visible = snaps.filter { it.visible }
        assertTrue("$label: row hides all or none (visible=${visible.size})", visible.isEmpty() || visible.size == snaps.size)
        if (visible.isEmpty()) return
        val first = visible.first()
        val minClear = 1.5f * density
        for (s in visible) {
            assertEquals("$label/${s.index} common size", first.size, s.size, 0.05f)
            assertEquals("$label/${s.index} common baseline", first.baseline, s.baseline, 0.6f)
            assertEquals("$label/${s.index} common right inset", first.inset, s.inset, 0.6f)
            assertTrue("$label/${s.index} hint ink exists", s.hintInk.width() > 0f && s.hintInk.height() > 0f)
            assertTrue("$label/${s.index} label ink exists", s.labelInk.width() > 0f && s.labelInk.height() > 0f)
            assertTrue("$label/${s.index} hint inside rounded key (ink=${s.hintInk}, face=${s.faceW}x${s.faceH}, r=${s.radius})", s.inside)
            assertTrue("$label/${s.index} clearance ${s.clearance} >= $minClear (${s.labelText} / ${s.hintText})",
                s.clearance >= minClear - 0.05f)
        }
    }

    private fun assertSame(label: String, a: List<Snap>, b: List<Snap>) {
        assertEquals("$label: same keys", a.size, b.size)
        for (i in a.indices) {
            val x = a[i]; val y = b[i]
            assertEquals("$label/$i: hint text unchanged", x.hintText, y.hintText)
            assertEquals("$label/$i: visibility unchanged", x.visible, y.visible)
            if (!x.visible) continue
            assertEquals("$label/$i: size unchanged (${x.labelText}->${y.labelText})", x.size, y.size, 0.05f)
            assertEquals("$label/$i: baseline unchanged (${x.labelText}->${y.labelText})", x.baseline, y.baseline, 0.6f)
            assertEquals("$label/$i: right inset unchanged (${x.labelText}->${y.labelText})", x.inset, y.inset, 0.6f)
        }
    }

    @Test fun hintGeometrySurvivesShiftCapsLockAndLanguageSwitchAcrossSizesAndHeights() {
        for (landscape in listOf(false, true)) for (height in listOf(75, 100, 125)) {
            for (font in listOf(105, 110, 115, 120, 125, 130)) {
                val tag = "land=$landscape h=$height f=$font"
                // Open with small letters, then Shift (no layout pass), caps lock, Shift off, language switch.
                val lowerBox = makeView(font, height, landscape)
                lowerBox.view.showPage(page(shifted = false))
                measureLayout(lowerBox)
                val lower = snapshot(lowerBox.view)
                assertRow("$tag lower-open", lower, lowerBox.density)
                if (height >= 100) {
                    assertTrue("$tag: hints must stay visible at ${height}% height", lower.all { it.visible })
                }

                lowerBox.view.showPage(page(shifted = true))
                val upper = snapshot(lowerBox.view)
                assertRow("$tag lower-then-shift", upper, lowerBox.density)
                assertSame("$tag lower->shift", lower, upper)

                lowerBox.view.showPage(page(shifted = true, locked = true))
                val caps = snapshot(lowerBox.view)
                assertRow("$tag caps-lock", caps, lowerBox.density)
                assertSame("$tag shift->caps", lower, caps)

                lowerBox.view.showPage(page(shifted = false))
                val off = snapshot(lowerBox.view)
                assertRow("$tag shift-off", off, lowerBox.density)
                assertSame("$tag lower->off", lower, off)

                lowerBox.view.showPage(page(language = Spoken.Vietnamese, shifted = false))
                val swapped = snapshot(lowerBox.view)
                assertRow("$tag spacebar-language", swapped, lowerBox.density)
                assertSame("$tag lower->language", lower, swapped)

                // Open with capitals, then Shift off (both without layout).
                val upperBox = makeView(font, height, landscape)
                upperBox.view.showPage(page(shifted = true))
                measureLayout(upperBox)
                val upperOpen = snapshot(upperBox.view)
                assertRow("$tag upper-open", upperOpen, upperBox.density)
                assertSame("$tag lower-open vs upper-open", lower, upperOpen)

                upperBox.view.showPage(page(shifted = false))
                val upperOff = snapshot(upperBox.view)
                assertRow("$tag upper-then-off", upperOff, upperBox.density)
                assertSame("$tag upper-open->off", upperOpen, upperOff)
            }
        }
    }

    @Test fun commaEmojiMarkReplansForItsChangingLabelAndStaysInsideAndClear() {
        var sawVisible = false
        for (landscape in listOf(false, true)) for (height in listOf(75, 100, 125)) {
            val box = makeView(130, height, landscape)
            box.view.showPage(page(kind = FieldKind.Text))
            measureLayout(box)
            for ((kind, label) in listOf(FieldKind.Text to ",", FieldKind.Email to "@", FieldKind.Url to "/")) {
                if (kind != FieldKind.Text) {
                    box.view.showPage(page(kind = kind))
                    measureLayout(box)
                }
                val comma = descendants(box.view).filterIsInstance<KeyCap>().firstOrNull { cap ->
                    cap.label?.text?.toString() == label &&
                        (cap.face as ViewGroup).children.any { it is ImageView }
                }
                assertNotNull("comma key for label $label at land=$landscape h=$height", comma)
                comma!!
                val face = comma.face
                val icon = (face as ViewGroup).children.filterIsInstance<ImageView>().first()
                assertTrue("emoji icon measured land=$landscape h=$height label=$label", icon.width > 0 && icon.height > 0)
                if (icon.visibility == View.VISIBLE) {
                    sawVisible = true
                    val iconBox = RectF(icon.left.toFloat(), icon.top.toFloat(), icon.right.toFloat(), icon.bottom.toFloat())
                    val radius = minOf(KeyboardMetrics.CORNER * box.density, comma.height / 2f)
                    assertTrue("emoji inside rounded key land=$landscape h=$height label=$label",
                        insideRounded(iconBox, face.width.toFloat(), face.height.toFloat(), radius))
                    val ink = inkBox(comma.label!!)
                    assertTrue("emoji clear of comma ink land=$landscape h=$height label=$label",
                        boxGap(iconBox, ink) >= 1.5f * box.density - 0.05f)
                } else {
                    assertTrue("emoji hidden only by its plan land=$landscape h=$height label=$label",
                        comma.hintIconPlan?.hidden == true)
                }
            }
        }
        assertTrue("comma emoji mark shown at a normal height", sawVisible)
    }
}
