package ly.anoma.hex.language

import android.content.Context
import java.io.File

/** Debug-build emulator inbox: a zip pushed into the app-private `files/language-packs-inbox/` with
 * `run-as` is installed through [DebugPackInstall], which verifies it exactly like a download and consumes
 * the file. No component or permission exposes this path to other apps. */
internal object PackDebug {
    fun installInbox(context: Context) {
        installInbox(LanguagePacks.of(context), File(context.filesDir, DebugPackInstall.INBOX_DIR))
    }

    internal fun installInbox(store: LanguagePackStore, inboxDir: File,
                              entries: List<CatalogueEntry> = LanguagePackCatalogue.bundled): PackResult? {
        if (!inboxDir.isDirectory) return null
        for (entry in entries) {
            val state = store.state(entry.id)
            if (state is PackState.Downloading || state is PackState.Installing ||
                state == PackState.WaitingForWifi) continue
            val file = DebugPackInstall.inboxZip(inboxDir, entry) ?: continue
            return DebugPackInstall.fromInbox(store, entry.id, file)
        }
        return null
    }
}
