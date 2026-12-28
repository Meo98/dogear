package app.liber.app.verwaltung

import app.liber.app.testBuch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AbgleichStartSpeichernTest {
    @Test
    fun `ueberstehtDrehen`() {
        // Das offene Blatt wird im gespeicherten Zustand abgelegt und danach gleich wiederhergestellt.
        val start = AbgleichStart(testBuch(7).copy(autor = "Anna «Ä» Muster"), 1_735_000_000_123)
        assertEquals(start, abgleichStartAusText(abgleichStartText(start)))
    }

    @Test
    fun `kaputterTextHeisstZu`() {
        assertNull(abgleichStartAusText("kein json"))
        assertNull(abgleichStartAusText("""{"stand":1}"""))
    }
}
