package ly.anoma.hex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** The follow-system fix: a stored light/dark wins over the system, and with no stored
 * choice the system setting decides (even if an app night mode was set on this app earlier). */
class ThemeChoiceTest {
    /** HEX040-VIS-001: picking Dark applies MODE_NIGHT_YES; picking System again must apply
     * follow-system, not leave the forced night mode in force. */
    @Test fun systemChoiceAppliesFollowSystemNotNothing() {
        assertEquals(android.app.UiModeManager.MODE_NIGHT_YES, ThemeChoice.nightModeFor(true))
        assertEquals(android.app.UiModeManager.MODE_NIGHT_NO, ThemeChoice.nightModeFor(false))
        assertEquals(android.app.UiModeManager.MODE_NIGHT_AUTO, ThemeChoice.nightModeFor(null))
        assertNotEquals(ThemeChoice.nightModeFor(null), ThemeChoice.nightModeFor(true))
    }

    @Test fun storedChoiceWinsSystemFillsIn() {
        assertEquals(true, ThemeChoice.effectiveDark(storedDark = true, systemDarkNow = false))
        assertEquals(false, ThemeChoice.effectiveDark(storedDark = false, systemDarkNow = true))
        assertEquals(true, ThemeChoice.effectiveDark(storedDark = null, systemDarkNow = true))
        assertEquals(false, ThemeChoice.effectiveDark(storedDark = null, systemDarkNow = false))
    }
}
