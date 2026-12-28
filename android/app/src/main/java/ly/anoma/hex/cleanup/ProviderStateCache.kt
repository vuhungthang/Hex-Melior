package ly.anoma.hex.cleanup

import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What a provider state resolution found, keyed by the settings revision and whether the key file
 * exists. It carries only the effective flags, destination and binding — never a key. */
internal data class ProviderStateSnapshot(val revision: Long, val keyFilePresent: Boolean, val state: ProviderEffective)

/** In-memory cache of each provider's effective state, resolved off the main thread. A cached state is
 * usable only while its settings revision and key-file presence still match; anything else is unknown,
 * which reads as unresolved (not sending, no destination, and no local claim shown until resolved).
 * The decrypted key is never kept here. */
internal object ProviderStateCache {
    private class Entry(val revision: Long, val keyFilePresent: Boolean, val state: ProviderEffective)

    private val lock = Any()
    private val entries = HashMap<String, Entry>()
    private val version = MutableStateFlow(0L)
    /** Bumped when a cached state changes, so Compose pages recompute from it. */
    val changes = version.asStateFlow()
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "Hex provider state").apply { isDaemon = true }
    }

    /** Unknown is unresolved, not a resolved off state: it never sends and makes no local claim. */
    fun unknown(): ProviderEffective = ProviderEffective(ProviderRun.Unresolved, null, null, false)

    fun cached(id: String, revision: Long, keyFilePresent: Boolean): ProviderEffective = synchronized(lock) {
        val entry = entries[id]
        if (entry != null && entry.revision == revision && entry.keyFilePresent == keyFilePresent) entry.state
        else unknown()
    }

    internal fun store(id: String, snapshot: ProviderStateSnapshot) {
        synchronized(lock) {
            val old = entries[id]
            // A slower resolution of an older revision must never replace a newer one.
            if (old != null && old.revision > snapshot.revision) return
            entries[id] = Entry(snapshot.revision, snapshot.keyFilePresent, snapshot.state)
        }
        version.value = version.value + 1
    }

    /** Resolves [resolve] on the cache's background thread and stores its snapshot. */
    fun resolveAsync(id: String, resolve: () -> ProviderStateSnapshot) {
        executor.execute {
            val snapshot = runCatching(resolve).getOrNull() ?: return@execute
            store(id, snapshot)
        }
    }

    /** Resolves [resolve] now: for tests, or a caller already on a background thread. */
    internal fun resolveNow(id: String, resolve: () -> ProviderStateSnapshot) {
        val snapshot = runCatching(resolve).getOrNull() ?: return
        store(id, snapshot)
    }

    internal fun clear() {
        synchronized(lock) { entries.clear() }
        version.value = version.value + 1
    }
}
