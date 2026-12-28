package ly.anoma.hex.cleanup

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Repair round 1, items 5 and 8: no decryption while off, invalid edits switch off visibly,
 * the revision rises on every relevant change, and the dictation snapshot carries no key. */
class AiCleanupSettingsTest {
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

    private class CountingKeyStore : AiKeyStore {
        private var stored: String? = null
        private var boundTo: String? = null
        var loads = 0
        override fun save(key: String, binding: String) { stored = key; boundTo = binding }
        override fun load(binding: String): KeyRead {
            loads++
            if (stored == null) return KeyRead.Missing
            return if (boundTo == binding) KeyRead.Usable(stored!!) else KeyRead.Invalid()
        }
        override fun clear(): Boolean { stored = null; boundTo = null; return true }
        override fun hasSaved(): Boolean = stored != null
    }

    private fun settings(keyStore: CountingKeyStore = CountingKeyStore()): AiCleanupSettings {
        val s = AiCleanupSettings(MemoryPrefs(), keyStore)
        s.baseUrl = "https://api.example.com/v1"
        s.model = "test-model"
        s.saveKey("sk-test", CleanupUrls.bindingOf("https://api.example.com/v1"))
        return s
    }

    @Before fun clearProviderCache() { ProviderStateCache.clear() }

    @Test fun revisionRisesOnToggleUrlModelAndKeyChanges() {
        val store = CountingKeyStore()
        val s = settings(store)
        val atEnable = s.revision()
        s.enabled = true
        assertTrue(s.revision() > atEnable)
        val atUrl = s.revision()
        s.baseUrl = "https://api.example.com/v2"
        assertTrue(s.revision() > atUrl)
        val atModel = s.revision()
        s.model = "other-model"
        assertTrue(s.revision() > atModel)
        val atKey = s.revision()
        s.saveKey("sk-two", CleanupUrls.bindingOf("https://api.example.com/v2"))
        assertTrue(s.revision() > atKey)
        val atClear = s.revision()
        s.clearKey()
        assertTrue(s.revision() > atClear)
        assertFalse(s.enabled)
    }

    @Test fun noDecryptionWhileOff() {
        val store = CountingKeyStore()
        val s = settings(store)
        store.loads = 0
        assertNull(s.reloadForSend())
        assertEquals(0, store.loads)
        assertFalse(s.settingsUsableForSendGate())
        // Off-main resolution while off does not decrypt the key either.
        s.refreshStateNow()
        assertEquals(0, store.loads)
        assertFalse(s.settingsUsableForSendGate())
        assertEquals(0, store.loads)
    }

    @Test fun reloadForSendLoadsTheKeyWhenOn() {
        val store = CountingKeyStore()
        val s = settings(store)
        s.privacyAckHost = s.destination.orEmpty()
        s.enabled = true
        store.loads = 0
        val config = s.reloadForSend()
        assertEquals(1, store.loads)
        assertEquals("sk-test", config?.apiKey)
        s.refreshStateNow()
        assertTrue(s.settingsUsableForSendGate())
        assertEquals(ProviderRun.On, s.cachedState().run)
    }

    @Test fun invalidUrlOrBlankModelSwitchesOffVisibly() {
        val s = settings()
        s.enabled = true
        s.baseUrl = "http://api.example.com/v1"
        assertFalse(s.enabled)
        s.baseUrl = "https://api.example.com/v1"
        s.enabled = true
        assertTrue(s.enabled)
        s.model = "   "
        assertFalse(s.enabled)
        s.model = "test-model"
        s.enabled = true
        s.baseUrl = ""
        assertFalse(s.enabled)
    }

    @Test fun portChangeClearsTheKeyExplicit443DoesNot() {
        val s = settings()
        s.enabled = true
        assertFalse(s.onBaseUrlEdited("https://api.example.com:443/v2"))
        assertTrue(s.hasSavedKey())
        assertTrue(s.onBaseUrlEdited("https://api.example.com:8443/v1"))
        assertFalse(s.hasSavedKey())
        assertFalse(s.enabled)
    }

    @Test fun hostChangeClearsTheKeyAndSwitchesOff() {
        val s = settings()
        s.enabled = true
        assertTrue(s.onBaseUrlEdited("https://other.example.com/v1"))
        assertFalse(s.hasSavedKey())
        assertFalse(s.enabled)
    }

    // Direct address edits clear the key/binding and reload only pairs a key with its own binding.
    @Test fun reloadRejectsKeyBoundToADifferentBinding() {
        val s = settings()
        s.privacyAckHost = s.destination.orEmpty()
        s.enabled = true
        // Direct URL write bypassing onBaseUrlEdited: the destination change turns the service off
        // and clears the old key's binding before anything could pair it with the new port.
        s.baseUrl = "https://api.example.com:8443/v1"
        assertFalse(s.enabled)
        assertFalse(s.hasSavedKey())
        assertNull(s.reloadForSend())
        s.privacyAckHost = "api.example.com:8443"
        s.enabled = true
        assertNull(s.reloadForSend())
        // Changing back to the old destination still has no key bound; a fresh save is required.
        s.baseUrl = "https://api.example.com:443/v1"
        assertFalse(s.enabled)
        s.privacyAckHost = "api.example.com:443"
        s.enabled = true
        assertNull(s.reloadForSend())
        assertTrue(s.saveKey("sk-8443", CleanupUrls.bindingOf(s.baseUrl)))
        s.enabled = true
        assertEquals("sk-8443", s.reloadForSend()?.apiKey)
    }

    @Test fun privacyAckStartsEmptyPersistsAndNeedsConfirmPerHost() {
        val s = settings()
        assertEquals("", s.privacyAckHost)
        assertTrue(ProviderConsent.needsConfirm(s.privacyAckHost, s.destination))
        s.privacyAckHost = s.destination.orEmpty()
        assertFalse(ProviderConsent.needsConfirm(s.privacyAckHost, s.destination))
        // A host change asks again; the same host does not.
        assertTrue(ProviderConsent.needsConfirm(s.privacyAckHost, "other.example.com"))
        assertFalse(ProviderConsent.needsConfirm("api.example.com", "api.example.com"))
        assertFalse(ProviderConsent.needsConfirm("", null))
        // Acknowledging changes nothing about the saved provider settings themselves.
        s.enabled = true
        val before = s.revision()
        s.privacyAckHost = "api.example.com"
        assertEquals(before, s.revision())
        assertTrue(s.enabled)
    }

    @Test fun dictationSnapshotCarriesNoKeyOrConfig() {
        val fields = AiCleanupSnapshot::class.java.declaredFields
            .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }.map { it.name }.toSet()
        assertEquals(setOf("revision", "fieldEligible", "language"), fields)
    }

    @Test fun instructionsDefaultBlankAndCustomWithMigration() {
        // Migration: settings saved before instructions existed keep working untouched,
        // and read back as the default instructions.
        val store = CountingKeyStore()
        val s = settings(store)
        s.privacyAckHost = s.destination.orEmpty()
        s.enabled = true
        assertEquals(CleanupClient.DEFAULT_INSTRUCTIONS, s.instructions)
        assertEquals(CleanupClient.DEFAULT_INSTRUCTIONS, s.reloadForSend()?.instructions)
        assertTrue(s.enabled)
        assertEquals("https://api.example.com/v1", s.baseUrl)
        assertEquals("test-model", s.model)
        assertTrue(s.hasSavedKey())
        // Blank means the default.
        s.instructions = "   "
        assertEquals(CleanupClient.DEFAULT_INSTRUCTIONS, s.instructions)
        assertEquals(CleanupClient.DEFAULT_INSTRUCTIONS, s.reloadForSend()?.instructions)
        // Custom instructions are stored (bounded) and ride the send snapshot.
        val custom = "Write it as a polite email. Keep the name Jon."
        s.instructions = custom
        assertEquals(custom, s.instructions)
        assertEquals(custom, s.reloadForSend()?.instructions)
        s.instructions = "x".repeat(1_500)
        assertEquals(AiCleanupSettings.MAX_INSTRUCTIONS, s.instructions.length)
    }
}
