package ly.anoma.hex.cleanup

import android.content.SharedPreferences
import java.io.File
import ly.anoma.hex.InstructionsDraft
import ly.anoma.hex.instructionsDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Finding 9: the shorter visible default is localised, its stored text (and the old default
 * exactly) still runs the unchanged default processing prompt, and custom text stays untouched. */
class InstructionsDefaultTest {
    private class MemoryPrefs : SharedPreferences {
        private val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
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

    private class KeyStore : AiKeyStore {
        private var stored: String? = null
        private var boundTo: String? = null
        override fun save(key: String, binding: String) { stored = key; boundTo = binding }
        override fun load(binding: String): KeyRead = if (boundTo == binding && stored != null) KeyRead.Usable(stored!!) else KeyRead.Missing
        override fun clear(): Boolean { stored = null; boundTo = null; return true }
        override fun hasSaved(): Boolean = stored != null
    }

    private fun source(name: String): String {
        val roots = listOf("src/main/java", "../app/src/main/java", "android/app/src/main/java",
            "../../android/app/src/main/java").map(::File).filter { it.isDirectory }
        assertTrue("main sources not found from ${File("").absolutePath}", roots.isNotEmpty())
        return roots.first().walkTopDown().first { it.name == name }.readText()
    }

    @Test fun defaultAndLegacyTextsRunDefaultProcessingAndCustomStaysCustom() {
        assertTrue(CleanupClient.isDefaultInstructions(""))
        assertTrue(CleanupClient.isDefaultInstructions("   "))
        assertTrue(CleanupClient.isDefaultInstructions(CleanupClient.DEFAULT_INSTRUCTIONS))
        assertTrue(CleanupClient.isDefaultInstructions(CleanupClient.LEGACY_DEFAULT_INSTRUCTIONS))
        assertFalse(CleanupClient.isDefaultInstructions("Be brief."))
        assertFalse(CleanupClient.isDefaultInstructions(CleanupClient.LEGACY_DEFAULT_INSTRUCTIONS + " "))

        val model = "test-model"
        val text = "đi chợ mua thịt cá rau"
        val plain = String(CleanupClient.requestBody(model, text), Charsets.UTF_8)
        assertEquals(plain, String(CleanupClient.requestBody(model, text, CleanupClient.DEFAULT_INSTRUCTIONS), Charsets.UTF_8))
        assertEquals(plain, String(CleanupClient.requestBody(model, text, CleanupClient.LEGACY_DEFAULT_INSTRUCTIONS), Charsets.UTF_8))
        assertTrue(plain.contains("You clean up dictated text"))
        assertFalse(plain.contains("<<<instructions>>>"))
        val custom = String(CleanupClient.requestBody(model, text, "Be brief."), Charsets.UTF_8)
        assertTrue(custom.contains("<<<instructions>>>"))
        assertTrue(custom.contains("Be brief."))
        assertTrue(custom.contains("Return only the resulting text"))
    }

    @Test fun storedLegacyDefaultCountsAsDefaultAndCustomStaysUntouched() {
        val s = AiCleanupSettings(MemoryPrefs(), KeyStore())
        s.baseUrl = "https://api.example.com/v1"
        s.model = "test-model"
        s.saveKey("sk-test", CleanupUrls.bindingOf("https://api.example.com/v1"))
        s.privacyAckHost = s.destination.orEmpty()
        s.enabled = true
        s.instructions = CleanupClient.LEGACY_DEFAULT_INSTRUCTIONS
        assertTrue(CleanupClient.isDefaultInstructions(s.instructions))
        assertEquals(CleanupClient.LEGACY_DEFAULT_INSTRUCTIONS, s.reloadForSend()?.instructions)
        // Custom text is stored and sent exactly as written.
        val custom = "Write it as a polite email. Keep the name Jon."
        s.instructions = custom
        assertEquals(custom, s.instructions)
        assertEquals(custom, s.reloadForSend()?.instructions)
        assertFalse(CleanupClient.isDefaultInstructions(s.instructions))
    }

    @Test fun visibleDefaultIsLocalisedWhileProcessingPromptIsUnchanged() {
        val base = File("src/main/res/values/strings.xml").readText()
        assertTrue(base.contains("<string name=\"instructions_default\">${CleanupClient.DEFAULT_INSTRUCTIONS}</string>"))
        val page = source("AiCleanupPage.kt")
        assertTrue(page.contains("stringResource(R.string.instructions_default)"))
        assertTrue(page.contains("CleanupClient.isDefaultInstructions(settings.instructions)"))
        // The processing prompt itself did not change with the visible copy.
        assertTrue(CleanupClient.SYSTEM_PROMPT.contains("Fix punctuation, capitalisation, filler words, repeated words"))
        assertFalse(CleanupClient.SYSTEM_PROMPT.contains(CleanupClient.DEFAULT_INSTRUCTIONS))
    }

    @Test fun instructionsDraftStaysIndependentWhileFocusedAndBlankBecomesDefaultOnLeave() {
        val default = CleanupClient.DEFAULT_INSTRUCTIONS
        val custom = "Write it as a polite email."
        // Stored default or legacy default shows the localized default, advances stay custom.
        assertEquals(InstructionsDraft(default), instructionsDraft("", default))
        assertEquals(InstructionsDraft(default), instructionsDraft(CleanupClient.LEGACY_DEFAULT_INSTRUCTIONS, default))
        assertEquals(InstructionsDraft(custom), instructionsDraft(custom, default))
        // Clearing while focused keeps the draft blank (never restores the default mid-edit).
        var draft = instructionsDraft(custom, default).focus(true, default).typed("")
        assertEquals("", draft.text)
        assertTrue(draft.focused)
        assertEquals("", draft.stored(default))
        // Leaving with a blank (or whitespace-only) draft decides it as the localized default.
        assertEquals(InstructionsDraft(default), draft.focus(false, default))
        assertEquals(InstructionsDraft(default),
            instructionsDraft(custom, default).focus(true, default).typed("   ").focus(false, default))
        // A custom draft survives focus loss as custom and stores unchanged.
        val kept = instructionsDraft(custom, default).focus(true, default).typed("Keep this.").focus(false, default)
        assertEquals("Keep this.", kept.text)
        assertEquals("Keep this.", kept.stored(default))
        // A visible localized default stores as the default prompt (blank).
        assertEquals("", InstructionsDraft(default).stored(default))
        // Source: draft lives in plain remember, independent of revision while focused; blur settles it.
        val page = source("AiCleanupPage.kt")
        assertFalse(page.contains("remember(revision, defaultText)"))
        assertTrue(page.contains("var draft by remember { mutableStateOf(instructionsDraft(settings.instructions, defaultText)) }"))
        assertTrue(page.contains("if (!draft.focused) draft = instructionsDraft(settings.instructions, defaultText)"))
        assertTrue(page.contains(".onFocusChanged"))
        assertTrue(page.contains("val next = draft.focus(focus.isFocused, defaultText)"))
        assertTrue(page.contains("val customised = draft.text.isNotBlank() && draft.text != defaultText"))
    }
}
