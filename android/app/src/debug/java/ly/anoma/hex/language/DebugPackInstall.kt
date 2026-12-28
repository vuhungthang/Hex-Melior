package ly.anoma.hex.language

import android.content.Context
import java.io.File
import java.net.URL
import java.util.Locale

/**
 * Debug-only installation for language pack development and tests.
 *
 * This file lives only in `android/app/src/debug/java`: the release source set does not compile it, no main
 * code references it, and the store's `debug` constructor flag is `BuildConfig.DEBUG` (false in release), so
 * a release build has no reachable path to install from a local file or a loopback HTTP server. Release
 * downloads can only use the catalogue's HTTPS allowlisted address (none is configured yet).
 *
 * The tester's emulator path is a zip placed by `run-as` in the app-private
 * `files/language-packs-inbox/<id>-<version>.zip` (or `<id>.zip`); [PackDebug] picks it up on the Add a
 * language page and this object verifies it with the same pinned size, SHA-256 and archive limits as a
 * download, then consumes the file. No Android component is registered for it.
 */
internal object DebugPackInstall {
    const val INBOX_DIR = "language-packs-inbox"

    /** Debug builds: installs bundled pack [id] from a local zip, verifying its pinned size and SHA-256. */
    fun fromFile(context: Context, file: File, id: String = "pl"): PackResult =
        fromFile(LanguagePacks.of(context), id, file)

    /** Debug builds: installs bundled pack [id] from an http://127.0.0.1 or http://localhost URL (resumable). */
    fun fromLoopback(context: Context, url: String, id: String = "pl"): PackResult =
        fromLoopback(LanguagePacks.of(context), id, url)

    internal fun fromFile(store: LanguagePackStore, id: String, file: File): PackResult =
        store.debugInstallFile(id, file)

    /** The emulator inbox file for [entry]: `<id>-<version>.zip` first, else `<id>.zip`, or null. */
    internal fun inboxZip(inboxDir: File, entry: CatalogueEntry): File? {
        val versioned = File(inboxDir, "${entry.id}-${entry.version}.zip")
        if (versioned.isFile) return versioned
        return File(inboxDir, "${entry.id}.zip").takeIf { it.isFile }
    }

    /** Installs [file] through the same verification as a download and consumes the inbox file when the
     * background attempt finishes (success or failure). */
    internal fun fromInbox(store: LanguagePackStore, id: String, file: File): PackResult =
        store.debugInstallFile(id, file, consume = true)

    internal fun fromLoopback(store: LanguagePackStore, id: String, url: String): PackResult {
        val parsed = runCatching { URL(url) }.getOrNull() ?: return PackResult.Refused(PackError.UnsupportedHost)
        return store.debugInstallUrl(id, parsed, ::permitsLoopback)
    }

    /** Only clear-loopback HTTP on a port is allowed by the debug path (the production HTTPS allowlist never
     * accepts it). */
    internal fun permitsLoopback(target: URL): Boolean {
        val host = target.host.lowercase(Locale.ROOT)
        return target.protocol == "http" && target.userInfo == null && target.port > 0 &&
            (host == "127.0.0.1" || host == "localhost")
    }
}
