package ly.anoma.hex.language

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import java.io.File
import ly.anoma.hex.BuildConfig
import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.OfflineScreen
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.speech.SpeechPreferences
import ly.anoma.hex.speech.unmeteredNetwork
import ly.anoma.hex.typing.TypingPreferences

/** The speech model's foreground and network triggers, kept in one pure place: only the first started Hex
 * screen resumes a waiting tap, and an unmetered-network callback does so only while a screen is in front. */
internal class PackWake(
    private val onForeground: () -> Unit,
    private val onNetwork: () -> Unit,
) {
    private var started = 0

    @Synchronized fun activityStarted() {
        if (started++ == 0) onForeground()
    }

    @Synchronized fun activityStopped() {
        if (started > 0) started--
    }

    @Synchronized fun networkAvailable() {
        if (started > 0) onNetwork()
    }
}

/** The language a language pack could serve for the current keyboard choice, or null for a built-in language or
 * a layout pinned explicitly in Settings. Polish is the first language with no built-in layout/model: choosing
 * it as the typing language (hold space, or the phone's dictation language with no pin) keeps English's keys as
 * the stand-in and its identity in `chosenTyping`; an installed pack replaces that stand-in's layout and
 * typing model. */
internal fun packTargetFor(chosenTyping: DictationLanguage?, pinnedLayout: Spoken?,
                            spoken: DictationLanguage): String? {
    if (chosenTyping != null) {
        if (chosenTyping.layout != null) return null
        // KeyPlaneView's hold-space switch writes English's layout as the stand-in for a language without one.
        if (pinnedLayout != null && pinnedLayout != Spoken.English) return null
        return chosenTyping.code
    }
    if (pinnedLayout != null) return null
    if (spoken.layout != null) return null
    return spoken.code
}

/**
 * Process-wide entry point for the later language-pack page and the keyboard.
 *
 * The page collects `LanguagePacks.of(context).states`, calls `list()`/`search(query)`, and calls
 * `install(id)`, `useMobileData(id)`, `cancel(id)` or `remove(id)` (each explicit user action returns
 * [PackResult]).
 * Everything else — installed size, capabilities, state and pinned download size — is on
 * [LanguagePackInfo]. The keyboard calls [activePack] and [allowsAutocorrect] (read-only local files; it
 * never starts a download). The store root is `noBackupFilesDir/language-packs`, so partial downloads and
 * packs are never backed up or sent to another phone.
 */
internal object LanguagePacks {
    const val PACK_PREFS = "languagePacks"
    const val REVISION = "revision"
    const val CHANGED_LANGUAGE = "changedLanguage"
    const val CHANGE_SEQ = "changeSequence"

    /** Writes the pack-changed preference with an always-changing sequence so listeners fire even when
     * the same language is verified, removed or reinstalled again across restarts. */
    internal fun putPackChanged(prefs: SharedPreferences, language: String) {
        val next = prefs.getInt(CHANGE_SEQ, 0) + 1
        prefs.edit()
            .putString(CHANGED_LANGUAGE, language)
            .putInt(CHANGE_SEQ, next)
            .apply()
    }

    /** The changed language for a SharedPreferences callback key, or null for any other preference. */
    internal fun packChangedLanguage(prefs: SharedPreferences, key: String?): String? =
        if (key == CHANGE_SEQ) prefs.getString(CHANGED_LANGUAGE, null) else null

    @Volatile private var store: LanguagePackStore? = null
    private var watched = false

    /** The one store for this process. Construction only reads local installed metadata; it never downloads. */
    fun of(context: Context): LanguagePackStore {
        val app = context.applicationContext
        val existing = store
        if (existing != null) {
            watch(context)
            return existing
        }
        val created = synchronized(this) {
            store ?: createStore(app).also { store = it }
        }
        watch(context)
        return created
    }

    private fun createStore(app: Context): LanguagePackStore {
        val prefs = app.getSharedPreferences(PACK_PREFS, Context.MODE_PRIVATE)
        return LanguagePackStore(
            root = File(app.noBackupFilesDir, "language-packs"),
            appVersionCode = BuildConfig.VERSION_CODE,
            debug = BuildConfig.DEBUG,
            onChanged = {
                prefs.edit().putInt(REVISION, prefs.getInt(REVISION, 0) + 1).apply()
            },
            onPackChanged = { language ->
                putPackChanged(prefs, language)
            },
            unmetered = { unmeteredNetwork(app) },
            mobileDataChosen = { id -> prefs.getBoolean("$id.mobileData", false) },
            rememberMobileData = { id, chosen ->
                val edit = prefs.edit()
                if (chosen) edit.putBoolean("$id.mobileData", true) else edit.remove("$id.mobileData")
                edit.apply()
            },
        )
    }

    /** Same triggers as speech models: the first started Hex screen checks waiting packs, and the default
     * network callback resumes them only when it becomes unmetered while a non-offline screen is in front. */
    @Synchronized private fun watch(host: Context) {
        if (watched) return
        val current = store ?: return
        val app = host.applicationContext as? Application ?: return
        watched = true
        val wake = PackWake({ current.onAppForeground() }, { current.onNetworkAvailable() })
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (activity is OfflineScreen) return
                wake.activityStarted()
            }
            override fun onActivityStopped(activity: Activity) {
                if (activity is OfflineScreen) return
                wake.activityStopped()
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        app.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
                        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED))
                        wake.networkAvailable()
                }
            })
        // If the pack page (not MainActivity.onCreate) first created the store while a screen is already
        // started, count that screen now; its future onStop/onStart still drive the wake.
        val lifecycle = (host as? LifecycleOwner)?.lifecycle
        if (host is Activity && lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true)
            wake.activityStarted()
    }

    /** The installed pack that should supply the keyboard layout and typing model for the current choice. */
    fun activePack(context: Context, feedback: TypingPreferences,
                   speech: SpeechPreferences): InstalledPack? {
        val target = packTargetFor(feedback.chosenTyping, feedback.pinnedLayout, speech.spoken) ?: return null
        return of(context).installedForLanguage(target)
    }

    /** Whether the current typing language may autocorrect. Built-in languages never initialise the pack
     * store; an installed pack's `capabilities.autocorrect` gates it (false for Polish pl-1 until reviewed). */
    fun allowsAutocorrect(context: Context, language: String): Boolean {
        if (Spoken.matching(language) != null || DictationLanguage.matching(language)?.layout != null) return true
        return of(context).installedForLanguage(language)?.capabilities?.autocorrect ?: true
    }
}
