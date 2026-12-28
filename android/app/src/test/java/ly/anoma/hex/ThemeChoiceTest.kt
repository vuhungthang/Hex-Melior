package ly.anoma.hex

import org.junit.Assert.assertEquals
import org.junit.Test

/** The follow-system fix: a stored light/dark wins over the system, and with no stored
 * choice the system setting decides (even if an app night mode was set on this app earlier). */
class ThemeChoiceTest {
    @Test fun storedChoiceWinsSystemFillsIn() {
        assertEquals(true, ThemeChoice.effectiveDark(storedDark = true, systemDarkNow = false))
        assertEquals(false, ThemeChoice.effectiveDark(storedDark = false, systemDarkNow = true))
        assertEquals(true, ThemeChoice.effectiveDark(storedDark = null, systemDarkNow = true))
        assertEquals(false, ThemeChoice.effectiveDark(storedDark = null, systemDarkNow = false))
    }
}
