package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import android.text.InputType
import android.view.inputmethod.EditorInfo
import java.io.IOException
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.typing.TypingPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** AI clean-up's "Use original": a cleaned dictation swaps back to the original text, shaped as
 * it would have gone in, with Undo dictation still removing it whole afterwards. */
class CleanupSwapTest {
    private class Field(var text: String = "", var cursor: Int = 0) : KeyboardTextTarget {
        override val connected = true
        override fun before(length: Int) = text.substring(maxOf(0, cursor - length), cursor)
        override fun after(length: Int) = text.substring(cursor, minOf(text.length, cursor + length))
        override fun selected() = ""
        override fun capsMode(mask: Int) = 0
        override fun commit(text: String): Boolean {
            this.text = this.text.substring(0, cursor) + text + this.text.substring(cursor)
            cursor += text.length
            return true
        }
        override fun deleteBefore(length: Int): Boolean {
            val n = minOf(length, cursor)
            text = text.substring(0, cursor - n) + text.substring(cursor)
            cursor -= n
            return true
        }
        override fun deleteCodePointsBefore(count: Int) = deleteBefore(count)
        override fun beginBatch() {}
        override fun endBatch() {}
        override fun setSelection(start: Int, end: Int): Boolean { cursor = start.coerceIn(0, text.length); return true }
        override fun performEditorAction(id: Int) = true
        override fun defaultEditorAction() = true
        override fun sendKey(code: Int) {}
    }

    private class MemoryPrefs : SharedPreferences {
        private val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val edits = HashMap<String, Any?>()
            override fun putString(key: String?, value: String?) = apply { if (key != null) edits[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) edits[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) edits[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) edits[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) edits[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) edits[key] = value }
            override fun remove(key: String?) = apply { if (key != null) edits[key] = null }
            override fun clear() = apply { edits.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() { map.putAll(edits) }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private class Surface : KeyboardSurface {
        override fun showPage(page: KeyboardPage) {}
        override fun shown(slots: List<ly.anoma.hex.typing.Suggestion?>) {}
        override fun undoDictation(shown: Boolean) {}
    }

    private fun engine(field: Field): KeyboardEngine {
        val engine = KeyboardEngine(field, TypingPreferences(MemoryPrefs()), { Spoken.English }, { "en" },
            loadDecoder = { throw IOException("no model in this harness") },
            clock = { 1_000L }, main = null)
        engine.surface = Surface()
        engine.startInput(EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = 0
            initialSelStart = field.cursor
            initialSelEnd = field.cursor
        })
        engine.configureTyping()
        return engine
    }

    @Test fun useOriginalSwapsTheCleanedTextAndUndoStillRemovesItAll() {
        val field = Field()
        val engine = engine(field)
        // The cleaned text went in (formatted original was "Um cleaned text here.").
        engine.insertDictation("Cleaned text here.", "en", signature = false,
            heard = "um cleaned text here", learn = true)
        assertEquals("Cleaned text here.", field.text)
        assertTrue(engine.canSwapDictation)
        // "Use original" swaps it, shaped as the original would have gone in.
        assertTrue(engine.swapDictation("Um cleaned text here.", "en", signature = false,
            heard = "um cleaned text here", learn = true))
        assertEquals("Um cleaned text here.", field.text)
        assertTrue(engine.canSwapDictation)
        // Undo dictation still removes the (swapped) dictation whole.
        engine.undoDictation()
        assertEquals("", field.text)
        assertFalse(engine.canSwapDictation)
    }

    @Test fun swapAfterAnEditIsRefused() {
        val field = Field()
        val engine = engine(field)
        engine.insertDictation("Cleaned text here.", "en")
        // The person typed after it: the dictation is no longer undoable, so no swap either.
        field.commit(" more")
        assertFalse(engine.canSwapDictation)
        assertFalse(engine.swapDictation("Um cleaned text here.", "en"))
        assertEquals("Cleaned text here. more", field.text)
    }
}
