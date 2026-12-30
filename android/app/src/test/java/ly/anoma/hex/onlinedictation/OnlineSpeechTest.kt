package ly.anoma.hex.onlinedictation

import android.content.SharedPreferences
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import ly.anoma.hex.cleanup.AiCleanupSettings
import ly.anoma.hex.cleanup.AiKeyStore
import ly.anoma.hex.cleanup.KeyRead
import ly.anoma.hex.cleanup.CleanupCall
import ly.anoma.hex.cleanup.CleanupGate
import ly.anoma.hex.cleanup.CleanupUrls
import ly.anoma.hex.cleanup.ProviderStateCache
import ly.anoma.hex.cleanup.RawResponse
import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.DictationPlace
import ly.anoma.hex.speech.DictationTimes
import ly.anoma.hex.speech.Heard
import ly.anoma.hex.speech.ModelAtTick
import ly.anoma.hex.speech.ModelChoice
import ly.anoma.hex.speech.RanOn
import ly.anoma.hex.speech.Recognizer
import ly.anoma.hex.speech.SpeechModel
import ly.anoma.hex.speech.SpeechOptions
import ly.anoma.hex.speech.Style
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Online dictation in front of the local model: fallback with the same audio, late off/clear/host change,
 * eligibility, the other routes staying local, and settings/key separation from AI clean-up. Transport is a
 * fake and the local recognizer is a recording double: no network, no microphone, no real provider. */
class OnlineSpeechTest {
    private val pcm = shortArrayOf(1, 2, 3, 4, 5)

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

    /** The selected local model, as a double: records the audio it was handed, hands back fixed text. */
    private class FakeLocal(private val text: String? = "local text") : Recognizer {
        var calls = 0
        var lastPcm: ShortArray? = null
        var lastCount = -1
        var prepares = 0
        var aborted = false
        override fun prepare(options: SpeechOptions): Boolean { prepares++; return true }
        override fun decode(pcm: ShortArray, count: Int, options: SpeechOptions, job: Long): Heard {
            calls++
            lastPcm = pcm
            lastCount = count
            return Heard(text)
        }
        override fun abort(job: Long) { aborted = true }
        override fun spent(job: Long): SpeechModel.Spent? =
            SpeechModel.Spent(job, 0L, 10L, -1L, null, false, RanOn.Standard, 2, null)
    }

    private class FakeTransport(private val reply: String, private val status: Int = 200) : OnlineTransport {
        var calls = 0
        override fun exchange(url: String, apiKey: String, body: ByteArray, contentType: String, call: CleanupCall,
                              deadlineNanos: Long): RawResponse {
            calls++
            call.requireSendable()
            return RawResponse(status, "application/json", null,
                ByteArrayInputStream(reply.toByteArray(StandardCharsets.UTF_8))) {}
        }
    }

    private fun onlineSettings(keyStore: CountingKeyStore = CountingKeyStore()): OnlineDictationSettings {
        val s = OnlineDictationSettings(MemoryPrefs(), keyStore)
        s.baseUrl = "https://api.example.com/v1"
        s.model = "test-model"
        s.saveKey("sk-test", CleanupUrls.bindingOf("https://api.example.com/v1"))
        s.privacyAckHost = s.destination.orEmpty()
        s.enabled = true
        // Resolve the cached effective state as the field opening / settings change does off-main.
        s.refreshStateNow()
        return s
    }

    @Before fun clearProviderCache() { ProviderStateCache.clear() }

    private fun options(
        snapshot: OnlineSnapshot?,
        translate: Boolean = false,
        candidates: List<DictationLanguage> = emptyList(),
        startBinding: String? = "api.example.com:443",
    ) = SpeechOptions(
        style = Style.Polished, spoken = DictationLanguage.Vietnamese, clean = false,
        translate = translate, candidates = candidates, onlineDictation = snapshot,
        recordingStartBinding = startBinding)

    private fun speech(
        local: FakeLocal, transport: OnlineTransport, settings: OnlineDictationSettings,
        eligibleNow: () -> Boolean = { true },
    ) = OnlineSpeech(local, transport, settings, eligibleNow)

    @Test fun onlineSuccessNeverTouchesTheLocalModelAndSaysSo() {
        val local = FakeLocal()
        val transport = FakeTransport("""{"text":"xin chào"}""")
        val settings = onlineSettings()
        val recognizer = speech(local, transport, settings)
        val heard = recognizer.decode(pcm, pcm.size,
            options(OnlineSnapshot(settings.revision(), fieldEligible = true)), job = 7)
        assertEquals("xin chào", heard.text)
        assertEquals(null, heard.note)
        assertEquals(0, local.calls)
        assertEquals(1, transport.calls)
        assertEquals(RanOn.Online, recognizer.spent(7)?.ran)
    }

    @Test fun failureRunsTheSameAudioThroughTheLocalModelWithTheNote() {
        val local = FakeLocal()
        val transport = FakeTransport("""{"error":{"message":"no"}}""", status = 500)
        val settings = onlineSettings()
        val recognizer = speech(local, transport, settings)
        val heard = recognizer.decode(pcm, pcm.size,
            options(OnlineSnapshot(settings.revision(), fieldEligible = true)), job = 8)
        assertEquals("local text", heard.text)
        assertEquals(ONLINE_FAILED_NOTE, heard.note)
        assertEquals(1, local.calls)
        assertSame(pcm, local.lastPcm) // the very same audio, sample for sample
        assertArrayEquals(pcm, local.lastPcm)
        assertEquals(pcm.size, local.lastCount)
        assertEquals(RanOn.OnlineFallback, recognizer.spent(8)?.ran)
    }

    @Test fun blankProviderTextIsAFailureAndFallsBackLocally() {
        // D2: a blank or whitespace reply is a failure — the same audio runs locally, once, with the note.
        // (Silence never reaches the provider: MicCapture's speech gates run before decode.)
        val local = FakeLocal()
        val settings = onlineSettings()
        val recognizer = speech(local, FakeTransport("""{"text":"  "}"""), settings)
        val heard = recognizer.decode(pcm, pcm.size,
            options(OnlineSnapshot(settings.revision(), fieldEligible = true)), job = 9)
        assertEquals("local text", heard.text)
        assertEquals(ONLINE_FAILED_NOTE, heard.note)
        assertEquals(1, local.calls)
        assertSame(pcm, local.lastPcm)
        assertEquals(RanOn.OnlineFallback, recognizer.spent(9)?.ran)
    }

    @Test fun copySourceIsOneConsistentSnapshotAndDamagedGivesNothing() {
        // Exam item 7: address+key come from one lock-held snapshot of AI clean-up; a missing or damaged
        // key (load() null) copies nothing, and reading it leaves clean-up's own key exactly as it was.
        val store = CountingKeyStore()
        val cleanup = AiCleanupSettings(MemoryPrefs(), store)
        cleanup.baseUrl = "https://api.example.com/v1"
        cleanup.model = "cleanup-model"
        assertNull(cleanup.addressAndKeyForCopy()) // no key saved yet
        cleanup.saveKey("sk-cleanup", CleanupUrls.bindingOf("https://api.example.com/v1"))
        assertEquals("https://api.example.com/v1" to "sk-cleanup", cleanup.addressAndKeyForCopy())
        assertTrue(cleanup.hasSavedKey()) // reading it changed nothing
        store.clear() // damaged underneath: load() now null
        assertNull(cleanup.addressAndKeyForCopy())
        // An invalid address copies nothing even with a key present.
        cleanup.saveKey("sk-cleanup", CleanupUrls.bindingOf("https://api.example.com/v1"))
        cleanup.baseUrl = "http://api.example.com/v1"
        assertNull(cleanup.addressAndKeyForCopy())
    }

    @Test fun lateOffClearOrHostChangeSendsNothingAndFallsBackLocally() {
        val local = FakeLocal()
        val transport = FakeTransport("""{"text":"should not arrive"}""")
        val settings = onlineSettings()
        val recognizer = speech(local, transport, settings)
        val snapshot = OnlineSnapshot(settings.revision(), fieldEligible = true)

        // Turned off after the dictation started.
        settings.enabled = false
        var heard = recognizer.decode(pcm, pcm.size, options(snapshot), job = 10)
        assertEquals("local text", heard.text)
        assertEquals(ONLINE_FAILED_NOTE, heard.note)
        assertEquals(0, transport.calls)

        // Key cleared after the start (revision moved, key gone).
        settings.enabled = true
        val snapshot2 = OnlineSnapshot(settings.revision(), fieldEligible = true)
        settings.clearKey()
        heard = recognizer.decode(pcm, pcm.size, options(snapshot2), job = 11)
        assertEquals("local text", heard.text)
        assertEquals(0, transport.calls)

        // Host changed after the start.
        settings.saveKey("sk-test", CleanupUrls.bindingOf("https://api.example.com/v1"))
        settings.enabled = true
        val snapshot3 = OnlineSnapshot(settings.revision(), fieldEligible = true)
        assertTrue(settings.onBaseUrlEdited("https://other.example.com/v1"))
        heard = recognizer.decode(pcm, pcm.size, options(snapshot3), job = 12)
        assertEquals("local text", heard.text)
        assertEquals(0, transport.calls)
        assertEquals(3, local.calls)
    }

    @Test fun eligibilityRefusalsStayLocalAndNeverSend() {
        val local = FakeLocal()
        val transport = FakeTransport("""{"text":"nope"}""")
        val settings = onlineSettings()

        // The field never allowed sending (password/no-learning/exact/key-events/non-words, snapshot-side).
        var recognizer = speech(local, transport, settings)
        var heard = recognizer.decode(pcm, pcm.size,
            options(OnlineSnapshot(settings.revision(), fieldEligible = false)), job = 13)
        assertEquals("local text", heard.text)
        assertEquals(0, transport.calls)

        // The field stopped allowing it by decode time.
        recognizer = speech(local, transport, settings, eligibleNow = { false })
        heard = recognizer.decode(pcm, pcm.size,
            options(OnlineSnapshot(settings.revision(), fieldEligible = true)), job = 14)
        assertEquals("local text", heard.text)
        assertEquals(0, transport.calls)

        // Paste in English (translate) always stays local.
        recognizer = speech(local, transport, settings)
        heard = recognizer.decode(pcm, pcm.size,
            options(OnlineSnapshot(settings.revision(), fieldEligible = true), translate = true), job = 15)
        assertEquals("local text", heard.text)
        assertEquals(0, transport.calls)

        // The shared field rule itself: secure, no-learning, exact, key-events and non-word fields refuse.
        assertTrue(CleanupGate.fieldEligible(secure = false, learns = true, exact = false, keyEvents = false, wordsField = true))
        assertFalse(CleanupGate.fieldEligible(secure = true, learns = true, exact = false, keyEvents = false, wordsField = true))
        assertFalse(CleanupGate.fieldEligible(secure = false, learns = false, exact = false, keyEvents = false, wordsField = true))
        assertFalse(CleanupGate.fieldEligible(secure = false, learns = true, exact = true, keyEvents = false, wordsField = true))
        assertFalse(CleanupGate.fieldEligible(secure = false, learns = true, exact = false, keyEvents = true, wordsField = true))
        assertFalse(CleanupGate.fieldEligible(secure = false, learns = true, exact = false, keyEvents = false, wordsField = false))
        assertEquals(3, local.calls)
    }

    @Test fun otherAppsRoutesCarryNoSnapshotAndStayLocal() {
        // Home, Quick Settings, SpeechRequest and SpeechRecognizerService decode through LocalSpeech with
        // options that never attach a snapshot; the wrapper's null-snapshot path is that same stay-local rule.
        val local = FakeLocal()
        val transport = FakeTransport("""{"text":"nope"}""")
        val settings = onlineSettings()
        val recognizer = speech(local, transport, settings)
        val heard = recognizer.decode(pcm, pcm.size, options(snapshot = null), job = 16)
        assertEquals("local text", heard.text)
        assertEquals(null, heard.note)
        assertEquals(0, transport.calls)
        assertEquals(1, local.calls)
    }

    @Test fun discardedDictationIsNotRetriedAndItsRequestIsCancelled() {
        val local = FakeLocal()
        val settings = onlineSettings()
        var recognizerRef: OnlineSpeech? = null
        val slowTransport = object : OnlineTransport {
            override fun exchange(url: String, apiKey: String, body: ByteArray, contentType: String,
                                  call: CleanupCall, deadlineNanos: Long): RawResponse {
                recognizerRef?.abort(17) // the person discards it while the request waits
                call.requireSendable() // cancelled: throws before anything more is sent
                return RawResponse(200, "application/json", null,
                    ByteArrayInputStream("""{"text":"late"}""".toByteArray(StandardCharsets.UTF_8))) {}
            }
        }
        val recognizer = speech(local, slowTransport, settings)
        recognizerRef = recognizer
        val heard = recognizer.decode(pcm, pcm.size,
            options(OnlineSnapshot(settings.revision(), fieldEligible = true)), job = 17)
        assertNull(heard.text)
        assertEquals(0, local.calls)
        assertTrue(local.aborted)
    }

    @Test fun abortBetweenEligibilityCheckAndSendNeverPosts() {
        // Finding 2: the person discards (abort) between the first eligibility check and the send
        // (here, inside that very check). The request must not go out and the dictation is not retried.
        val local = FakeLocal()
        val transport = FakeTransport("""{"text":"should not arrive"}""")
        val settings = onlineSettings()
        var recognizerRef: OnlineSpeech? = null
        var eligibleCalls = 0
        val recognizer = OnlineSpeech(local, transport, settings, eligibleNow = {
            eligibleCalls++
            if (eligibleCalls == 1) recognizerRef?.abort(18)
            true
        })
        recognizerRef = recognizer
        val heard = recognizer.decode(pcm, pcm.size,
            options(OnlineSnapshot(settings.revision(), fieldEligible = true)), job = 18)
        assertNull(heard.text)
        assertEquals(0, transport.calls)
        assertEquals(0, local.calls)
    }

    @Test fun eligibilityFlipAfterReloadNeverPosts() {
        // Finding 2: reloading settings takes time; the field is rechecked right before sending, so a
        // field that stopped allowing sending during the reload stays local and nothing is posted.
        val local = FakeLocal()
        val transport = FakeTransport("""{"text":"should not arrive"}""")
        val settings = onlineSettings()
        var eligibleCalls = 0
        val recognizer = OnlineSpeech(local, transport, settings, eligibleNow = {
            eligibleCalls++
            eligibleCalls == 1
        })
        val heard = recognizer.decode(pcm, pcm.size,
            options(OnlineSnapshot(settings.revision(), fieldEligible = true)), job = 19)
        assertEquals("local text", heard.text)
        assertEquals(0, transport.calls)
        assertEquals(1, local.calls)
    }

    @Test fun prepareSkipsTheLocalLoadOnlyWhenOnlineIsIntended() {
        val local = FakeLocal()
        val settings = onlineSettings()
        val recognizer = speech(local, FakeTransport("""{"text":"x"}"""), settings)
        // Intended online: no local model load while speaking.
        recognizer.prepare(options(OnlineSnapshot(settings.revision(), fieldEligible = true)))
        assertEquals(0, local.prepares)
        // Not intended (no snapshot): the local model prepares exactly as before.
        recognizer.prepare(options(null))
        assertEquals(1, local.prepares)
        // Switched off meanwhile: local prepares again so the fallback is ready.
        settings.enabled = false
        recognizer.prepare(options(OnlineSnapshot(settings.revision(), fieldEligible = true)))
        assertEquals(2, local.prepares)
    }

    @Test fun diagnosticsRouteLineStatesOnlineOrOnDeviceWithoutSecrets() {
        // Round 2 item 3 (source-level: Diagnostics.collect needs an Android Context): the report's
        // route line says plainly whether keyboard dictation is online or on-device, derived from a
        // boolean gate only — never the key, URL, model name or host.
        val roots = listOf("src/main/java", "../app/src/main/java", "android/app/src/main/java",
            "../../android/app/src/main/java").map { java.io.File(it) }.filter { it.isDirectory }
        val diagnostics = roots.first().walkTopDown().first { it.name == "Diagnostics.kt" }.readText()
        val routeAt = diagnostics.indexOf("Selected model:")
        assertTrue(routeAt >= 0)
        val routeLine = diagnostics.substring(routeAt, minOf(diagnostics.length, routeAt + 400))
        assertTrue(routeLine, routeLine.contains("on-device"))
        assertTrue(routeLine, routeLine.contains("keyboard dictation"))
        assertFalse(routeLine, routeLine.contains("apiKey"))
        assertFalse(routeLine, routeLine.contains("loadKeyNow"))
        assertFalse(routeLine, routeLine.contains("baseUrl"))
    }

    @Test fun modelChoiceIgnoresOnlineDictationsAndOnlineIsNoSpeechId() {
        // Exam item 22: online is not a catalogue model (SpeechId/engineFor unchanged) and Labs › Pick the
        // English model never counts an online (or online-fallback) dictation as a standard-model timing.
        fun times(ran: RanOn) = DictationTimes(DictationPlace.Keyboard, 8_000, 7_000, ModelAtTick.Loaded,
            0, true, 100, 200, 3_000, 3_100, -1, null, ran, 0, null)
        val opts = options(null)
        assertNull(ModelChoice.sample(times(RanOn.Online), opts))
        assertNull(ModelChoice.sample(times(RanOn.OnlineFallback), opts))
        // The catalogue itself is untouched by online dictation: still the downloaded models,
        // TinyASR (no single file; per-language packs), plus bundled Tiny, in order. Online
        // added no entry of its own.
        assertEquals(listOf("cohere-2-nano", "whisper-small", "parakeet", "tinyasr", "tiny"),
            ly.anoma.hex.speech.SpeechId.entries.map { it.key })
    }

    @Test fun settingsRevisionAndKeyRulesMirrorCleanUp() {
        val store = CountingKeyStore()
        val s = onlineSettings(store)
        val atEnable = s.revision()
        s.enabled = false
        assertTrue(s.revision() > atEnable)
        // No decryption while off.
        store.loads = 0
        assertNull(s.reloadForSend())
        assertEquals(0, store.loads)
        assertFalse(s.settingsUsableForSendGate())
        // On: reload decrypts once and yields the bound key.
        s.enabled = true
        store.loads = 0
        assertEquals("sk-test", s.reloadForSend()?.apiKey)
        assertEquals(1, store.loads)
        // Same-host port rewrite keeps the key; a different port clears it and switches off.
        assertFalse(s.onBaseUrlEdited("https://api.example.com:443/v2"))
        assertTrue(s.hasSavedKey())
        assertTrue(s.onBaseUrlEdited("https://api.example.com:8443/v1"))
        assertFalse(s.hasSavedKey())
        assertFalse(s.enabled)
        // A direct URL write bypassing the edit hook turns online dictation off and clears the old
        // key's binding; turning on for the new port finds no key, and changing back still needs a new save.
        val s2 = onlineSettings()
        s2.baseUrl = "https://api.example.com:8443/v1"
        assertFalse(s2.enabled)
        assertFalse(s2.hasSavedKey())
        assertNull(s2.reloadForSend())
        s2.privacyAckHost = "api.example.com:8443"
        s2.enabled = true
        assertNull(s2.reloadForSend())
        s2.baseUrl = "https://api.example.com:443/v1"
        assertFalse(s2.enabled)
        s2.privacyAckHost = "api.example.com:443"
        s2.enabled = true
        assertNull(s2.reloadForSend())
        assertTrue(s2.saveKey("sk-new", CleanupUrls.bindingOf(s2.baseUrl)))
        s2.enabled = true
        assertEquals("sk-new", s2.reloadForSend()?.apiKey)
        // Invalid URL or blank model switches off visibly.
        s2.model = "   "
        assertFalse(s2.enabled)
    }

    @Test fun audioWithoutStartBindingStaysLocalEvenWhenSettingsAreOn() {
        // Unknown at recording start (or no route named by the panel): even though the settings
        // and snapshot are now on, the audio stays local, silently, and prepare loads local.
        val local = FakeLocal()
        val transport = FakeTransport("""{"text":"xin chào"}""")
        val settings = onlineSettings()
        val recognizer = speech(local, transport, settings)
        val snapshot = OnlineSnapshot(settings.revision(), fieldEligible = true)
        assertTrue(recognizer.prepare(options(snapshot, startBinding = null)))
        val heard = recognizer.decode(pcm, pcm.size, options(snapshot, startBinding = null), job = 20)
        assertEquals("local text", heard.text)
        assertEquals(null, heard.note)
        assertEquals(0, transport.calls)
        assertEquals(1, local.calls)
        assertEquals(1, local.prepares)
    }

    @Test fun audioStaysLocalWhenDestinationChangesAfterStart() {
        val local = FakeLocal()
        val transport = FakeTransport("""{"text":"xin chào"}""")
        val settings = onlineSettings()
        val recognizer = speech(local, transport, settings)
        val snapshot = OnlineSnapshot(settings.revision(), fieldEligible = true)
        val start = "api.example.com:443"
        // The destination moves to another port after start, with a valid key for the new one.
        settings.baseUrl = "https://api.example.com:8443/v1"
        settings.saveKey("sk-port", CleanupUrls.bindingOf("https://api.example.com:8443/v1"))
        settings.enabled = true
        settings.refreshStateNow()
        assertTrue(recognizer.prepare(options(snapshot, startBinding = start)))
        val heard = recognizer.decode(pcm, pcm.size, options(snapshot, startBinding = start), job = 21)
        assertEquals("local text", heard.text)
        assertEquals(ONLINE_FAILED_NOTE, heard.note)
        assertEquals(0, transport.calls)
        assertEquals(1, local.calls)
        assertEquals(1, local.prepares)
    }

    @Test fun audioBindingIsComparedAgainBeforeTheRequestIsWritten() {
        val prefs = MemoryPrefs()
        val settings = OnlineDictationSettings(prefs, CountingKeyStore())
        settings.baseUrl = "https://api.example.com/v1"
        settings.model = "test-model"
        settings.saveKey("sk-test", CleanupUrls.bindingOf("https://api.example.com/v1"))
        settings.privacyAckHost = "api.example.com"
        settings.enabled = true
        settings.refreshStateNow()
        val start = "api.example.com:443"
        val snapshot = OnlineSnapshot(settings.revision(), fieldEligible = true)
        var attempts = 0
        var sent = 0
        val transport = object : OnlineTransport {
            override fun exchange(url: String, apiKey: String, body: ByteArray, contentType: String,
                                  call: CleanupCall, deadlineNanos: Long): RawResponse {
                attempts++
                // Raw destination change without a revision bump, just before the write is checked:
                // only the start-binding comparison catches it.
                prefs.edit().putString("baseUrl", "https://api.example.com:8443/v1").apply()
                call.requireSendable()
                sent++
                return RawResponse(200, "application/json", null,
                    ByteArrayInputStream("""{"text":"xin chào"}""".toByteArray(StandardCharsets.UTF_8))) {}
            }
        }
        val local = FakeLocal()
        val heard = speech(local, transport, settings).decode(pcm, pcm.size,
            options(snapshot, startBinding = start), job = 22)
        assertEquals(1, attempts)
        assertEquals(0, sent)
        assertEquals("local text", heard.text)
        assertEquals(ONLINE_FAILED_NOTE, heard.note)
        assertEquals(1, local.calls)
    }

    @Test fun automaticOnlineSendNeedsStoredConsentMatchingHostAndPort() {
        val local = FakeLocal()
        val transport = FakeTransport("""{"text":"xin chào"}""")
        val settings = onlineSettings()
        val recognizer = speech(local, transport, settings)
        val snapshot = OnlineSnapshot(settings.revision(), fieldEligible = true)
        // A working key and switch on with no stored consent: no prepare to go online, no send.
        settings.privacyAckHost = ""
        assertFalse(settings.effectiveState().on)
        assertFalse(settings.settingsUsableForSendGate())
        assertNull(settings.reloadForSend())
        assertTrue(recognizer.prepare(options(snapshot)))
        var heard = recognizer.decode(pcm, pcm.size, options(snapshot), job = 30)
        assertEquals("local text", heard.text)
        assertEquals(ONLINE_FAILED_NOTE, heard.note)
        assertEquals(0, transport.calls)
        assertEquals(1, local.calls)
        // Consent for another port on the same host does not count either.
        settings.privacyAckHost = "api.example.com:8443"
        assertFalse(settings.effectiveState().on)
        assertNull(settings.reloadForSend())
        heard = recognizer.decode(pcm, pcm.size, options(snapshot), job = 31)
        assertEquals("local text", heard.text)
        assertEquals(ONLINE_FAILED_NOTE, heard.note)
        assertEquals(0, transport.calls)
        assertEquals(2, local.calls)
        // Matching consent (including a legacy host for the default HTTPS port) allows the send.
        settings.privacyAckHost = "api.example.com"
        assertTrue(settings.effectiveState().on)
        assertFalse(recognizer.prepare(options(snapshot)))
        heard = recognizer.decode(pcm, pcm.size, options(snapshot), job = 32)
        assertEquals("xin chào", heard.text)
        assertEquals(1, transport.calls)
        assertEquals(2, local.calls)
    }

    @Test fun onlineAndCleanUpSettingsAndKeysAreSeparate() {
        val onlineStore = CountingKeyStore()
        val cleanupStore = CountingKeyStore()
        val online = onlineSettings(onlineStore)
        val cleanup = AiCleanupSettings(MemoryPrefs(), cleanupStore)
        cleanup.baseUrl = "https://api.example.com/v1"
        cleanup.model = "cleanup-model"
        cleanup.saveKey("sk-cleanup", CleanupUrls.bindingOf("https://api.example.com/v1"))
        cleanup.privacyAckHost = cleanup.destination.orEmpty()
        cleanup.enabled = true

        // Saving/clearing one never touches the other's key, URL, switch or revision.
        assertEquals("sk-test", online.reloadForSend()?.apiKey)
        assertEquals("sk-cleanup", cleanup.reloadForSend()?.apiKey)
        val onlineRevision = online.revision()
        val cleanupRevision = cleanup.revision()
        online.clearKey()
        assertFalse(online.hasSavedKey())
        assertTrue(cleanup.hasSavedKey())
        assertEquals("sk-cleanup", cleanup.reloadForSend()?.apiKey)
        assertTrue(cleanup.enabled)
        assertTrue(online.revision() > onlineRevision)
        assertEquals(cleanupRevision, cleanup.revision())
        cleanup.clearKey()
        assertFalse(cleanup.hasSavedKey())
        // And the snapshot carries only revision + eligibility, never a key or config.
        val fields = OnlineSnapshot::class.java.declaredFields
            .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }.map { it.name }.toSet()
        assertEquals(setOf("revision", "fieldEligible"), fields)
        assertFalse(OnlineDictationSettings.FILE == AiCleanupSettings.FILE)
    }
}
