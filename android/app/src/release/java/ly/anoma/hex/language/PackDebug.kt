package ly.anoma.hex.language

import android.content.Context

/** Release build: local pack installation is debug-only; the inbox file path does not exist in release. */
internal object PackDebug {
    fun installInbox(context: Context) = Unit
}
