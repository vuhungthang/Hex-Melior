package ly.anoma.hex.onlinedictation

import android.content.Context
import android.content.SharedPreferences
import ly.anoma.hex.cleanup.AndroidAiKeyStore
import ly.anoma.hex.cleanup.AiKeyStore
import ly.anoma.hex.cleanup.CleanupUrls
import ly.anoma.hex.cleanup.KeyRead
import ly.anoma.hex.cleanup.ProviderConsent
import ly.anoma.hex.cleanup.ProviderEffective
import ly.anoma.hex.cleanup.ProviderRun
import ly.anoma.hex.cleanup.ProviderStateCache
import ly.anoma.hex.cleanup.ProviderStateSnapshot
import ly.anoma.hex.cleanup.providerRun

/** The settings online dictation runs with, re-read just before sending (see [OnlineDictationSettings.reloadForSend]).
 * [apiKey] lives only in this in-memory snapshot (decrypted on demand); only its ciphertext is ever stored,
 * in its own file under its own Keystore alias, separate from AI clean-up's. */
internal data class OnlineConfig(val enabled: Boolean, val baseUrl: String, val model: String,
                                 val apiKey: String?) {
    val hasKey: Boolean get() = !apiKey.isNullOrBlank()
    val destination: String? get() = CleanupUrls.destinationOf(baseUrl)
}

/** What a dictation started with: the online settings [revision] then and whether its field allowed sending
 * then. It deliberately carries NO config and NO key: settings are re-read just before sending, and a job whose
 * revision has moved on goes to the local model instead of sending under stale or cleared settings. Places that
 * never attach one (Home's Dictate button, Quick Settings, speech requests, the recognizer) can never reach
 * online dictation. */
internal data class OnlineSnapshot(val revision: Long, val fieldEligible: Boolean)

/** Whether the online dictation settings page itself is on screen: its own fields never send. */
internal object OnlineDictationPageState {
    @Volatile var showing = false
}

/** Settings › Speech model › Online dictation: off by default, its base URL, model and host+port-bound key, in
 * its own preferences file with its own encrypted key — never AI clean-up's. One lock guards every read and
 * write, so [reloadForSend] always sees one consistent set (enabled, URL, model, bound key). [onBaseUrlEdited]
 * clears the key BEFORE the new URL becomes visible. Every relevant change (switch on/off, URL, model, key
 * save/clear) raises [revision]; a dictation snapshots only that revision, and settings are re-read just before
 * sending. An invalid URL or a blank model switches it off visibly. The key is decrypted only for sending (or
 * the settings page's own display/test), never while off and never at dictation start. Nothing here is logged. */
internal class OnlineDictationSettings(private val prefs: SharedPreferences, private val keyStore: AiKeyStore) {
    constructor(context: Context) : this(
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE),
        AndroidAiKeyStore(context.applicationContext, KEY_FILE, KEY_ALIAS))

    /** The configured destination for the privacy line (host, plus a non-default port), or null while
     * the address is invalid. */
    val destination: String? get() = CleanupUrls.destinationOf(baseUrl)

    /** The configured host-and-port binding, or null while the address is invalid. */
    val binding: String? get() = CleanupUrls.bindingOf(baseUrl)

    /** The destination the person last confirmed sending audio to (see [ProviderConsent]), stored as the
     * normalized host-and-port binding; empty until then. Writing it does not bump the revision: it is
     * consent, not a send setting. */
    var privacyAckHost: String
        get() = synchronized(lock) { prefs.getString("privacyAckHost", "").orEmpty() }
        set(value) { synchronized(lock) { prefs.edit().putString("privacyAckHost", value).apply() } }

    /** Shared by every instance: the settings page and the keyboard each hold one over the same file. */
    private val lock get() = LOCK

    /** Monotonically increasing settings revision, raised on every relevant change. */
    fun revision(): Long = synchronized(lock) { prefs.getLong("revision", 0L) }

    /** Monotonically increasing saved-key revision, raised when the saved key is saved, cleared or
     * cleared by an address change, so a Test result is tied to the key it ran with. */
    fun keyRevision(): Long = synchronized(lock) { prefs.getLong("keyRevision", 0L) }

    private fun bump() {
        prefs.edit().putLong("revision", prefs.getLong("revision", 0L) + 1).apply()
    }

    private fun bumpKeyRevisionLocked() {
        prefs.edit().putLong("keyRevision", prefs.getLong("keyRevision", 0L) + 1).apply()
    }

    var enabled: Boolean
        get() = synchronized(lock) { prefs.getBoolean("enabled", false) }
        set(value) {
            synchronized(lock) {
                if (prefs.getBoolean("enabled", false) != value) {
                    prefs.edit().putBoolean("enabled", value).apply()
                    bump()
                }
            }
        }
    var baseUrl: String
        get() = synchronized(lock) { prefs.getString("baseUrl", "").orEmpty() }
        set(value) {
            synchronized(lock) { writeBaseUrlLocked(value) }
        }
    var model: String
        get() = synchronized(lock) { prefs.getString("model", "").orEmpty() }
        set(value) {
            synchronized(lock) {
                prefs.edit().putString("model", value).apply()
                if (value.isBlank()) disableLocked()
                bump()
            }
        }

    private fun disableLocked() {
        if (prefs.getBoolean("enabled", false)) {
            prefs.edit().putBoolean("enabled", false).apply()
            bump()
        }
    }

    /** The one effective provider state shared by Settings, Privacy, the pages and the keyboard. Loads the
     * saved key (so a missing or damaged one reads as unavailable) only while the switch is on. */
    fun displayState(): ProviderEffective = synchronized(lock) {
        stateLocked(loadKey = prefs.getBoolean("enabled", false))
    }

    /** The full effective state, including whether a saved key is usable even while the switch is off. */
    fun effectiveState(): ProviderEffective = synchronized(lock) { stateLocked(loadKey = true) }

    private enum class KeyState { Usable, Missing, Invalid, Legacy, TemporarilyUnavailable }
    private data class KeyResolution(val key: String?, val state: KeyState)

    /** Reads the key through the store's distinct results; only a resolved missing/invalid/legacy
     * key counts as unusable, while a temporary store failure pauses without losing the key. */
    private fun resolveKeyLocked(binding: String): KeyResolution {
        val bound = boundBindingLocked()
        if (bound.isEmpty() || bound != binding) return KeyResolution(null, KeyState.Missing)
        val read = try { keyStore.load(binding) } catch (_: Exception) { KeyRead.TemporarilyUnavailable }
        return when (read) {
            is KeyRead.Usable -> KeyResolution(read.key, KeyState.Usable)
            KeyRead.Missing -> KeyResolution(null, KeyState.Missing)
            is KeyRead.Invalid -> KeyResolution(null, if (read.legacy) KeyState.Legacy else KeyState.Invalid)
            KeyRead.TemporarilyUnavailable -> KeyResolution(null, KeyState.TemporarilyUnavailable)
        }
    }

    private fun stateLocked(loadKey: Boolean): ProviderEffective {
        val enabled = prefs.getBoolean("enabled", false)
        val url = prefs.getString("baseUrl", "").orEmpty()
        val valid = CleanupUrls.validate(url) == null
        val binding = if (valid) CleanupUrls.bindingOf(url) else null
        val model = prefs.getString("model", "").orEmpty()
        val bound = boundBindingLocked()
        val resolution = when {
            binding == null -> null
            loadKey -> resolveKeyLocked(binding)
            bound.isNotEmpty() && bound == binding -> {
                // While the switch is off no key is decrypted; a previously bound key that has
                // disappeared is still reported unavailable rather than silently off.
                val present = runCatching { keyStore.hasSaved() }
                when {
                    present.isFailure -> KeyResolution(null, KeyState.TemporarilyUnavailable)
                    !present.getOrDefault(false) -> KeyResolution(null, KeyState.Missing)
                    else -> KeyResolution(null, KeyState.Usable)
                }
            }
            else -> null
        }
        val key = if (loadKey) resolution?.key else null
        val state = resolution?.state
        val boundKey = bound.isNotEmpty() && bound == binding
        val missingBoundKey = state == KeyState.Missing && boundKey
        val invalidBoundKey = state == KeyState.Invalid && boundKey
        val legacyBoundKey = state == KeyState.Legacy && boundKey
        val temporary = state == KeyState.TemporarilyUnavailable
        val unusable = state == KeyState.Missing || state == KeyState.Invalid || state == KeyState.Legacy
        if (enabled && unusable && loadKey) {
            // A resolved missing/invalid/legacy key turns the stored switch off; a temporary
            // Keystore failure is not unusable and leaves the switch stored for recovery.
            disableLocked()
        }
        val consent = ProviderConsent.matches(prefs.getString("privacyAckHost", ""), binding)
        val run = when {
            legacyBoundKey -> ProviderRun.ReconfirmKey
            invalidBoundKey -> ProviderRun.KeyUnavailable
            missingBoundKey -> ProviderRun.KeyUnavailable
            enabled && temporary && loadKey && valid && !model.isBlank() && consent -> ProviderRun.Paused
            enabled && unusable && loadKey -> ProviderRun.Off
            temporary && enabled && loadKey -> ProviderRun.Off
            else -> providerRun(enabled, valid, model, key != null, consent)
        }
        return ProviderEffective(run, CleanupUrls.destinationOf(url), binding, key != null)
    }

    /** The saved key only if it decrypts, is non-blank and is bound to this host-and-port binding. */
    private fun keyForBindingLocked(binding: String): String? = resolveKeyLocked(binding).key

    /** Whether a usable key is saved for the configured destination. Decrypts. */
    fun hasSavedKey(): Boolean = synchronized(lock) {
        val binding = CleanupUrls.bindingOf(prefs.getString("baseUrl", "").orEmpty()) ?: return@synchronized false
        keyForBindingLocked(binding) != null
    }

    /** The saved key usable for [baseUrl] (valid address, matching host-and-port binding, decrypts):
     * Test's one destination-checked retrieval. Null otherwise. */
    fun savedKeyFor(baseUrl: String?): String? = synchronized(lock) {
        val binding = CleanupUrls.bindingOf(baseUrl) ?: return@synchronized null
        keyForBindingLocked(binding)
    }

    /** A failed key deletion remains pending until a later clear succeeds, including after the
     * Provider page is reopened; the key stays unbound and unusable meanwhile. */
    val keyDeletePending: Boolean get() = synchronized(lock) {
        prefs.getBoolean("keyDeletePending", false)
    }

    /** Whether a key ciphertext file is still on disk, without decrypting it. */
    fun hasKeyFileOnDisk(): Boolean = synchronized(lock) {
        runCatching { keyStore.hasSaved() }.getOrDefault(false)
    }

    /** The cached effective state without any Keystore work: unknown (off, no destination) unless the
     * settings revision, key-file presence and current destination still match the resolved snapshot. */
    fun cachedState(): ProviderEffective = synchronized(lock) {
        val revision = prefs.getLong("revision", 0L)
        val filePresent = runCatching { keyStore.hasSaved() }.getOrDefault(false)
        val state = ProviderStateCache.cached(FILE, revision, filePresent)
        val url = prefs.getString("baseUrl", "").orEmpty()
        val model = prefs.getString("model", "").orEmpty()
        val enabled = prefs.getBoolean("enabled", false)
        val consent = ProviderConsent.matches(prefs.getString("privacyAckHost", ""), CleanupUrls.bindingOf(url))
        if (state.binding != CleanupUrls.bindingOf(url) || state.destination != CleanupUrls.destinationOf(url) ||
            ((state.on || state.paused) && (!enabled || model.isBlank() || !consent))) ProviderStateCache.unknown() else state
    }

    /** Resolves the effective state and stores it in the cache for its revision and key-file state.
     * Runs off the main thread; carries no key. Presence is read AFTER resolving because loading a
     * damaged key can delete the file, so a presence read before it would never match what readers
     * see and Home would keep showing an unresolved empty line. */
    private fun stateSnapshotForCache(): ProviderStateSnapshot = synchronized(lock) {
        val state = stateLocked(loadKey = prefs.getBoolean("enabled", false))
        val revision = prefs.getLong("revision", 0L)
        val filePresent = runCatching { keyStore.hasSaved() }.getOrDefault(false)
        ProviderStateSnapshot(revision, filePresent, state)
    }

    fun requestStateRefresh() { ProviderStateCache.resolveAsync(FILE) { stateSnapshotForCache() } }

    internal fun refreshStateNow() { ProviderStateCache.resolveNow(FILE) { stateSnapshotForCache() } }

    /** Whether online dictation could send right now from the cached effective state; unknown reads false. */
    fun settingsUsableForSendGate(): Boolean = cachedState().on

    /** The current configured host-and-port binding, or null while the address is invalid (no key work). */
    fun currentBinding(): String? = synchronized(lock) {
        CleanupUrls.bindingOf(prefs.getString("baseUrl", "").orEmpty())
    }

    /** Re-reads settings just before sending, under the one lock: the config (key decrypted once here, on the
     * caller's background thread, only when its stored binding still matches the base URL's host+port), or null
     * when online dictation is off or anything needed is missing/invalid. */
    fun reloadForSend(): OnlineConfig? = synchronized(lock) { reloadLocked() }

    /** Re-reads settings just before sending, only while the destination's host-and-port binding is still
     * [expectedBinding] (the one named at recording start); null otherwise, so the audio stays local. */
    fun reloadForSend(expectedBinding: String?): OnlineConfig? = synchronized(lock) {
        if (!CleanupUrls.bindingStillHolds(expectedBinding, currentBinding())) return@synchronized null
        reloadLocked()
    }

    private fun reloadLocked(): OnlineConfig? {
        if (!prefs.getBoolean("enabled", false)) return null
        val url = prefs.getString("baseUrl", "").orEmpty()
        val binding = CleanupUrls.bindingOf(url) ?: return null
        if (!ProviderConsent.matches(prefs.getString("privacyAckHost", ""), binding)) return null
        val key = keyForBindingLocked(binding) ?: return null
        return OnlineConfig(true, url, prefs.getString("model", "").orEmpty(), key)
            .takeIf { CleanupUrls.canEnable(it.baseUrl, it.model, it.hasKey) }
    }

    private fun boundBindingLocked(): String = prefs.getString("keyBinding", null).orEmpty()

    /** Whether online dictation may be switched on with what is saved now. */
    fun canEnable(): Boolean = synchronized(lock) {
        val url = prefs.getString("baseUrl", "").orEmpty()
        val model = prefs.getString("model", "").orEmpty()
        val binding = CleanupUrls.bindingOf(url)
        CleanupUrls.canEnable(url, model, binding != null && keyForBindingLocked(binding) != null)
    }

    /** Saves [key] bound to [binding] (the current valid base URL's host+port). Returns true only
     * when the key was written; any old binding is cleared before the write, a failed save leaves
     * the service off and no binding, and saving after the previous key was missing or unreadable
     * leaves online dictation off until turned on again. */
    fun saveKey(key: String, binding: String?): Boolean {
        synchronized(lock) {
            val url = prefs.getString("baseUrl", "").orEmpty()
            val currentBinding = CleanupUrls.bindingOf(url)
            val target = binding?.takeIf { it.isNotBlank() && it == currentBinding && key.isNotBlank() }
            val wasUsable = currentBinding != null && keyForBindingLocked(currentBinding) != null
            val wasEnabled = prefs.getBoolean("enabled", false)
            prefs.edit().putString("keyBinding", "").apply()
            val saved = target != null && runCatching { keyStore.save(key.trim(), target) }.isSuccess
            if (saved && target != null) {
                prefs.edit().putString("keyBinding", target).putBoolean("keyDeletePending", false).apply()
                if (wasEnabled && (!wasUsable || target != currentBinding)) {
                    prefs.edit().putBoolean("enabled", false).apply()
                }
            } else {
                prefs.edit().putBoolean("enabled", false).apply()
            }
            bumpKeyRevisionLocked()
            bump()
            return saved
        }
    }

    /** Clears the binding before deleting the ciphertext and Keystore key, and turns online dictation
     * off. Returns false when deletion failed; the unbound key left behind can never load for any address. */
    fun clearKey(): Boolean {
        synchronized(lock) {
            prefs.edit().putString("keyBinding", "").apply()
            disableLocked()
            val cleared = runCatching { keyStore.clear() }.getOrDefault(false)
            prefs.edit().putBoolean("keyDeletePending", !cleared).apply()
            bumpKeyRevisionLocked()
            bump()
            return cleared
        }
    }

    /** Records an edited base URL. Only a successful key save may set a nonempty binding: an address
     * edit clears the binding before attempting deletion, switches online dictation off on a
     * destination change or when storage cannot be checked, and never assigns the new address to
     * an old key. Returns true when a valid destination changed, for the settings page's notice. */
    private fun writeBaseUrlLocked(value: String): Boolean {
        val oldUrlBinding = CleanupUrls.bindingOf(prefs.getString("baseUrl", "").orEmpty())
        val newBinding = CleanupUrls.bindingOf(value)
        val oldKeyBinding = boundBindingLocked().ifEmpty { null }
        val destinationChanged = oldUrlBinding != newBinding
        val presence = runCatching { keyStore.hasSaved() }
        val storageKnown = presence.isSuccess
        val hadKey = presence.getOrDefault(false)
        val clearsBinding = destinationChanged || !storageKnown || newBinding == null ||
            (oldKeyBinding != null && newBinding != null && !oldKeyBinding.equals(newBinding, true))
        if (clearsBinding) {
            if (oldKeyBinding != null) prefs.edit().putString("keyBinding", "").apply()
            disableLocked()
        }
        if (!storageKnown || newBinding == null) disableLocked()
        if (clearsBinding && (oldKeyBinding != null || hadKey || !storageKnown)) {
            val cleared = runCatching { keyStore.clear() }.getOrDefault(false)
            prefs.edit().putBoolean("keyDeletePending", !cleared).apply()
            bumpKeyRevisionLocked()
        }
        prefs.edit().putString("baseUrl", value).apply()
        if (CleanupUrls.validate(value) != null) disableLocked()
        bump()
        return oldUrlBinding != null && newBinding != null && oldUrlBinding != newBinding
    }

    fun onBaseUrlEdited(newUrl: String): Boolean = synchronized(lock) { writeBaseUrlLocked(newUrl) }

    companion object {
        const val FILE = "online_dictation"
        const val KEY_FILE = "online_dictation_key.bin"
        const val KEY_ALIAS = "online_dictation_key"
        private val LOCK = Any()
    }
}
