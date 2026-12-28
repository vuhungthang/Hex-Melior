package ly.anoma.hex.cleanup

import android.content.SharedPreferences
import java.io.File
import java.io.IOException
import java.lang.reflect.Modifier
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import ly.anoma.hex.R
import ly.anoma.hex.sends
import ly.anoma.hex.keyboard.disclosure
import ly.anoma.hex.keyboard.recordingStillAllowed
import ly.anoma.hex.keyboard.textStillAllowed
import ly.anoma.hex.onlinedictation.OnlineDictationSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Findings 2, 3, 4, 8 and 14 on the JVM: one effective provider state, destination-checked key
 * retrieval for live use, Test and Copy, host-and-port consent with legacy default-port consent,
 * non-default port display, pending-key clearing on address change, test revision tracking and
 * validation messages. No network, no Keystore, no real provider. */
class ProviderStateTest {
    private class MemoryPrefs : SharedPreferences {
        private val map = HashMap<String, Any?>()
        /** Direct preference mutation without a revision bump, for stale-cache tests. */
        fun rawPut(key: String, value: Any?) { map[key] = value }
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

    private class TestKeyStore : AiKeyStore {
        var stored: String? = null
        var storedBinding: String? = null
        var fileExists = false
        var readable = true
        var throwing = false
        var clearFails = false
        var saveFailure: Throwable? = null
        var legacy = false
        var loads = 0
        var saves = 0
        override fun save(key: String, binding: String) {
            saves++
            if (throwing) throw RuntimeException("keystore unavailable")
            saveFailure?.let { throw it }
            stored = key; storedBinding = binding; fileExists = true; readable = true; legacy = false
        }
        override fun load(binding: String): KeyRead {
            loads++
            if (throwing) return KeyRead.TemporarilyUnavailable
            if (!fileExists) return KeyRead.Missing
            if (!readable) return KeyRead.Invalid()
            if (!legacy && storedBinding != binding) return KeyRead.Invalid()
            if (legacy) return KeyRead.Invalid(legacy = true)
            return KeyRead.Usable(stored ?: return KeyRead.Invalid())
        }
        override fun clear(): Boolean {
            if (clearFails) return false
            stored = null; storedBinding = null; fileExists = false; readable = true; legacy = false
            return true
        }
        override fun hasSaved(): Boolean { if (throwing) throw RuntimeException("keystore unavailable"); return fileExists }
        fun deleteFile() { fileExists = false }
        fun damage() { readable = false }
    }

    @Before fun clearProviderCache() { ProviderStateCache.clear() }

    private fun source(name: String): String {
        val roots = listOf("src/main/java", "../app/src/main/java", "android/app/src/main/java",
            "../../android/app/src/main/java").map(::File).filter { it.isDirectory }
        assertTrue("main sources not found from ${File("").absolutePath}", roots.isNotEmpty())
        return roots.first().walkTopDown().first { it.name == name }.readText()
    }

    private fun cleanup(store: TestKeyStore = TestKeyStore()): AiCleanupSettings {
        val s = AiCleanupSettings(MemoryPrefs(), store)
        s.baseUrl = "https://api.example.com/v1"
        s.model = "test-model"
        s.saveKey("sk-cleanup", CleanupUrls.bindingOf("https://api.example.com/v1"))
        s.privacyAckHost = "api.example.com"
        return s
    }

    private fun online(store: TestKeyStore = TestKeyStore()): OnlineDictationSettings {
        val s = OnlineDictationSettings(MemoryPrefs(), store)
        s.baseUrl = "https://api.example.com/v1"
        s.model = "test-model"
        s.saveKey("sk-online", CleanupUrls.bindingOf("https://api.example.com/v1"))
        s.privacyAckHost = "api.example.com"
        return s
    }

    /** Shared behaviour both provider settings classes must give. */
    private fun assertUsableForDestination(s: AiCleanupSettings, copy: (() -> Pair<String, String>?)?) {
        s.enabled = true
        s.refreshStateNow()
        val before = s.effectiveState()
        assertEquals(ProviderRun.On, before.run)
        assertTrue(before.on)
        assertEquals(ProviderRun.On, s.cachedState().run)
        assertTrue(s.cachedState().on)
        assertEquals("api.example.com", s.cachedState().destination)
        assertTrue(s.settingsUsableForSendGate())
        assertTrue(s.hasSavedKey())

        // Key file missing while the switch preference is still on: off everywhere, fail closed,
        // and the resolved missing key turns the stored switch off.
        s.clearKey()
        s.enabled = true // preference left on without a key
        s.refreshStateNow()
        assertFalse("resolved missing key turns the stored switch off", s.enabled)
        assertEquals(ProviderRun.Off, s.effectiveState().run)
        assertEquals(ProviderRun.Off, s.displayState().run)
        assertEquals(ProviderRun.Off, s.cachedState().run)
        assertFalse(s.effectiveState().on)
        assertFalse(s.settingsUsableForSendGate())
        assertNull(s.reloadForSend())
        assertFalse(s.hasSavedKey())
        assertFalse(s.canEnable())
        if (copy != null) assertNull(copy())

        // Key file present but damaged (cannot be read): the same answer everywhere.
        s.saveKey("sk-cleanup", CleanupUrls.bindingOf("https://api.example.com/v2"))
        s.enabled = true
        val keyStoreDamaged = (s.reloadForSend()?.apiKey)
        assertEquals("sk-cleanup", keyStoreDamaged)
        assertTrue(s.savedKeyFor(s.baseUrl) != null)
        // Directly write a URL for another port while the key stays bound to the default one.
        s.baseUrl = "https://api.example.com:8443/v1"
        // The cache from the old revision is stale: unresolved (not off), no destination named.
        assertEquals(ProviderRun.Unresolved, s.cachedState().run)
        assertNull(s.cachedState().destination)
        // A destination change turns the service off at once and clears the old key's binding.
        assertFalse(s.enabled)
        assertEquals(ProviderRun.Off, s.effectiveState().run)
        assertFalse(s.settingsUsableForSendGate())
        assertNull(s.reloadForSend())
        assertNull(s.savedKeyFor(s.baseUrl))
        s.refreshStateNow()
        assertEquals(ProviderRun.Off, s.cachedState().run)
        assertEquals("api.example.com:8443", s.cachedState().destination)
        // Even if turned on again for the new port, no key is bound: it resolves off and turns off.
        s.privacyAckHost = "api.example.com:8443"
        s.enabled = true
        s.refreshStateNow()
        assertFalse("missing bound key turns the stored switch off", s.enabled)
        assertEquals(ProviderRun.Off, s.effectiveState().run)
        assertEquals(ProviderRun.Off, s.cachedState().run)
        assertNull(s.reloadForSend())
        // The old key was cleared on the destination change and is never available again.
        assertNull(s.savedKeyFor("https://api.example.com/v1"))
        if (copy != null) assertNull(copy())
    }

    @Test fun effectiveStateAgreesEverywhereAndFailsClosedForMissingOrDamagedKey() {
        val store = TestKeyStore()
        val s = cleanup(store)
        assertUsableForDestination(s) { s.addressAndKeyForCopy() }
        // Missing file.
        s.baseUrl = "https://api.example.com/v1"
        s.privacyAckHost = "api.example.com"
        assertTrue(s.saveKey("sk-cleanup", CleanupUrls.bindingOf("https://api.example.com/v1")))
        s.enabled = true
        store.deleteFile()
        s.refreshStateNow()
        assertEquals(ProviderRun.KeyUnavailable, s.effectiveState().run)
        assertEquals(ProviderRun.KeyUnavailable, s.cachedState().run)
        assertFalse(s.settingsUsableForSendGate())
        assertNull(s.reloadForSend())
        assertFalse(s.hasSavedKey())
        assertNull(s.savedKeyFor("https://api.example.com/v1"))
        assertNull(s.addressAndKeyForCopy())
        // Damaged ciphertext: file exists, load returns null.
        s.saveKey("sk-cleanup", CleanupUrls.bindingOf("https://api.example.com/v1"))
        s.enabled = true
        store.damage()
        s.refreshStateNow()
        assertEquals(ProviderRun.KeyUnavailable, s.effectiveState().run)
        assertEquals(ProviderRun.KeyUnavailable, s.cachedState().run)
        assertFalse(s.displayState().on)
        assertFalse(s.settingsUsableForSendGate())
        assertNull(s.reloadForSend())
        assertFalse(s.hasSavedKey())
        assertNull(s.addressAndKeyForCopy())
    }

    @Test fun onlineDictationUsesTheSameEffectiveStateAndDestinationCheck() {
        val store = TestKeyStore()
        val s = online(store)
        s.enabled = true
        s.refreshStateNow()
        assertEquals(ProviderRun.On, s.effectiveState().run)
        assertTrue(s.cachedState().on)
        assertTrue(s.settingsUsableForSendGate())
        store.damage()
        // A cached On from before the damage can never send: the send gate decrypts fresh.
        assertNull(s.reloadForSend())
        assertEquals(ProviderRun.KeyUnavailable, s.effectiveState().run)
        assertFalse("invalid key turns the stored switch off", s.enabled)
        s.refreshStateNow()
        assertEquals(ProviderRun.Off, s.cachedState().run)
        assertTrue("invalid read leaves the file for replacement or deletion", store.fileExists)
        assertFalse(s.settingsUsableForSendGate())
        assertFalse(s.hasSavedKey())
        store.save("sk-online", "api.example.com:443")
        s.enabled = true
        s.baseUrl = "https://api.example.com:8443/v1"
        assertFalse(s.enabled)
        s.refreshStateNow()
        assertEquals(ProviderRun.Off, s.effectiveState().run)
        assertEquals(ProviderRun.Off, s.cachedState().run)
        assertNull(s.reloadForSend())
        assertNull(s.savedKeyFor(s.baseUrl))
        // Re-enabled for the new port with consent, the old key's binding still refuses and it
        // resolves off, turning the stored switch off.
        s.privacyAckHost = "api.example.com:8443"
        s.enabled = true
        s.refreshStateNow()
        assertFalse(s.enabled)
        assertEquals(ProviderRun.Off, s.effectiveState().run)
        assertEquals(ProviderRun.Off, s.cachedState().run)
        assertNull(s.reloadForSend())
        // The old key was cleared on the destination change; nothing serves any typed address.
        assertNull(s.savedKeyFor("https://api.example.com/v1"))
    }

    @Test fun effectiveStateRulesArePure() {
        assertEquals(ProviderRun.Off, providerRun(false, true, "m", true))
        assertEquals(ProviderRun.Off, providerRun(true, false, "m", true))
        assertEquals(ProviderRun.Off, providerRun(true, true, "  ", true))
        assertEquals(ProviderRun.KeyUnavailable, providerRun(true, true, "m", false))
        assertEquals(ProviderRun.Off, providerRun(true, true, "m", true, consentMatches = false))
        assertEquals(ProviderRun.On, providerRun(true, true, "m", true, consentMatches = true))
    }

    @Test fun testAndCopyRefuseAKeyBoundToAnotherHostOrPort() {
        val store = TestKeyStore()
        val s = cleanup(store)
        // Bound to api.example.com:443, the default port.
        assertEquals("sk-cleanup", s.savedKeyFor("https://api.example.com/v1"))
        assertEquals("sk-cleanup", s.savedKeyFor("https://api.example.com:443/v2"))
        assertNull(s.savedKeyFor("https://api.example.com:8443/v1"))
        assertNull(s.savedKeyFor("https://other.example.com/v1"))
        assertNull(s.savedKeyFor("http://api.example.com/v1"))
        assertNull(s.savedKeyFor(""))
        assertEquals("https://api.example.com/v1" to "sk-cleanup", s.addressAndKeyForCopy())

        // Key bound to another host: neither Test nor Copy may use it for this address.
        s.baseUrl = "https://this.example.com/v1"
        s.saveKey("sk-other", CleanupUrls.bindingOf("https://other.example.com/v1"))
        assertNull(s.savedKeyFor(s.baseUrl))
        assertNull(s.addressAndKeyForCopy())
        assertFalse(s.hasSavedKey())

        // Same host, another port: the key does not cross.
        s.baseUrl = "https://api.example.com:8443/v1"
        s.saveKey("sk-8443", CleanupUrls.bindingOf("https://api.example.com:8443/v1"))
        assertEquals("sk-8443", s.savedKeyFor(s.baseUrl))
        assertNull(s.savedKeyFor("https://api.example.com/v1"))
        assertEquals("https://api.example.com:8443/v1" to "sk-8443", s.addressAndKeyForCopy())

        val o = online(store)
        assertEquals("sk-online", o.savedKeyFor("https://api.example.com/v1"))
        o.baseUrl = "https://api.example.com:8443/v1"
        assertNull(o.savedKeyFor(o.baseUrl))
    }

    @Test fun consentIsHostAndPortAndLegacyConsentCountsOnlyForDefaultPort() {
        assertEquals("api.example.com:443", consentIdentity("api.example.com"))
        assertEquals("api.example.com:443", consentIdentity("API.Example.com"))
        assertEquals("api.example.com:8443", consentIdentity("api.example.com:8443"))
        assertNull(consentIdentity(""))
        assertNull(consentIdentity(null))
        // Legacy stored host without a port matches default HTTPS only.
        assertFalse(ProviderConsent.needsConfirm("api.example.com", "api.example.com"))
        assertFalse(ProviderConsent.needsConfirm("api.example.com", "api.example.com:443"))
        assertTrue(ProviderConsent.needsConfirm("api.example.com", "api.example.com:8443"))
        assertTrue(ProviderConsent.needsConfirm("api.example.com:443", "api.example.com:8443"))
        assertFalse(ProviderConsent.needsConfirm("api.example.com:8443", "api.example.com:8443"))
        assertTrue(ProviderConsent.needsConfirm("", "api.example.com"))
        // A destination captured when the dialog opened only confirms that exact host and port.
        assertTrue(ProviderConsent.confirmAllowed("api.example.com:8443", "api.example.com:8443", ready = true))
        assertFalse(ProviderConsent.confirmAllowed("api.example.com:8443", "api.example.com:443", ready = true))
        assertFalse(ProviderConsent.confirmAllowed("api.example.com:8443", "api.example.com:8443", ready = false))
        assertFalse(ProviderConsent.confirmAllowed(null, null, ready = true))
    }

    @Test fun nonDefaultPortIsShownWhereverTheDestinationIsNamed() {
        assertEquals("api.example.com", CleanupUrls.destinationOf("https://api.example.com/v1"))
        assertEquals("api.example.com", CleanupUrls.destinationOf("https://api.example.com:443/v1"))
        assertEquals("api.example.com:8443", CleanupUrls.destinationOf("https://api.example.com:8443/v1"))
        assertNull(CleanupUrls.destinationOf("http://api.example.com/v1"))
        val s = cleanup()
        s.baseUrl = "https://api.example.com:8443/v1"
        assertEquals("api.example.com:8443", s.destination)
        assertEquals("api.example.com:8443", s.effectiveState().destination)
        val line = ly.anoma.hex.privacyLineState(true, s.destination, false, null)
        assertEquals(ly.anoma.hex.PrivacyLine.VoiceSent("api.example.com:8443"), line)
        assertEquals("api.example.com:8443", ProviderConsent.confirmHost(s.destination))
    }

    @Test fun addressChangeClearsAnUnsavedKeyDraft() {
        val entered = ProviderDraft.typed(PendingKey(), "sk-draft", "https://api.example.com/v1")
        assertEquals(PendingKey("sk-draft", "api.example.com:443"), entered)
        // Same valid host and port before and after keeps the draft.
        assertEquals(entered to false, ProviderDraft.addressChanged(entered, "https://api.example.com:443/v2"))
        assertEquals(entered to false, ProviderDraft.addressChanged(entered, "https://api.example.com/v2"))
        // Any other address text change clears, including empty, invalid and partial states.
        for (next in listOf("", "h", "https://", "https://api", "https://api example.com/v1",
            "https://api.example.com:8443/v1", "https://other.example.com/v1",
            "https://api.example.com/v1?x=1")) {
            assertEquals("address $next", PendingKey() to true, ProviderDraft.addressChanged(entered, next))
        }
        // Editing as a person does: clearing to empty clears the draft at once, so nothing remains.
        val (afterClear, cleared) = ProviderDraft.addressChanged(entered, "")
        assertTrue(cleared)
        assertEquals(PendingKey(), afterClear)
        for (next in listOf("https://", "https://example2.invalid/v1")) {
            assertEquals(PendingKey() to false, ProviderDraft.addressChanged(afterClear, next))
        }
        // Typed while the address is invalid (the emulator sequence): the address becoming valid clears it.
        val invalidUrl = "https://example.invalid/v1?x=1"
        val unbound = ProviderDraft.typed(PendingKey(), "sk-123456789012345", invalidUrl)
        assertEquals(PendingKey("sk-123456789012345", null), unbound)
        val (offered, clearedOnValid) = ProviderDraft.addressChanged(unbound, "https://example2.invalid/v1")
        assertTrue(clearedOnValid)
        assertEquals(PendingKey(), offered)
        assertFalse(CleanupUrls.canTestProvider("https://example2.invalid/v1", "test-model",
            hasKey = offered.text.isNotBlank(), testing = false))
        // A different invalid text also clears an unanchored draft.
        assertEquals(PendingKey() to true, ProviderDraft.addressChanged(unbound, "https://example.invalid/v1?x=2"))
        // Emptying the field clears the draft text too.
        assertEquals(PendingKey(), ProviderDraft.typed(entered, "  ", "https://api.example.com/v1"))
        assertEquals(PendingKey("sk-draft", "api.example.com:443"),
            ProviderDraft.typed(entered, "sk-draft", "https://other.example.com/v1"))
        // The address field applies the rule on every change, and losing focus never re-attaches a draft.
        val page = source("ProviderSetupPage.kt")
        assertTrue(page.contains("ProviderDraft.readyForDestination(form.pendingKey, changed)"))
        assertFalse(page.contains("ProviderDraft.settled"))
        val urlField = page.substringAfter("BasicTextField(value = form.baseUrl")
            .substringBefore("textStyle = fieldStyle")
        val focusBlock = urlField.substringAfter(".onFocusChanged").substringBefore(".semantics")
        assertTrue(focusBlock.contains("form.urlFocused = it.isFocused"))
        assertFalse(focusBlock.contains("pendingKey"))
    }

    @Test fun portOrHostChangeWithUnsavedDraftShowsAndKeepsTheHostChangedNotice() {
        fun editAddress(start: String, target: String): Pair<PendingKey, Int?> {
            val settings = OnlineDictationSettings(MemoryPrefs(), TestKeyStore())
            settings.baseUrl = start
            settings.model = "test-model"
            var pending = ProviderDraft.typed(PendingKey(), "sk-draft", settings.baseUrl)
            var notice: Int? = null
            var lastBinding = CleanupUrls.bindingOf(start)
            fun step(next: String) {
                val (nextPending, cleared) = ProviderDraft.readyForDestination(pending, next)
                pending = nextPending
                val oldBinding = lastBinding
                val newBinding = CleanupUrls.bindingOf(next)
                val destinationChanged = oldBinding != null && newBinding != null &&
                    !oldBinding.equals(newBinding, ignoreCase = true)
                if (newBinding != null) lastBinding = newBinding
                val bindingChanged = settings.onBaseUrlEdited(next)
                notice = ProviderConsent.addressEditNotice(hadTest = false, current = notice,
                    cleared = cleared, destinationChanged = bindingChanged || destinationChanged)
            }
            // The emulator sequence: empty the field, then type the URL character by character; the trailing
            // path characters must not clear the notice once the port/host change showed it.
            step("")
            for (i in 0 until target.length) step(target.substring(0, i + 1))
            return pending to notice
        }

        val port = editAddress("https://example.invalid/v1", "https://example.invalid:8443/v1")
        assertEquals(PendingKey(), port.first)
        assertEquals("port-only change keeps the draft cleared and shows the notice", R.string.ai_cleanup_host_changed, port.second)
        val host = editAddress("https://example.invalid/v1", "https://other.example.invalid/v1")
        assertEquals(PendingKey(), host.first)
        assertEquals("host change with only a draft and no saved key", R.string.ai_cleanup_host_changed, host.second)

        // The notice stays through more address/model edits, then a typed key clears it.
        assertEquals(R.string.ai_cleanup_host_changed,
            ProviderConsent.addressEditNotice(hadTest = false, current = R.string.ai_cleanup_host_changed,
                cleared = false, destinationChanged = false))
        assertEquals(R.string.ai_cleanup_host_changed,
            ProviderConsent.otherEditNotice(hadTest = false, current = R.string.ai_cleanup_host_changed,
                keepHostChanged = true))
        assertNull(ProviderConsent.otherEditNotice(hadTest = false, current = R.string.ai_cleanup_host_changed,
            keepHostChanged = false))
        // A stale Test result still turns into the settings-changed notice when no host notice was shown.
        assertEquals(R.string.provider_settings_changed,
            ProviderConsent.otherEditNotice(hadTest = true, current = null, keepHostChanged = true))

        val page = source("ProviderSetupPage.kt")
        val dispose = page.substringAfter("DisposableEffect(kind)")
            .substringBefore("// Autofill opt-out")
        assertTrue("leaving the page clears a host-changed notice",
            dispose.contains("form.messageNotice == R.string.ai_cleanup_host_changed"))
        assertTrue(dispose.contains("form.message = null; form.messageNotice = null"))
        val keyField = page.substringAfter("BasicTextField(value = form.keyDraft")
            .substringBefore("singleLine = true")
        assertTrue("typing a key clears the host-changed notice",
            Regex("""edit\(\)""").containsMatchIn(keyField))
        assertFalse("typing a key does not keep the host-changed notice", keyField.contains("keepHostNotice = true"))
        val addressField = page.substringAfter("BasicTextField(value = form.baseUrl")
            .substringBefore("textStyle = fieldStyle")
        assertTrue(addressField.contains("ProviderConsent.addressEditNotice"))
        assertTrue(addressField.contains("destinationChanged"))
        val copyBlock = page.substringAfter("fun copyFromCleanup()").substringBefore("Column {")
        assertTrue("Copy success shows its own notice",
            copyBlock.substringAfter("if (saved)").substringBefore("} else {")
                .contains("R.string.online_dictation_copied"))
        assertTrue("Copy failure reports save failure",
            copyBlock.contains("R.string.provider_key_save_failed"))
    }

    @Test fun clearingTheWholeAddressWithASavedKeyShowsTheHostChangedNotice() {
        val page = source("ProviderSetupPage.kt")
        val urlField = page.substringAfter("BasicTextField(value = form.baseUrl")
            .substringBefore("textStyle = fieldStyle")
        assertTrue("address edit must remember whether a saved key existed before the edit",
            urlField.contains("hadSavedKey"))
        assertTrue("address edit must detect the saved key being deleted",
            urlField.contains("keyLost"))
        assertTrue("address edit must pass the lost key to the host-changed notice",
            urlField.contains("savedKeyLost = keyLost"))
        assertEquals("losing the saved key on an address edit shows the host-changed notice",
            R.string.ai_cleanup_host_changed,
            ProviderConsent.addressEditNotice(hadTest = false, current = null, cleared = false,
                destinationChanged = false, savedKeyLost = true))
    }

    @Test fun hostChangedNoticeSitsUnderKeyAndKeyStatusHasNormalDividerSpacing() {
        val page = source("ProviderSetupPage.kt")
        val keyColumn = page.substringAfter("val keyActionLast").substringBefore("\n            Rule()")
        assertTrue("host-changed notice condition is missing", page.contains(
            "form.messageNotice == R.string.ai_cleanup_host_changed"))
        val hostLabel = keyColumn.indexOf("if (hostChangedNotice)")
        val status = keyColumn.indexOf("effective.paused ->")
        assertTrue("host-changed notice must be inside the API key section", hostLabel >= 0)
        assertTrue("host-changed notice must appear under the API key field", hostLabel < status)
        assertTrue(keyColumn.substringAfter("if (hostChangedNotice)").substringBefore("when {")
            .contains("form.message!!"))
        val bottomMessage = page.substringAfter("if (form.message != null && !deletePending")
        assertTrue("host-changed notice must not remain under Test",
            bottomMessage.contains("!hostChangedNotice"))
        assertTrue("key availability status must use normal bottom spacing above the divider",
            page.contains("val keyStatusShown = effective.paused || effective.reconfirmKey || effective.keyUnavailable"))
        assertTrue(page.contains("bottom = if (keyActionLast) 6.dp else UiSpacing.rowVertical"))
        assertTrue(page.contains("!keyStatusShown && !hostChangedNotice"))
    }

    @Test fun oldTestResultAfterAnEditIsIgnored() {
        val runs = ProviderTestRuns()
        val first = ProviderTestRuns.Snapshot("https://api.example.com/v1", "model-a", "sk-a")
        val (gen1, call1) = runs.begin(first)
        assertSame(call1, runs.active())
        assertFalse(call1.cancelled)
        assertTrue(runs.accept(gen1, first, first))
        // Editing model, address or key draft cancels and bumps: the old result is stale.
        runs.cancel()
        assertTrue(call1.cancelled)
        assertNull(runs.active())
        assertFalse(runs.accept(gen1, first, first))
        assertFalse(runs.accept(gen1, first, first.copy(model = "model-b")))
        // A new test only accepts its own generation and matching snapshot.
        val second = ProviderTestRuns.Snapshot("https://api.example.com/v1", "model-b", "sk-b")
        val (gen2, call2) = runs.begin(second)
        assertTrue(runs.accept(gen2, second, second))
        assertFalse(runs.accept(gen1, first, first))
        assertFalse(runs.accept(gen2, second, second.copy(keyDraft = "sk-c")))
        assertFalse(runs.accept(gen2, second, second.copy(baseUrl = "https://api.example.com:8443/v1")))
        runs.finish(gen2)
        assertNull(runs.active())
        assertFalse(call2.cancelled)

        // All Test inputs are tied: Instructions and saved-key revision invalidate an old success.
        val withMore = ProviderTestRuns.Snapshot("https://api.example.com/v1", "model-a", "sk-a", "Be brief.", 4L)
        val (gen3, call3) = runs.begin(withMore)
        assertTrue(runs.accept(gen3, withMore, withMore))
        assertFalse(runs.accept(gen3, withMore, withMore.copy(instructions = "Be calm.")))
        assertTrue(runs.changed(gen3, withMore, withMore.copy(instructions = "Be calm.")))
        assertFalse(runs.accept(gen3, withMore, withMore.copy(savedKeyRevision = 5L)))
        assertTrue(runs.changed(gen3, withMore, withMore.copy(savedKeyRevision = 5L)))
        assertTrue(runs.changed(gen3, withMore, withMore.copy(model = "model-b")))
        runs.cancel()
        assertFalse(runs.changed(gen3, withMore, withMore.copy(instructions = "Be calm.")))
        assertTrue(call3.cancelled)

        // What an edit leaves in place of a result: its own notice, else "Settings changed. Test again.".
        assertEquals(R.string.provider_settings_changed, ProviderConsent.editNotice(hadTest = true))
        assertEquals(R.string.ai_cleanup_host_changed,
            ProviderConsent.editNotice(hadTest = true, notice = R.string.ai_cleanup_host_changed))
        assertNull(ProviderConsent.editNotice(hadTest = false))
    }

    @Test fun providerTestSuccessIsTiedToStoredInputsAndChangesOnOtherPages() {
        val page = source("ProviderSetupPage.kt")
        assertTrue(page.contains(
            "ProviderTestRuns.Snapshot(baseUrl.trim(), model.trim(), keyDraft.trim(), instructions, savedKeyRevision)"))
        assertTrue(page.contains("fun snapshotNow()"))
        assertTrue(page.contains("cleanupSettings.instructions.ifBlank"))
        assertTrue(page.contains("cleanupSettings.keyRevision()"))
        assertTrue(page.contains("onlineSettings.keyRevision()"))
        assertTrue(page.contains("val snapshot = snapshotNow()"))
        assertTrue(page.contains("form.lastSnapshot = snapshot"))
        assertTrue(page.contains("form.runs.changed(generation, snapshot, current)"))
        assertTrue(page.contains("form.message = context.getString(R.string.provider_settings_changed)"))
        // A change made on another page (stored Instructions, key revision, address or model) is
        // caught when the settings revision moves, invalidating a running or shown Test result.
        val effect = page.substringAfter("LaunchedEffect(kind, revision, providerCacheVersion)")
            .substringBefore("val urlProblem")
        assertTrue(effect.contains("form.lastSnapshot"))
        assertTrue(effect.contains("snapshotNow()"))
        assertTrue(effect.contains("form.runs.cancel()"))
        assertTrue(effect.contains("R.string.provider_settings_changed"))
    }

    @Test fun missingFieldGuidanceShowsOnlyWhenNeeded() {
        val url = "https://api.example.com/v1"
        // The initial empty page is quiet, and an invalid address is the address field's own feedback.
        assertNull(ProviderConsent.testMissingHint("", "", hasKey = false, testing = false))
        assertNull(ProviderConsent.testMissingHint("http://api.example.com/v1", "", hasKey = false, testing = false))
        assertNull(ProviderConsent.testMissingHint("", "model", hasKey = true, testing = false))
        // A valid address names the first missing field, one at a time.
        assertEquals(R.string.provider_need_model, ProviderConsent.testMissingHint(url, "  ", hasKey = false, testing = false))
        assertEquals(R.string.provider_need_key, ProviderConsent.testMissingHint(url, "model", hasKey = false, testing = false))
        assertNull(ProviderConsent.testMissingHint(url, "model", hasKey = true, testing = false))
        assertNull(ProviderConsent.testMissingHint(url, "", hasKey = false, testing = true))
    }

    @Test fun startPathAndHomeReadTheCacheWithoutCallingTheKeyStore() {
        val cleanupStore = TestKeyStore()
        val cleanup = cleanup(cleanupStore)
        cleanup.enabled = true
        cleanup.refreshStateNow() // the off-main resolution is the only Keystore read
        val cleanupLoads = cleanupStore.loads
        assertEquals(1, cleanupLoads)
        val onlineStore = TestKeyStore()
        val online = online(onlineStore)
        online.enabled = true
        online.refreshStateNow()
        val onlineLoads = onlineStore.loads
        assertEquals(1, onlineLoads)

        repeat(5) {
            assertTrue(cleanup.settingsUsableForSendGate())
            assertTrue(online.settingsUsableForSendGate())
            assertEquals(ProviderRun.On, cleanup.cachedState().run)
            assertEquals(ProviderRun.On, online.cachedState().run)
            assertEquals("api.example.com", cleanup.cachedState().destination)
            assertEquals("api.example.com", online.cachedState().destination)
            assertEquals(ly.anoma.hex.PrivacyLine.BothSent("api.example.com"),
                ly.anoma.hex.privacyLineFromStates(online.cachedState(), cleanup.cachedState()))
        }
        assertEquals("reading the start/Home cache must not touch the key store", cleanupLoads, cleanupStore.loads)
        assertEquals("reading the start/Home cache must not touch the key store", onlineLoads, onlineStore.loads)

        // The recording start reads cached state only; the field opening and settings changes resolve off-main.
        val keyboard = source("HexKeyboard.kt")
        val start = keyboard.substringAfter("private fun startedOptions")
            .substringBefore("private fun onlineEligibleNow")
        assertTrue(start.contains("onlineDictationSettings.cachedState()"))
        assertTrue(start.contains("aiCleanupSettings.cachedState()"))
        assertFalse(start.contains("displayState()"))
        assertFalse(start.contains("effectiveState()"))
        assertFalse(start.contains("hasSavedKey()"))
        assertFalse(start.contains("settingsUsableForSendGate()"))
        assertTrue(keyboard.contains("onlineDictationSettings.requestStateRefresh()"))
        assertTrue(keyboard.contains("aiCleanupSettings.requestStateRefresh()"))
        // Home/Settings composition reads the cache and schedules its resolution, never decrypting.
        val settings = source("HexSettings.kt")
        assertTrue(settings.contains("requestProviderStateRefresh(context)"))
        assertTrue(settings.contains(".cachedState()"))
        val privacy = settings.substringAfter("internal fun privacyLineStateOf")
            .substringBefore("internal fun privacyLineFromStates")
        assertFalse(privacy.contains("displayState()"))
        assertFalse(privacy.contains("effectiveState()"))
        assertFalse(privacy.contains("hasSavedKey()"))
        val main = source("MainActivity.kt")
        assertTrue(main.contains("ProviderStateCache.changes.collectAsState()"))
        assertTrue(main.contains("requestProviderStateRefresh(context)"))
        assertTrue(main.contains("remember(labelRevision, providerCacheVersion)"))
        // The cache holds no key: only flags, destination and binding.
        val effectiveFields = ProviderEffective::class.java.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) }.map { it.name }.toSet()
        assertEquals(setOf("run", "destination", "binding", "keyUsable"), effectiveFields)
        val cacheSource = source("ProviderStateCache.kt")
        assertFalse(cacheSource.contains("apiKey"))
        assertFalse(cacheSource.contains("loadKeyNow"))
        assertFalse(cacheSource.contains("Log."))
    }

    @Test fun staleCacheCannotSendOrNameAWrongDestination() {
        val prefs = MemoryPrefs()
        val store = TestKeyStore()
        val s = AiCleanupSettings(prefs, store)
        s.baseUrl = "https://api.example.com/v1"
        s.model = "test-model"
        s.saveKey("sk-test", CleanupUrls.bindingOf("https://api.example.com/v1"))
        s.privacyAckHost = "api.example.com"
        s.enabled = true
        s.refreshStateNow()
        assertTrue(s.cachedState().on)
        assertEquals("api.example.com", s.cachedState().destination)

        // A settings revision change makes the cache stale: unresolved (not off) and no destination named.
        s.baseUrl = "https://api.example.com:8443/v1"
        val stale = s.cachedState()
        assertEquals(ProviderRun.Unresolved, stale.run)
        assertNull(stale.destination)
        assertFalse(s.settingsUsableForSendGate())
        assertNull(s.reloadForSend())
        // After turning on again for the new port, the old key was cleared: it resolves off and
        // turns the stored switch off rather than naming a destination.
        s.privacyAckHost = "api.example.com:8443"
        s.enabled = true
        s.refreshStateNow()
        assertFalse(s.enabled)
        assertEquals(ProviderRun.Off, s.cachedState().run)
        assertEquals("api.example.com:8443", s.cachedState().destination)
        assertNull(s.reloadForSend())

        // Restore the default destination and cache an On state.
        s.baseUrl = "https://api.example.com/v1"
        s.saveKey("sk-test", CleanupUrls.bindingOf("https://api.example.com/v1"))
        s.privacyAckHost = "api.example.com"
        s.enabled = true
        s.refreshStateNow()
        assertTrue(s.cachedState().on)
        // A raw URL change without a revision bump must still be rejected by the destination check.
        prefs.rawPut("baseUrl", "https://other.example.com/v1")
        val rawStale = s.cachedState()
        assertEquals(ProviderRun.Unresolved, rawStale.run)
        assertNull(rawStale.destination)
        assertFalse(s.settingsUsableForSendGate())
        assertNull(s.reloadForSend())
        // Key-file presence changing without a revision bump also rejects the cache.
        prefs.rawPut("baseUrl", "https://api.example.com/v1")
        assertTrue(s.cachedState().on)
        store.deleteFile()
        val missing = s.cachedState()
        assertEquals(ProviderRun.Unresolved, missing.run)
        assertNull(missing.destination)
        assertFalse(s.settingsUsableForSendGate())
        assertNull(s.reloadForSend())

        // The online dictation cache rejects a changed destination the same way.
        val oPrefs = MemoryPrefs()
        val oStore = TestKeyStore()
        val o = OnlineDictationSettings(oPrefs, oStore)
        o.baseUrl = "https://api.example.com/v1"
        o.model = "test-model"
        o.saveKey("sk-online", CleanupUrls.bindingOf("https://api.example.com/v1"))
        o.privacyAckHost = "api.example.com"
        o.enabled = true
        o.refreshStateNow()
        assertTrue(o.cachedState().on)
        o.baseUrl = "https://api.example.com:8443/v1"
        assertFalse(o.enabled)
        assertEquals(ProviderRun.Unresolved, o.cachedState().run)
        assertNull(o.cachedState().destination)
        assertFalse(o.settingsUsableForSendGate())
        assertNull(o.reloadForSend())
    }

    @Test fun reloadForSendRequiresTheStartBindingForBothProviders() {
        val cleanup = cleanup(TestKeyStore())
        cleanup.enabled = true
        cleanup.refreshStateNow()
        val cleanupStart = cleanup.currentBinding()
        assertEquals("api.example.com:443", cleanupStart)
        assertEquals("sk-cleanup", cleanup.reloadForSend(cleanupStart)?.apiKey)
        assertNull(cleanup.reloadForSend("api.example.com:8443"))
        assertNull(cleanup.reloadForSend(null))

        // Destination changed after start, with a valid key bound to the new destination: the old
        // start binding still refuses, and only the new binding may send.
        cleanup.baseUrl = "https://other.example.com/v1"
        cleanup.saveKey("sk-other", CleanupUrls.bindingOf("https://other.example.com/v1"))
        cleanup.privacyAckHost = "other.example.com"
        cleanup.enabled = true
        cleanup.refreshStateNow()
        assertNull(cleanup.reloadForSend(cleanupStart))
        assertEquals("sk-other", cleanup.reloadForSend(cleanup.currentBinding())?.apiKey)

        val online = online(TestKeyStore())
        online.enabled = true
        online.refreshStateNow()
        val onlineStart = online.currentBinding()
        assertEquals("api.example.com:443", onlineStart)
        assertEquals("sk-online", online.reloadForSend(onlineStart)?.apiKey)
        assertNull(online.reloadForSend("api.example.com:8443"))
        assertNull(online.reloadForSend(null))

        // Same host, another port after start: the old start binding refuses.
        online.baseUrl = "https://api.example.com:8443/v1"
        online.saveKey("sk-port", CleanupUrls.bindingOf("https://api.example.com:8443/v1"))
        online.privacyAckHost = "api.example.com:8443"
        online.enabled = true
        online.refreshStateNow()
        assertNull(online.reloadForSend(onlineStart))
        assertEquals("sk-port", online.reloadForSend(online.currentBinding())?.apiKey)
    }

    @Test fun savingAKeyAfterKeyLossLeavesBothServicesOff() {
        val cleanupStore = TestKeyStore()
        val cleanup = cleanup(cleanupStore)
        cleanup.enabled = true
        cleanup.refreshStateNow()
        assertTrue(cleanup.effectiveState().on)

        // Missing key file while the stored switch is on.
        cleanupStore.deleteFile()
        cleanup.refreshStateNow()
        assertEquals(ProviderRun.KeyUnavailable, cleanup.effectiveState().run)
        assertFalse(cleanup.settingsUsableForSendGate())
        assertNull(cleanup.reloadForSend())
        cleanup.saveKey("sk-new", CleanupUrls.bindingOf("https://api.example.com/v1"))
        assertFalse("saving a key after loss leaves clean-up off", cleanup.enabled)
        assertFalse(cleanup.effectiveState().on)
        assertNull(cleanup.reloadForSend())
        cleanup.refreshStateNow()
        assertFalse(cleanup.settingsUsableForSendGate())

        // Damaged key ciphertext (file present, unreadable).
        cleanup.enabled = true
        cleanup.refreshStateNow()
        cleanupStore.damage()
        cleanup.refreshStateNow()
        assertEquals(ProviderRun.KeyUnavailable, cleanup.effectiveState().run)
        assertNull(cleanup.reloadForSend())
        cleanup.saveKey("sk-repaired", CleanupUrls.bindingOf("https://api.example.com/v1"))
        assertFalse("saving over a damaged key leaves clean-up off", cleanup.enabled)
        assertNull(cleanup.reloadForSend())

        // Online dictation the same.
        val onlineStore = TestKeyStore()
        val online = online(onlineStore)
        online.enabled = true
        online.refreshStateNow()
        assertTrue(online.effectiveState().on)
        onlineStore.deleteFile()
        online.refreshStateNow()
        assertEquals(ProviderRun.KeyUnavailable, online.effectiveState().run)
        assertNull(online.reloadForSend())
        online.saveKey("sk-new", CleanupUrls.bindingOf("https://api.example.com/v1"))
        assertFalse("saving a key after loss leaves online off", online.enabled)
        assertNull(online.reloadForSend())
        online.enabled = true
        online.refreshStateNow()
        onlineStore.damage()
        online.refreshStateNow()
        assertEquals(ProviderRun.KeyUnavailable, online.effectiveState().run)
        assertNull(online.reloadForSend())
        online.saveKey("sk-repaired", CleanupUrls.bindingOf("https://api.example.com/v1"))
        assertFalse("saving over a damaged key leaves online off", online.enabled)
        assertNull(online.reloadForSend())

        // A working key with matching consent may be replaced while the service stays on.
        val working = online(TestKeyStore())
        working.enabled = true
        working.refreshStateNow()
        assertTrue(working.effectiveState().on)
        working.saveKey("sk-replacement", CleanupUrls.bindingOf("https://api.example.com/v1"))
        assertTrue(working.enabled)
        assertEquals("sk-replacement", working.reloadForSend()?.apiKey)
    }

    @Test fun destinationChangeTurnsBothServicesOffEvenWithNoKeyToClear() {
        // Missing key at destination A, switch still on; a new dest in one edit turns it off.
        val cleanupStore = TestKeyStore()
        val cleanup = cleanup(cleanupStore)
        cleanup.enabled = true
        cleanupStore.deleteFile()
        cleanup.refreshStateNow()
        assertEquals(ProviderRun.KeyUnavailable, cleanup.effectiveState().run)
        cleanup.onBaseUrlEdited("https://other.example.com/v1")
        assertFalse(cleanup.enabled)
        assertEquals(ProviderRun.Off, cleanup.effectiveState().run)
        assertNull(cleanup.reloadForSend())
        cleanup.saveKey("sk-other", CleanupUrls.bindingOf("https://other.example.com/v1"))
        assertFalse(cleanup.enabled)
        assertNull(cleanup.reloadForSend())

        // Port change with no key to clear, and direct address replacement, behave the same.
        val cleanup2 = cleanup(TestKeyStore())
        cleanup2.enabled = true
        cleanup2.onBaseUrlEdited("https://api.example.com/v2") // same host and port: keeps it on
        assertTrue(cleanup2.enabled)
        cleanup2.onBaseUrlEdited("https://api.example.com:443/v1") // explicit same binding
        assertTrue(cleanup2.enabled)
        cleanup2.onBaseUrlEdited("https://api.example.com:9443/v1")
        assertFalse(cleanup2.enabled)
        val direct = cleanup(TestKeyStore())
        direct.enabled = true
        direct.baseUrl = "https://direct.example.com/v1"
        assertFalse(direct.enabled)
        assertEquals(ProviderRun.Off, direct.effectiveState().run)
        assertNull(direct.reloadForSend())

        val onlineStore = TestKeyStore()
        val online = online(onlineStore)
        online.enabled = true
        onlineStore.deleteFile()
        online.refreshStateNow()
        assertEquals(ProviderRun.KeyUnavailable, online.effectiveState().run)
        online.onBaseUrlEdited("https://other.example.com/v1")
        assertFalse(online.enabled)
        assertEquals(ProviderRun.Off, online.effectiveState().run)
        assertNull(online.reloadForSend())
        online.saveKey("sk-other", CleanupUrls.bindingOf("https://other.example.com/v1"))
        assertFalse(online.enabled)
        assertNull(online.reloadForSend())

        val online2 = online(TestKeyStore())
        online2.enabled = true
        online2.onBaseUrlEdited("https://api.example.com:8443/v1")
        assertFalse(online2.enabled)
        assertNull(online2.reloadForSend())
        val onlineDirect = online(TestKeyStore())
        onlineDirect.enabled = true
        onlineDirect.baseUrl = "https://direct.example.com/v1"
        assertFalse(onlineDirect.enabled)
        assertEquals(ProviderRun.Off, onlineDirect.effectiveState().run)
        assertNull(onlineDirect.reloadForSend())
    }

    @Test fun copiedCredentialsLeaveOnlineOffAfterKeyLossOrDestinationChange() {
        // Online on at the same destination with its key missing: copying Instructions' credentials
        // saves them but leaves online off until the person turns it on.
        val cleanup = cleanup(TestKeyStore())
        val onlineStore = TestKeyStore()
        val online = online(onlineStore)
        online.enabled = true
        onlineStore.deleteFile()
        online.refreshStateNow()
        assertEquals(ProviderRun.KeyUnavailable, online.effectiveState().run)
        val (url, key) = cleanup.addressAndKeyForCopy()!!
        online.onBaseUrlEdited(url)
        online.saveKey(key, CleanupUrls.bindingOf(url))
        assertFalse(online.enabled)
        assertEquals(ProviderRun.Off, online.effectiveState().run)
        assertNull(online.reloadForSend())

        // Online on with a working key at destination A; copying credentials for B turns it off.
        val otherCleanup = cleanup(TestKeyStore())
        otherCleanup.baseUrl = "https://other.example.com/v1"
        otherCleanup.saveKey("sk-b", CleanupUrls.bindingOf("https://other.example.com/v1"))
        val online2Store = TestKeyStore()
        val online2 = online(online2Store)
        online2.enabled = true
        online2.refreshStateNow()
        assertTrue(online2.effectiveState().on)
        val (urlB, keyB) = otherCleanup.addressAndKeyForCopy()!!
        online2.onBaseUrlEdited(urlB)
        online2.saveKey(keyB, CleanupUrls.bindingOf(urlB))
        assertFalse(online2.enabled)
        assertNull(online2.reloadForSend())
    }

    @Test fun automaticSendsRequireStoredConsentMatchingHostAndPortForBothServices() {
        val cleanup = cleanup(TestKeyStore())
        cleanup.enabled = true
        cleanup.refreshStateNow()
        cleanup.privacyAckHost = ""
        cleanup.refreshStateNow()
        assertEquals(ProviderRun.Off, cleanup.effectiveState().run)
        assertFalse(cleanup.settingsUsableForSendGate())
        assertNull(cleanup.reloadForSend())

        // Automatic clean-up attempt before confirmation sends nothing.
        val calls = AtomicInteger()
        val coordinator = CleanupCoordinator(object : CleanupTransport {
            override fun exchange(url: String, apiKey: String, body: ByteArray, call: CleanupCall,
                                  deadlineNanos: Long): RawResponse {
                calls.incrementAndGet()
                throw IOException("must not send before consent")
            }
        }, poster = { it.run() })
        val latch = CountDownLatch(1)
        val delivered = java.util.concurrent.CopyOnWriteArrayList<Triple<String, Boolean, CleanupFailure?>>()
        try {
            coordinator.submit("original spoken text", cleanup.revision(), { cleanup.reloadForSend() },
                { cleanup.revision() }, eligibleNow = { true }) { text, cleaned, reason ->
                delivered += Triple(text, cleaned, reason)
                latch.countDown()
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertEquals(0, calls.get())
            assertEquals(listOf(Triple("original spoken text", false, CleanupFailure.Ineligible)), delivered.toList())
        } finally { coordinator.close() }

        // Consent for another port on the same host does not count.
        cleanup.privacyAckHost = "api.example.com:8443"
        assertFalse(cleanup.effectiveState().on)
        assertNull(cleanup.reloadForSend())

        val online = online(TestKeyStore())
        online.enabled = true
        online.refreshStateNow()
        online.privacyAckHost = ""
        online.refreshStateNow()
        assertEquals(ProviderRun.Off, online.effectiveState().run)
        assertFalse(online.settingsUsableForSendGate())
        assertNull(online.reloadForSend())
        online.privacyAckHost = "api.example.com:8443"
        assertEquals(ProviderRun.Off, online.effectiveState().run)
        assertNull(online.reloadForSend())
        // Matching consent lets both send again.
        cleanup.privacyAckHost = "api.example.com"
        online.privacyAckHost = "api.example.com"
        assertTrue(cleanup.effectiveState().on)
        assertTrue(online.effectiveState().on)
        assertNotNull(cleanup.reloadForSend())
        assertNotNull(online.reloadForSend())
    }

    @Test fun temporaryKeyStoreFailureNeverSendsForBothServices() {
        val cleanupStore = TestKeyStore()
        val cleanup = cleanup(cleanupStore)
        cleanup.enabled = true
        cleanup.refreshStateNow()
        assertTrue(cleanup.cachedState().on)
        cleanupStore.throwing = true
        // The cached On cannot pass a fresh send gate or reload while Keystore fails.
        assertNull(cleanup.reloadForSend())
        assertFalse(cleanup.settingsUsableForSendGate())
        assertFalse(cleanup.cachedState().on)
        assertEquals(ProviderRun.Paused, cleanup.effectiveState().run)
        cleanupStore.throwing = false
        assertNotNull(cleanup.reloadForSend())

        val onlineStore = TestKeyStore()
        val online = online(onlineStore)
        online.enabled = true
        online.refreshStateNow()
        assertTrue(online.cachedState().on)
        onlineStore.throwing = true
        assertNull(online.reloadForSend())
        assertFalse(online.settingsUsableForSendGate())
        assertFalse(online.cachedState().on)
        assertEquals(ProviderRun.Paused, online.effectiveState().run)
        onlineStore.throwing = false
        assertNotNull(online.reloadForSend())
    }

    @Test fun validUpgradeConsentWithWorkingKeyStaysOnForBothServices() {
        // Legacy stored consent names only the host; it counts for the default HTTPS port.
        val cleanup = cleanup(TestKeyStore())
        assertEquals("api.example.com", cleanup.privacyAckHost)
        cleanup.enabled = true
        cleanup.refreshStateNow()
        assertTrue(cleanup.effectiveState().on)
        assertTrue(cleanup.cachedState().on)
        assertTrue(cleanup.settingsUsableForSendGate())
        assertNotNull(cleanup.reloadForSend())
        // A non-default port still needs its own consent.
        cleanup.baseUrl = "https://api.example.com:8443/v1"
        cleanup.saveKey("sk-cleanup", CleanupUrls.bindingOf("https://api.example.com:8443/v1"))
        cleanup.enabled = true
        cleanup.refreshStateNow()
        assertEquals(ProviderRun.Off, cleanup.effectiveState().run)
        assertNull(cleanup.reloadForSend())
        cleanup.privacyAckHost = "api.example.com:8443"
        assertTrue(cleanup.effectiveState().on)
        assertNotNull(cleanup.reloadForSend())

        val online = online(TestKeyStore())
        assertEquals("api.example.com", online.privacyAckHost)
        online.enabled = true
        online.refreshStateNow()
        assertTrue(online.effectiveState().on)
        assertTrue(online.cachedState().on)
        assertNotNull(online.reloadForSend())
        online.baseUrl = "https://api.example.com:8443/v1"
        online.saveKey("sk-online", CleanupUrls.bindingOf("https://api.example.com:8443/v1"))
        online.enabled = true
        online.refreshStateNow()
        assertEquals(ProviderRun.Off, online.effectiveState().run)
        assertNull(online.reloadForSend())
        online.privacyAckHost = "api.example.com:8443"
        assertTrue(online.effectiveState().on)
        assertNotNull(online.reloadForSend())
    }

    @Test fun keyRevisionChangesWhenTheSavedKeyChangesForBothServices() {
        val cleanup = cleanup(TestKeyStore())
        val cleanupStart = cleanup.keyRevision()
        cleanup.saveKey("sk-two", CleanupUrls.bindingOf("https://api.example.com/v1"))
        assertTrue(cleanup.keyRevision() > cleanupStart)
        val beforeClear = cleanup.keyRevision()
        cleanup.clearKey()
        assertTrue(cleanup.keyRevision() > beforeClear)
        val beforeEdit = cleanup.keyRevision()
        cleanup.saveKey("sk-three", CleanupUrls.bindingOf("https://api.example.com/v1"))
        cleanup.onBaseUrlEdited("https://other.example.com/v1")
        assertTrue(cleanup.keyRevision() > beforeEdit)

        val online = online(TestKeyStore())
        val onlineStart = online.keyRevision()
        online.saveKey("sk-two", CleanupUrls.bindingOf("https://api.example.com/v1"))
        assertTrue(online.keyRevision() > onlineStart)
        val onlineClear = online.keyRevision()
        online.clearKey()
        assertTrue(online.keyRevision() > onlineClear)
        val onlineEdit = online.keyRevision()
        online.saveKey("sk-three", CleanupUrls.bindingOf("https://api.example.com/v1"))
        online.onBaseUrlEdited("https://other.example.com/v1")
        assertTrue(online.keyRevision() > onlineEdit)
    }

    @Test fun failedPresenceCheckNeverBindsOldKeyToNewAddressForBothServices() {
        val cleanupPrefs = MemoryPrefs()
        val cleanupStore = TestKeyStore()
        val cleanup = AiCleanupSettings(cleanupPrefs, cleanupStore)
        cleanup.baseUrl = "https://api.example.com/v1"
        cleanup.model = "test-model"
        assertTrue(cleanup.saveKey("sk-cleanup", CleanupUrls.bindingOf("https://api.example.com/v1")))
        cleanup.privacyAckHost = "api.example.com"
        cleanup.enabled = true
        cleanup.refreshStateNow()
        cleanupStore.clearFails = true
        cleanupStore.throwing = true
        cleanup.onBaseUrlEdited("https://other.example.com/v1")
        cleanupStore.throwing = false
        assertFalse(cleanup.enabled)
        assertTrue(cleanupStore.fileExists)
        assertEquals("", cleanupPrefs.getString("keyBinding", ""))
        assertNull(cleanup.savedKeyFor("https://other.example.com/v1"))
        assertNull(cleanup.savedKeyFor("https://api.example.com/v1"))
        assertNull(cleanup.addressAndKeyForCopy())
        cleanup.privacyAckHost = "other.example.com"
        cleanup.enabled = true
        cleanup.refreshStateNow()
        assertFalse(cleanup.effectiveState().on)
        assertNull(cleanup.reloadForSend())
        cleanup.onBaseUrlEdited("https://api.example.com/v1")
        assertNull(cleanup.savedKeyFor("https://api.example.com/v1"))
        assertEquals("", cleanupPrefs.getString("keyBinding", ""))

        val onlinePrefs = MemoryPrefs()
        val onlineStore = TestKeyStore()
        val online = OnlineDictationSettings(onlinePrefs, onlineStore)
        online.baseUrl = "https://api.example.com/v1"
        online.model = "test-model"
        assertTrue(online.saveKey("sk-online", CleanupUrls.bindingOf("https://api.example.com/v1")))
        online.privacyAckHost = "api.example.com"
        online.enabled = true
        online.refreshStateNow()
        onlineStore.clearFails = true
        onlineStore.throwing = true
        online.onBaseUrlEdited("https://other.example.com/v1")
        onlineStore.throwing = false
        assertFalse(online.enabled)
        assertTrue(onlineStore.fileExists)
        assertEquals("", onlinePrefs.getString("keyBinding", ""))
        assertNull(online.savedKeyFor("https://other.example.com/v1"))
        assertNull(online.savedKeyFor("https://api.example.com/v1"))
        online.privacyAckHost = "other.example.com"
        online.enabled = true
        online.refreshStateNow()
        assertFalse(online.effectiveState().on)
        assertNull(online.reloadForSend())
        online.onBaseUrlEdited("https://api.example.com/v1")
        assertNull(online.savedKeyFor("https://api.example.com/v1"))
        assertEquals("", onlinePrefs.getString("keyBinding", ""))
    }

    @Test fun failedDeletionLeavesOldKeyUnavailableEverywhereAndRecoveryNeedsExplicitSaveForBothServices() {
        for (instructions in listOf(true, false)) {
            val prefs = MemoryPrefs()
            val store = TestKeyStore()
            val cleanup = if (instructions) AiCleanupSettings(prefs, store) else null
            val online = if (!instructions) OnlineDictationSettings(prefs, store) else null
            fun save(key: String, binding: String?) = if (instructions) cleanup!!.saveKey(key, binding) else online!!.saveKey(key, binding)
            fun savedKeyFor(url: String) = if (instructions) cleanup!!.savedKeyFor(url) else online!!.savedKeyFor(url)
            fun canCopy() = cleanup?.addressAndKeyForCopy()
            fun setUrl(url: String) { if (instructions) cleanup!!.onBaseUrlEdited(url) else online!!.onBaseUrlEdited(url) }
            fun setAck(host: String) { if (instructions) cleanup!!.privacyAckHost = host else online!!.privacyAckHost = host }
            fun setEnabled(on: Boolean) { if (instructions) cleanup!!.enabled = on else online!!.enabled = on }
            fun enabled() = if (instructions) cleanup!!.enabled else online!!.enabled
            fun refresh() { if (instructions) cleanup!!.refreshStateNow() else online!!.refreshStateNow() }
            fun state() = if (instructions) cleanup!!.effectiveState() else online!!.effectiveState()
            fun gate() = if (instructions) cleanup!!.settingsUsableForSendGate() else online!!.settingsUsableForSendGate()
            fun reload(expected: String? = null): String? = if (instructions) cleanup!!.reloadForSend(expected)?.apiKey
                else online!!.reloadForSend(expected)?.apiKey
            fun enable() { if (instructions) cleanup!!.enabled = true else online!!.enabled = true }
            fun clearKey() = if (instructions) cleanup!!.clearKey() else online!!.clearKey()

            if (instructions) { cleanup!!.baseUrl = "https://a.example.com/v1"; cleanup.model = "m" }
            else { online!!.baseUrl = "https://a.example.com/v1"; online.model = "m" }
            assertTrue(save("sk-a", CleanupUrls.bindingOf("https://a.example.com/v1")))
            setAck("a.example.com")
            enable()
            refresh()
            assertTrue(state().on)
            assertEquals("sk-a", savedKeyFor("https://a.example.com/v1"))

            // Failed deletion while changing A -> B: binding was cleared before deletion; key stays on disk.
            store.clearFails = true
            setUrl("https://b.example.com/v1")
            assertFalse(enabled())
            assertTrue(store.fileExists)
            assertEquals("", prefs.getString("keyBinding", ""))
            assertTrue("failed deletion during an address change is pending",
                prefs.getBoolean("keyDeletePending", false))
            // Test and Copy for B (and for A) return nothing; re-enable stays off/unusable.
            assertNull(savedKeyFor("https://b.example.com/v1"))
            assertNull(savedKeyFor("https://a.example.com/v1"))
            assertNull(canCopy())
            setAck("b.example.com")
            enable()
            refresh()
            assertFalse(state().on)
            assertNull(reload())
            // Changing B back to A does not restore the old key or a binding.
            setUrl("https://a.example.com/v1")
            assertFalse(enabled())
            assertNull(savedKeyFor("https://a.example.com/v1"))
            assertEquals("", prefs.getString("keyBinding", ""))
            assertNull(canCopy())
            // clear() reports failure while deletion still fails, and the key remains unbound.
            assertFalse(clearKey())
            assertTrue(store.fileExists)
            assertFalse(enabled())
            // Recovery: clear succeeds and reports it; only a fresh explicit save binds a key.
            store.clearFails = false
            assertTrue(clearKey())
            assertFalse(store.fileExists)
            assertFalse(prefs.getBoolean("keyDeletePending", false))
            assertTrue(save("sk-a2", CleanupUrls.bindingOf("https://a.example.com/v1")))
            assertEquals("a.example.com:443", prefs.getString("keyBinding", ""))
            assertFalse(enabled())
            assertNull(savedKeyFor("https://b.example.com/v1"))
            assertEquals("sk-a2", savedKeyFor("https://a.example.com/v1"))
            setAck("a.example.com")
            enable()
            refresh()
            assertTrue(state().on)
            assertTrue(gate())
            assertEquals("sk-a2", reload(CleanupUrls.bindingOf("https://a.example.com/v1")))
        }
    }

    @Test fun strongBindingAndLegacyUpgradeWorkForBothServices() {
        // A key bound to A cannot be loaded for B even if the stored binding were changed.
        // Legacy keys without an authenticated destination are unusable until explicitly saved again.
        val cleanupPrefs = MemoryPrefs()
        val cleanupStore = TestKeyStore()
        val cleanup = AiCleanupSettings(cleanupPrefs, cleanupStore)
        cleanup.baseUrl = "https://a.example.com/v1"
        cleanup.model = "m"
        assertTrue(cleanup.saveKey("sk-a", CleanupUrls.bindingOf("https://a.example.com/v1")))
        cleanup.privacyAckHost = "a.example.com"
        cleanup.enabled = true
        cleanup.refreshStateNow()
        assertEquals("sk-a", cleanup.savedKeyFor("https://a.example.com/v1"))
        assertNull(cleanup.savedKeyFor("https://b.example.com/v1"))
        // Simulate an earlier-version key file: it must never be used or re-saved silently.
        cleanupStore.legacy = true
        val cleanupSaves = cleanupStore.saves
        assertNull("legacy key never serves Test or Copy", cleanup.savedKeyFor("https://a.example.com/v1"))
        assertNull(cleanup.reloadForSend())
        assertEquals("Enter your API key again to confirm this provider.",
            File("src/main/res/values/strings.xml").readText()
                .let { text -> Regex("<string name=\"provider_key_legacy_reconfirm\">(.*?)</string>").find(text)?.groupValues?.get(1) })
        cleanup.refreshStateNow()
        assertFalse("legacy key turns the stored switch off", cleanup.enabled)
        assertEquals(ProviderRun.ReconfirmKey, cleanup.cachedState().run)
        assertEquals(ProviderRun.ReconfirmKey, cleanup.effectiveState().run)
        assertFalse(cleanup.settingsUsableForSendGate())
        assertNull(cleanup.addressAndKeyForCopy())
        assertFalse(cleanup.canEnable())
        assertEquals("legacy key is never silently re-saved", cleanupSaves, cleanupStore.saves)
        // Explicit save replaces it and keeps the service off until turned on.
        assertTrue(cleanup.saveKey("sk-confirmed", CleanupUrls.bindingOf("https://a.example.com/v1")))
        assertEquals(cleanupSaves + 1, cleanupStore.saves)
        assertFalse(cleanup.enabled)
        cleanup.enabled = true
        assertEquals("sk-confirmed", cleanup.reloadForSend()?.apiKey)

        val onlinePrefs = MemoryPrefs()
        val onlineStore = TestKeyStore()
        val online = OnlineDictationSettings(onlinePrefs, onlineStore)
        online.baseUrl = "https://a.example.com/v1"
        online.model = "m"
        assertTrue(online.saveKey("sk-a", CleanupUrls.bindingOf("https://a.example.com/v1")))
        online.privacyAckHost = "a.example.com"
        online.enabled = true
        online.refreshStateNow()
        assertEquals("sk-a", online.savedKeyFor("https://a.example.com/v1"))
        assertNull(online.savedKeyFor("https://b.example.com/v1"))
        onlineStore.legacy = true
        val onlineSaves = onlineStore.saves
        assertNull("legacy key never serves Test or Copy", online.savedKeyFor("https://a.example.com/v1"))
        assertNull(online.reloadForSend())
        online.refreshStateNow()
        assertFalse("legacy key turns the stored switch off", online.enabled)
        assertEquals(ProviderRun.ReconfirmKey, online.cachedState().run)
        assertEquals(ProviderRun.ReconfirmKey, online.effectiveState().run)
        assertFalse(online.settingsUsableForSendGate())
        assertEquals("legacy key is never silently re-saved", onlineSaves, onlineStore.saves)
        assertTrue(online.saveKey("sk-confirmed", CleanupUrls.bindingOf("https://a.example.com/v1")))
        assertEquals(onlineSaves + 1, onlineStore.saves)
        assertFalse(online.enabled)
        online.enabled = true
        assertEquals("sk-confirmed", online.reloadForSend()?.apiKey)
    }

    @Test fun incompatibleDraftIsRefusedBeforeTestSaveAndEveryAddressReplacementIncludingCopy() {
        val draftB = PendingKey("sk-B", "b.example.com:443")
        assertEquals("different host clears B's draft", PendingKey() to true,
            ProviderDraft.readyForDestination(draftB, "https://a.example.com/v1"))
        assertEquals("different port clears B's draft", PendingKey() to true,
            ProviderDraft.readyForDestination(PendingKey("sk-B", "b.example.com:8443"), "https://b.example.com/v1"))
        assertEquals("same host and port keeps B's draft", draftB to false,
            ProviderDraft.readyForDestination(draftB, "https://b.example.com/v2"))
        // There is no path that keeps B's draft in the copy/test/save handlers for A.
        val page = source("ProviderSetupPage.kt")
        val copyBlock = page.substringAfter("fun copyFromCleanup()").substringBefore("Column {")
        assertTrue("Copy applies the draft-binding rule even when save fails",
            copyBlock.contains("ProviderDraft.readyForDestination(form.pendingKey, url)"))
        assertTrue("Copy checks the draft before replacing the address",
            copyBlock.indexOf("ProviderDraft.readyForDestination") < copyBlock.indexOf("form.baseUrl = url"))
        val testBlock = page.substringAfter("fun runTest()").substringBefore("fun copyFromCleanup()")
        assertTrue("Test checks the draft binding immediately before using the draft",
            testBlock.contains("ProviderDraft.readyForDestination(form.pendingKey, form.baseUrl)"))
        assertTrue("Test refusal precedes reading any draft key",
            testBlock.indexOf("ProviderDraft.readyForDestination") < testBlock.indexOf("form.keyDraft.trim()"))
        val saveBlock = page.substringAfter("Action(stringResource(R.string.ai_cleanup_key_save))")
            .substringBefore("effective.paused ->")
        assertTrue("Save checks the draft binding immediately before saving",
            saveBlock.contains("ProviderDraft.readyForDestination(form.pendingKey, form.baseUrl)"))
        assertTrue("Save refusal precedes saveKey",
            saveBlock.indexOf("ProviderDraft.readyForDestination") < saveBlock.indexOf("saveKey(form.keyDraft"))
        val effectBlock = page.substringAfter("LaunchedEffect(kind, revision, providerCacheVersion)")
            .substringBefore("val urlProblem")
        assertTrue("Stored-address replacements apply the draft rule first",
            effectBlock.contains("ProviderDraft.readyForDestination(form.pendingKey, storedUrl)"))
        assertTrue("Changing the address field applies the draft rule first",
            page.substringAfter("BasicTextField(value = form.baseUrl").substringBefore("textStyle = fieldStyle")
                .let { it.indexOf("ProviderDraft.readyForDestination") in 0 until it.indexOf("form.baseUrl = changed") })
    }

    @Test fun temporaryKeyStoreFailureIsPausedNotOffAndRefreshesPagesWithoutRevision() {
        val consent = source("ProviderConsent.kt")
        assertTrue("a distinct Paused state exists", consent.contains("Paused"))
        val strings = File("src/main/res/values/strings.xml").readText()
        assertTrue(strings.contains("Paused · API key unavailable"))
        assertTrue(strings.contains("Hex will try again when the key is available."))
        val cleanupPage = source("AiCleanupPage.kt")
        val onlinePage = source("OnlineDictationPage.kt")
        val setupPage = source("ProviderSetupPage.kt")
        for ((name, page) in listOf("AiCleanupPage" to cleanupPage, "OnlineDictationPage" to onlinePage,
            "ProviderSetupPage" to setupPage)) {
            assertTrue("$name reads the provider state cache version",
                page.contains("ProviderStateCache.changes.collectAsState()"))
        }
        assertTrue("cleanup detail page recomputes state on availability changes",
            cleanupPage.contains("remember(revision, providerCacheVersion)"))
        assertTrue("online detail page recomputes state on availability changes",
            onlinePage.contains("remember(revision, providerCacheVersion)"))
        assertTrue("provider page recomputes effective state on availability changes",
            setupPage.contains("remember(revision, providerCacheVersion)"))
        val settings = source("HexSettings.kt")
        assertTrue("Settings shows paused, not Off, for a temporary failure",
            settings.contains("paused -> stringResource(R.string.provider_paused_key_unavailable)"))
        for ((name, detailPage) in listOf("AiCleanupPage" to cleanupPage, "OnlineDictationPage" to onlinePage)) {
            assertTrue("$name keeps the switch operable while paused",
                detailPage.contains("mutableStateOf(state.on || state.paused)"))
            assertTrue("$name shows the paused state copy",
                detailPage.contains("R.string.provider_paused_key_unavailable"))
        }
        assertTrue("Provider page explains automatic retry",
            setupPage.substringAfter("effective.paused ->").contains("R.string.provider_key_will_retry"))
        val setupEffect = setupPage.substringAfter("LaunchedEffect(kind, revision, providerCacheVersion)")
            .substringBefore("val urlProblem")
        assertTrue("Provider page refreshes saved-key availability on cache change",
            setupEffect.contains("effective.keyUsable"))
    }

    @Test fun failedDeleteLeavesPersistentRetryStateAndKeyUnusableForBothServices() {
        val strings = File("src/main/res/values/strings.xml").readText()
        assertTrue("Retry action copy exists", strings.contains("provider_key_delete_retry"))
        val page = source("ProviderSetupPage.kt")
        assertTrue("Provider page reads the persisted pending-delete state", page.contains("keyDeletePending"))
        assertTrue("Provider page shows the Retry action", page.contains("R.string.provider_key_delete_retry"))
        assertTrue("retry explanation copy exists", strings.contains("provider_key_will_retry"))
        assertTrue("Provider page explains legacy reconfirmation",
            page.substringAfter("effective.reconfirmKey ->").contains("R.string.provider_key_legacy_reconfirm"))
        for (instructions in listOf(true, false)) {
            val prefs = MemoryPrefs()
            val store = TestKeyStore()
            val cleanup = if (instructions) AiCleanupSettings(prefs, store) else null
            val online = if (!instructions) OnlineDictationSettings(prefs, store) else null
            fun baseUrl(url: String) { if (instructions) cleanup!!.baseUrl = url else online!!.baseUrl = url }
            fun model(m: String) { if (instructions) cleanup!!.model = m else online!!.model = m }
            fun save(k: String, b: String?) = if (instructions) cleanup!!.saveKey(k, b) else online!!.saveKey(k, b)
            fun clear() = if (instructions) cleanup!!.clearKey() else online!!.clearKey()
            fun enabled() = if (instructions) cleanup!!.enabled else online!!.enabled
            fun ack(v: String) { if (instructions) cleanup!!.privacyAckHost = v else online!!.privacyAckHost = v }
            fun enabledSet(v: Boolean) { if (instructions) cleanup!!.enabled = v else online!!.enabled = v }
            baseUrl("https://api.example.com/v1"); model("m")
            assertTrue(save("sk-a", CleanupUrls.bindingOf("https://api.example.com/v1")))
            ack("api.example.com"); enabledSet(true)
            val binding = CleanupUrls.bindingOf("https://api.example.com/v1")
            store.clearFails = true
            assertFalse(clear())
            assertTrue("failed delete is persisted pending", prefs.getBoolean("keyDeletePending", false))
            assertTrue("settings expose pending delete", if (instructions) cleanup!!.keyDeletePending else online!!.keyDeletePending)
            assertFalse(enabled())
            assertEquals("", prefs.getString("keyBinding", ""))
            assertTrue("the stored file remains", store.fileExists)
            if (instructions) {
                assertNull(cleanup!!.savedKeyFor("https://api.example.com/v1"))
                assertNull(cleanup!!.reloadForSend())
                assertNull(cleanup!!.addressAndKeyForCopy())
                assertFalse(cleanup!!.canEnable())
                val reopened = AiCleanupSettings(prefs, store)
                assertTrue("pending delete survives reopening", reopened.keyDeletePending)
                store.clearFails = false
                assertTrue(reopened.clearKey())
                assertFalse(reopened.keyDeletePending)
            } else {
                assertNull(online!!.savedKeyFor("https://api.example.com/v1"))
                assertNull(online!!.reloadForSend())
                assertFalse(online!!.canEnable())
                val reopened = OnlineDictationSettings(prefs, store)
                assertTrue("pending delete survives reopening", reopened.keyDeletePending)
                store.clearFails = false
                assertTrue(reopened.clearKey())
                assertFalse(reopened.keyDeletePending)
            }
            assertFalse(store.fileExists)
            assertFalse(prefs.getBoolean("keyDeletePending", false))
            assertFalse(binding!!.isBlank())
        }
    }

    @Test fun saveFailureDoesNotThrowLeavesServiceOffNoBindingAndKeepsDraftWiring() {
        val failures = listOf<Pair<String, Throwable>>(
            "keystore" to RuntimeException("keystore unavailable"),
            "file write" to java.io.IOException("disk full"))
        for ((label, failure) in failures) {
            for (instructions in listOf(true, false)) {
                val prefs = MemoryPrefs()
                val store = TestKeyStore()
                val cleanup = if (instructions) AiCleanupSettings(prefs, store) else null
                val online = if (!instructions) OnlineDictationSettings(prefs, store) else null
                if (instructions) { cleanup!!.baseUrl = "https://api.example.com/v1"; cleanup.model = "m" }
                else { online!!.baseUrl = "https://api.example.com/v1"; online.model = "m" }
                val initial = if (instructions) cleanup!!.saveKey("sk-old", CleanupUrls.bindingOf("https://api.example.com/v1"))
                    else online!!.saveKey("sk-old", CleanupUrls.bindingOf("https://api.example.com/v1"))
                assertTrue("$label initial save", initial)
                if (instructions) { cleanup!!.privacyAckHost = "api.example.com"; cleanup.enabled = true; cleanup.refreshStateNow() }
                else { online!!.privacyAckHost = "api.example.com"; online.enabled = true; online.refreshStateNow() }
                store.saveFailure = failure
                val result = runCatching {
                    if (instructions) cleanup!!.saveKey("sk-new", CleanupUrls.bindingOf("https://api.example.com/v1"))
                    else online!!.saveKey("sk-new", CleanupUrls.bindingOf("https://api.example.com/v1"))
                }
                assertFalse("$label: save must not throw", result.isFailure)
                assertEquals("$label: save returns false", false, result.getOrNull())
                assertFalse("$label: service off", if (instructions) cleanup!!.enabled else online!!.enabled)
                assertEquals("$label: no half-saved binding", "", prefs.getString("keyBinding", ""))
                assertNull("$label: old key unbound", if (instructions) cleanup!!.savedKeyFor("https://api.example.com/v1")
                    else online!!.savedKeyFor("https://api.example.com/v1"))
                assertNull("$label: old key not usable", if (instructions) cleanup!!.reloadForSend()?.apiKey
                    else online!!.reloadForSend()?.apiKey)
                // Recovery: the old key is still on disk but unbound; a successful explicit save binds.
                store.saveFailure = null
                val retry = if (instructions) cleanup!!.saveKey("sk-new", CleanupUrls.bindingOf("https://api.example.com/v1"))
                    else online!!.saveKey("sk-new", CleanupUrls.bindingOf("https://api.example.com/v1"))
                assertTrue("$label: retry succeeds", retry)
                assertEquals("api.example.com:443", prefs.getString("keyBinding", ""))
                assertFalse("$label: still off until turned on", if (instructions) cleanup!!.enabled else online!!.enabled)
                if (instructions) {
                    cleanup!!.enabled = true; cleanup.refreshStateNow()
                    assertTrue(cleanup.effectiveState().on)
                    assertEquals("sk-new", cleanup.reloadForSend()?.apiKey)
                } else {
                    online!!.enabled = true; online.refreshStateNow()
                    assertTrue(online.effectiveState().on)
                    assertEquals("sk-new", online.reloadForSend()?.apiKey)
                }
            }
        }
        val page = source("ProviderSetupPage.kt")
        assertTrue(page.contains("R.string.provider_key_save_failed"))
        val saveBranch = page.substringAfter("val saved = saveKey(form.keyDraft, binding)")
        val saveSuccess = saveBranch.substringBefore("// Keep the draft;")
        val saveFailure = saveBranch.substringAfter("// Keep the draft;").substringBefore("} else {")
        assertTrue(saveSuccess.contains("form.pendingKey = PendingKey()"))
        assertFalse("save failure keeps the draft", saveFailure.contains("form.pendingKey"))
        assertTrue(saveFailure.contains("R.string.provider_key_save_failed"))
        val copyBlock = page.substringAfter("fun copyFromCleanup()").substringBefore("Column {")
        val copySaved = copyBlock.substringAfter("val saved = onlineSettings.saveKey(key, CleanupUrls.bindingOf(url))")
        assertTrue("Copy applies the draft-binding rule before replacing the address",
            copyBlock.substringBefore("form.baseUrl = url")
                .contains("ProviderDraft.readyForDestination(form.pendingKey, url)"))
        assertTrue("Copy success clears the compatible/remaining draft",
            copyBlock.substringAfter("if (saved)").substringBefore("} else {").contains("form.pendingKey = PendingKey()"))
        assertTrue("Copy failure reports the save failure",
            copySaved.contains("R.string.provider_key_save_failed"))
        assertTrue(File("src/main/res/values/strings.xml").readText()
            .contains("<string name=\"provider_key_save_failed\">Couldn\\'t save the API key. Try again.</string>"))
    }

    @Test fun damagedKeySnapshotsResolveWithBothSwitchesOn() {
        val cleanupStore = TestKeyStore()
        val cleanup = cleanup(cleanupStore)
        cleanup.enabled = true
        cleanup.refreshStateNow()
        val onlineStore = TestKeyStore()
        val online = online(onlineStore)
        online.enabled = true
        online.refreshStateNow()
        assertTrue(cleanup.cachedState().on && online.cachedState().on)
        cleanupStore.damage()
        onlineStore.damage()
        cleanup.refreshStateNow()
        online.refreshStateNow()
        assertEquals(ProviderRun.KeyUnavailable, cleanup.cachedState().run)
        assertEquals(ProviderRun.KeyUnavailable, online.cachedState().run)
        assertFalse("damaged key turns the stored switch off", cleanup.enabled)
        assertFalse("damaged key turns the stored switch off", online.enabled)
        assertTrue("an invalid read never deletes the key file", cleanupStore.fileExists && onlineStore.fileExists)
        assertEquals(ly.anoma.hex.PrivacyLine.BothOff,
            ly.anoma.hex.privacyLineStateFor(online.cachedState(), true, cleanup.cachedState(), true))
    }

    @Test fun missingKeyAfterRestartTurnsStoredSwitchOffAndNamesNoDestinationForBothServices() {
        for (instructions in listOf(true, false)) {
            val label = if (instructions) "Instructions" else "Online dictation"
            val store = TestKeyStore()
            val cleanupSettings = if (instructions) cleanup(store) else null
            val onlineSettings = if (instructions) null else online(store)

            fun enabled() = if (instructions) cleanupSettings!!.enabled else onlineSettings!!.enabled
            fun setEnabled(on: Boolean) { if (instructions) cleanupSettings!!.enabled = on else onlineSettings!!.enabled = on }
            fun refresh() { if (instructions) cleanupSettings!!.refreshStateNow() else onlineSettings!!.refreshStateNow() }
            fun effective() = if (instructions) cleanupSettings!!.effectiveState() else onlineSettings!!.effectiveState()
            fun cached() = if (instructions) cleanupSettings!!.cachedState() else onlineSettings!!.cachedState()
            fun usableGate() = if (instructions) cleanupSettings!!.settingsUsableForSendGate() else onlineSettings!!.settingsUsableForSendGate()
            fun reload() = if (instructions) cleanupSettings!!.reloadForSend() else onlineSettings!!.reloadForSend()

            setEnabled(true)
            refresh()
            assertTrue("$label: key works first", effective().on)

            // Key loss and an app restart (the in-memory resolution cache is empty).
            store.deleteFile()
            ProviderStateCache.clear()
            assertTrue("$label: stored switch starts on", enabled())

            // Provider-page resolution (effectiveState) turns the stored switch off at once.
            val resolved = effective()
            assertFalse("$label: resolved missing key turns the stored switch off", enabled())
            assertFalse("$label: effective state is off", resolved.on)
            assertFalse("$label: cached state is not on", cached().on)
            assertFalse("$label: send gate is closed", usableGate())
            assertNull("$label: no send config", reload())

            // Home names no destination; the resolved state reads as off, never the old host.
            val off = ProviderEffective(ProviderRun.Off, null, null, false)
            val line = ly.anoma.hex.privacyLineStateFor(cached(), enabled(), off, false)
            assertEquals("$label: Home makes no remote claim", ly.anoma.hex.PrivacyLine.BothOff, line)
            assertFalse("$label: Home names no destination", line.toString().contains("api.example.com"))

            // Settings side: the cached state is resolved (not Unresolved) and not On.
            assertFalse("$label: settings row not on", cached().run == ProviderRun.On)
            assertFalse("$label: settings row not unresolved",
                cached().run == ProviderRun.Unresolved && enabled())

            // A second refresh after the switch is off stays off, with no destination claim.
            refresh()
            assertFalse("$label: stays off after resolution", enabled())
            assertEquals("$label: resolved cache stays key-unavailable", ProviderRun.KeyUnavailable, cached().run)
            assertFalse("$label: stays off in Settings", cached().on)
            assertFalse("$label: stays off at Home", ly.anoma.hex.privacyLineStateFor(cached(), enabled(), off, false).sends())
        }

        // Cache-refresh path after restart: a missing key turns the stored switch off and resolves.
        for (instructions in listOf(true, false)) {
            val store = TestKeyStore()
            val cleanupSettings = if (instructions) cleanup(store) else null
            val onlineSettings = if (instructions) null else online(store)
            if (instructions) cleanupSettings!!.enabled = true else onlineSettings!!.enabled = true
            if (instructions) cleanupSettings!!.refreshStateNow() else onlineSettings!!.refreshStateNow()
            store.deleteFile()
            ProviderStateCache.clear()
            if (instructions) cleanupSettings!!.refreshStateNow() else onlineSettings!!.refreshStateNow()
            val isOn = if (instructions) cleanupSettings!!.enabled else onlineSettings!!.enabled
            val state = if (instructions) cleanupSettings!!.cachedState() else onlineSettings!!.cachedState()
            assertFalse((if (instructions) "Instructions" else "Online dictation") +
                ": refresh resolution turns the stored switch off", isOn)
            assertFalse(state.on)
            assertEquals(ProviderRun.KeyUnavailable, state.run)
            assertFalse(state.run == ProviderRun.Unresolved)
        }
    }

    @Test fun temporaryKeyStoreFailureKeepsStoredSwitchOnWithoutSendingOrNamingHost() {
        for (instructions in listOf(true, false)) {
            val label = if (instructions) "Instructions" else "Online dictation"
            val store = TestKeyStore()
            val cleanupSettings = if (instructions) cleanup(store) else null
            val onlineSettings = if (instructions) null else online(store)
            if (instructions) cleanupSettings!!.enabled = true else onlineSettings!!.enabled = true
            if (instructions) cleanupSettings!!.refreshStateNow() else onlineSettings!!.refreshStateNow()
            assertTrue(label + ": on before failure",
                if (instructions) cleanupSettings!!.effectiveState().on else onlineSettings!!.effectiveState().on)

            store.throwing = true
            val cacheBefore = ProviderStateCache.changes.value
            if (instructions) cleanupSettings!!.refreshStateNow() else onlineSettings!!.refreshStateNow()
            assertTrue("$label: availability refresh publishes without a preference revision",
                ProviderStateCache.changes.value > cacheBefore)
            val isOn = if (instructions) cleanupSettings!!.enabled else onlineSettings!!.enabled
            val state = if (instructions) cleanupSettings!!.cachedState() else onlineSettings!!.cachedState()
            val effective = if (instructions) cleanupSettings!!.effectiveState() else onlineSettings!!.effectiveState()
            assertTrue("$label: temporary Keystore failure never turns the stored switch off", isOn)
            assertEquals("$label: temporary state is Paused, not Off", ProviderRun.Paused, state.run)
            assertEquals("$label: effective state is Paused", ProviderRun.Paused, effective.run)
            assertFalse("$label: cached state is off", state.on)
            assertFalse("$label: send gate stays closed", if (instructions) cleanupSettings!!.settingsUsableForSendGate()
                else onlineSettings!!.settingsUsableForSendGate())
            assertNull("$label: never sends", if (instructions) cleanupSettings!!.reloadForSend()
                else onlineSettings!!.reloadForSend())
            val off = ProviderEffective(ProviderRun.Off, null, null, false)
            val line = ly.anoma.hex.privacyLineStateFor(state, isOn, off, false)
            assertEquals("$label: Home shows paused, not a local or sending claim",
                ly.anoma.hex.PrivacyLine.Paused, line)
            assertFalse("$label: Home names no destination during failure", line.toString().contains("api.example.com"))
            assertFalse("$label: Home makes no remote claim during failure", line.sends())

            // Temporary failure clears: the stored switch and the same key resume without re-entering it.
            store.throwing = false
            if (instructions) cleanupSettings!!.refreshStateNow() else onlineSettings!!.refreshStateNow()
            assertTrue("$label: switch still stored on", if (instructions) cleanupSettings!!.enabled else onlineSettings!!.enabled)
            assertTrue("$label: recovers on", if (instructions) cleanupSettings!!.cachedState().on else onlineSettings!!.cachedState().on)
            val recovered = if (instructions) cleanupSettings!!.reloadForSend()?.apiKey else onlineSettings!!.reloadForSend()?.apiKey
            assertEquals("$label: same key recovers without re-entry",
                if (instructions) "sk-cleanup" else "sk-online", recovered)
        }
    }

    @Test fun pausedRecordingStartRequestsAsyncRefreshForLaterRecordingsInSameField() {
        val keyboard = source("HexKeyboard.kt")
        val start = keyboard.substringAfter("private fun startedOptions")
            .substringBefore("private fun onlineEligibleNow")
        assertTrue("paused online start requests refresh for later recordings",
            start.contains("if (onlineState.paused) onlineDictationSettings.requestStateRefresh()"))
        assertTrue("paused cleanup start requests refresh for later recordings",
            start.contains("if (cleanupState.paused) aiCleanupSettings.requestStateRefresh()"))
    }

    @Test fun twoConsecutiveRecordingsInSameFieldRecoverBetweenThemAfterPausedStart() {
        val onlineStore = TestKeyStore()
        val cleanupStore = TestKeyStore()
        val online = online(onlineStore)
        val cleanup = cleanup(cleanupStore)
        online.enabled = true; cleanup.enabled = true
        online.refreshStateNow(); cleanup.refreshStateNow()
        assertTrue(online.cachedState().on && cleanup.cachedState().on)

        onlineStore.throwing = true; cleanupStore.throwing = true
        online.refreshStateNow(); cleanup.refreshStateNow()
        val firstOnline = online.cachedState()
        val firstCleanup = cleanup.cachedState()
        assertTrue(firstOnline.paused && firstCleanup.paused)
        // Recovery happens after the first recording started, but before any refresh resolves it.
        onlineStore.throwing = false; cleanupStore.throwing = false

        val options = ly.anoma.hex.speech.SpeechOptions(
            style = ly.anoma.hex.speech.Style.Polished,
            spoken = ly.anoma.hex.speech.DictationLanguage.Vietnamese,
            clean = false, translate = false, model = ly.anoma.hex.speech.SpeechId.Nano,
            onlineDictation = null, aiCleanup = null)
        val first = ly.anoma.hex.keyboard.captureProviderStart(
            options, firstOnline, firstCleanup, onlineEligible = true, cleanupEligible = true,
            onlineRevision = online.revision(), cleanupRevision = cleanup.revision())
        assertNull(first.onlineSnapshot)
        assertNull(first.cleanupSnapshot)
        assertEquals(ly.anoma.hex.keyboard.DictationRoute(null, null, null, null), first.route)
        assertEquals(ly.anoma.hex.keyboard.DictationRouteDisclosure.Phone, first.route.disclosure())
        assertTrue("first paused start asks to refresh online for later recordings", first.refreshOnline)
        assertTrue("first paused start asks to refresh cleanup for later recordings", first.refreshCleanup)

        // The production start path requests these asynchronously when a cached state is Paused.
        if (firstOnline.paused) online.requestStateRefresh()
        if (firstCleanup.paused) cleanup.requestStateRefresh()
        val deadline = System.currentTimeMillis() + 3_000
        while ((!online.cachedState().on || !cleanup.cachedState().on) &&
            System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertTrue("the paused start's async refresh resolves the recovered online state",
            online.cachedState().on)
        assertTrue("the paused start's async refresh resolves the recovered cleanup state",
            cleanup.cachedState().on)
        assertEquals("the first recording keeps its captured route",
            ly.anoma.hex.keyboard.DictationRouteDisclosure.Phone, first.route.disclosure())

        val secondOnline = online.cachedState()
        val secondCleanup = cleanup.cachedState()
        val second = ly.anoma.hex.keyboard.captureProviderStart(
            options, secondOnline, secondCleanup, onlineEligible = true, cleanupEligible = true,
            onlineRevision = online.revision(), cleanupRevision = cleanup.revision())
        assertFalse(second.refreshOnline || second.refreshCleanup)
        assertNotNull(second.onlineSnapshot)
        assertNotNull(second.cleanupSnapshot)
        assertEquals("api.example.com", second.route.recordingHost)
        assertEquals("api.example.com", second.route.textHost)
        assertEquals("api.example.com:443", second.route.recordingBinding)
        assertEquals("api.example.com:443", second.route.textBinding)
        assertTrue(second.route.recordingStillAllowed(secondOnline.binding))
        assertTrue(second.route.textStillAllowed(secondCleanup.binding))
    }

    @Test fun unusableSavedKeyFileOffersDeleteInProviderReplacementField() {
        val page = source("ProviderSetupPage.kt")
        assertTrue("Provider page checks for an unusable file on disk", page.contains("hasKeyFileOnDisk"))
        assertTrue("Provider page offers Delete saved key beside replacement field",
            page.contains("Action(stringResource(R.string.provider_key_delete_saved)) { retryDelete() }"))
        assertTrue("Delete saved key sits in the replacement field branch",
            page.substringAfter("} else {\n                    // Masked, password semantics")
                .contains("R.string.provider_key_delete_saved"))
        assertTrue(File("src/main/res/values/strings.xml").readText().contains("Delete saved key"))
    }

    @Test fun unusableFileOnDiskIsDetectedAndDeletesThroughRetryFlowForBothServices() {
        for (instructions in listOf(true, false)) {
            val label = if (instructions) "Instructions" else "Online dictation"
            val prefs = MemoryPrefs()
            val store = TestKeyStore()
            val cleanup = if (instructions) AiCleanupSettings(prefs, store) else null
            val online = if (!instructions) OnlineDictationSettings(prefs, store) else null
            fun baseUrl(url: String) { if (instructions) cleanup!!.baseUrl = url else online!!.baseUrl = url }
            fun model(m: String) { if (instructions) cleanup!!.model = m else online!!.model = m }
            fun save(key: String, binding: String) = if (instructions) cleanup!!.saveKey(key, binding) else online!!.saveKey(key, binding)
            fun ack(host: String) { if (instructions) cleanup!!.privacyAckHost = host else online!!.privacyAckHost = host }
            fun setEnabled(on: Boolean) { if (instructions) cleanup!!.enabled = on else online!!.enabled = on }
            fun enabled() = if (instructions) cleanup!!.enabled else online!!.enabled
            fun refresh() { if (instructions) cleanup!!.refreshStateNow() else online!!.refreshStateNow() }
            fun effective() = if (instructions) cleanup!!.effectiveState() else online!!.effectiveState()
            fun clear() = if (instructions) cleanup!!.clearKey() else online!!.clearKey()
            fun pending() = if (instructions) cleanup!!.keyDeletePending else online!!.keyDeletePending
            fun onDisk() = if (instructions) cleanup!!.hasKeyFileOnDisk() else online!!.hasKeyFileOnDisk()

            val url = "https://api.example.com/v1"
            baseUrl(url); model("m")
            val binding = CleanupUrls.bindingOf(url)!!
            assertTrue(save("sk-a", binding))
            ack("api.example.com"); setEnabled(true); refresh()
            assertTrue("$label: saved file is on disk", onDisk())

            // Missing file: key unavailable but no Delete saved key file to offer.
            store.deleteFile(); refresh()
            assertEquals("$label: missing key state", ProviderRun.KeyUnavailable, effective().run)
            assertFalse("$label: missing file is not on disk", onDisk())

            // Invalid file: stays on disk and is deletable through the failure/Retry flow.
            assertTrue(save("sk-b", binding))
            ack("api.example.com"); setEnabled(true); refresh()
            store.damage(); refresh()
            assertEquals("$label: invalid state", ProviderRun.KeyUnavailable, effective().run)
            assertTrue("$label: invalid file is still on disk", onDisk())
            assertFalse("$label: invalid key turns switch off", enabled())
            store.clearFails = true
            assertFalse("$label: first delete fails", clear())
            assertTrue("$label: failure is pending", pending())
            assertTrue("$label: invalid file remains pending deletion", onDisk())
            store.clearFails = false
            assertTrue("$label: Retry clears", clear())
            assertFalse("$label: pending clears after success", pending())
            assertFalse("$label: invalid file is gone", onDisk())

            // Legacy file: stays on disk, shows reconfirm state and offers Delete saved key.
            assertTrue(save("sk-c", binding))
            ack("api.example.com"); setEnabled(true); refresh()
            store.legacy = true; refresh()
            assertEquals("$label: legacy reconfirm state", ProviderRun.ReconfirmKey, effective().run)
            assertTrue("$label: legacy file is still on disk", onDisk())
            assertFalse("$label: legacy key turns switch off", enabled())
            assertTrue("$label: legacy delete succeeds", clear())
            assertFalse("$label: legacy file is gone", onDisk())
        }
    }

    @Test fun keyboardStartAttachesOnlyNamedRoutesAndSendsWithTheirBinding() {
        val keyboard = source("HexKeyboard.kt")
        val start = keyboard.substringAfter("private fun startedOptions")
            .substringBefore("private fun onlineEligibleNow")
        assertTrue(start.contains("captureProviderStart("))
        assertTrue(start.contains("recordingStartBinding = route.recordingBinding"))
        assertTrue(start.contains("textStartBinding = route.textBinding"))
        val send = keyboard.substringAfter("private fun commitSpeech")
            .substringBefore("private fun deliverCleaned")
        assertTrue(send.contains("snapshot.fieldEligible && startBinding != null"))
        assertTrue(send.contains("reloadForSend(startBinding)"))
        assertTrue(send.contains("routeValid = { CleanupUrls.bindingStillHolds(startBinding, aiCleanupSettings.currentBinding()) }"))
    }
}
