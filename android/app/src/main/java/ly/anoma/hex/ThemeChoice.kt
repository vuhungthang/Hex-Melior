package ly.anoma.hex

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.view.WindowInsetsController

/** The app itself: applies the stored light/dark choice (if any) through the platform night
 * mode before anything draws, in this process, so the app and the keyboard (same process)
 * show the same theme. */
class HexForkApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ThemeChoice.apply(this)
        // Start the emoji font loading now, so the picker's first frame already has glyphs
        // instead of an empty grid while it loads on first open.
        runCatching { androidx.emoji2.text.EmojiCompat.get() }
    }
}

/** Light/dark follows the system until the person taps the theme button on Home, Settings or
 * Chat; then their choice is stored (in the setup preferences, as "theme") and applies to the
 * keyboard as well. One source of truth: [effectiveDark] reads the stored choice, falling back
 * to the system's night mode. The platform night mode (UiModeManager, available from Android
 * 12, our minimum) plus a themed base context carry it into every activity and into the
 * keyboard service's views, including after recreate(), rotation and system theme changes. */
internal object ThemeChoice {
    private const val KEY = "theme"

    /** True for dark, false for light, null to follow the system. */
    fun stored(context: Context): Boolean? = when (context.getSharedPreferences("setup", Context.MODE_PRIVATE)
        .getString(KEY, null)) {
        "dark" -> true
        "light" -> false
        else -> null
    }

    fun effectiveDark(context: Context): Boolean = effectiveDark(stored(context), systemDark(context))

    /** The stored choice wins; with none stored, the system setting decides. Pure, for the tests. */
    internal fun effectiveDark(storedDark: Boolean?, systemDarkNow: Boolean): Boolean = storedDark ?: systemDarkNow

    fun systemDark(context: Context): Boolean =
        // The system resources, not this app's: a night mode set on the app earlier (see
        // [apply]) persists in its own configuration after the stored choice is gone, and
        // must not be mistaken for the system setting.
        (android.content.res.Resources.getSystem().configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /** Stores the opposite of what shows now, applies it, and returns the new effective darkness. */
    fun toggle(context: Context): Boolean {
        val dark = !effectiveDark(context)
        context.getSharedPreferences("setup", Context.MODE_PRIVATE).edit()
            .putString(KEY, if (dark) "dark" else "light").commit()
        apply(context)
        return dark
    }

    /** The platform night mode for a stored choice: forced dark or light, or follow the system
     * when nothing is stored. The follow-system case must be applied too, not skipped: a night
     * mode forced earlier in this process (Dark picked, then System chosen again) otherwise
     * stays in force and the theme never returns to the system (HEX040-VIS-001). Pure. */
    internal fun nightModeFor(storedDark: Boolean?): Int = when (storedDark) {
        true -> android.app.UiModeManager.MODE_NIGHT_YES
        false -> android.app.UiModeManager.MODE_NIGHT_NO
        null -> android.app.UiModeManager.MODE_NIGHT_AUTO
    }

    /** Applies the stored choice as the application's night mode (see [nightModeFor]); idempotent and safe to call
     * on every creation path (application, activities, the keyboard service). Nothing stored
     * applies follow-the-system, clearing any mode forced earlier in the process. */
    fun apply(context: Context) {
        val mode = nightModeFor(stored(context))
        runCatching {
            context.getSystemService(android.app.UiModeManager::class.java)?.setApplicationNightMode(mode)
        }
    }

    /** Sets the status and navigation bar icon appearance for the theme showing now: dark icons
     * on a light theme, light icons on a dark one. Edge-to-edge's automatic style is captured
     * when the window is made (before a stored choice is applied, and lost across recreations),
     * so callers apply this on every resume and theme change instead of trusting it. */
    fun applySystemBars(activity: Activity) {
        fun apply() {
            val controller = activity.window?.insetsController ?: return
            val flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            controller.setSystemBarsAppearance(if (effectiveDark(activity)) 0 else flags, flags)
        }
        // The controller only exists once the window is attached; retry after this frame.
        if (activity.window?.insetsController != null) apply()
        else activity.window?.decorView?.post { apply() }
    }

    /** A context whose resources resolve night-qualified colours for [effectiveDark]: the stored
     * choice when there is one, else the base context as it is. For attachBaseContext and for
     * views built in a long-lived service whose own configuration may lag the choice. */
    fun configuredContext(base: Context): Context {
        val dark = effectiveDark(base)
        val resources = base.resources
        val config = Configuration(resources.configuration)
        val night = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        if ((config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == night) return base
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        return base.createConfigurationContext(config)
    }
}
