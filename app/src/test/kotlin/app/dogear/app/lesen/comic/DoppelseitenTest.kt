package app.dogear.app.lesen.comic

import kotlin.test.Test
import kotlin.test.assertEquals

class DoppelseitenTest {
    @Test
    fun `ungeradeAnzahl`() = assertEquals(listOf(listOf(0), listOf(1, 2), listOf(3, 4)), doppelseiten(5))

    @Test
    fun `geradeAnzahlLasstLetzteAllein`() =
        assertEquals(listOf(listOf(0), listOf(1, 2), listOf(3, 4), listOf(5)), doppelseiten(6))

    @Test
    fun `einzigeSeite`() = assertEquals(listOf(listOf(0)), doppelseiten(1))

    @Test
    fun `leer`() = assertEquals(emptyList(), doppelseiten(0))

    @Test
    fun `locatorUndAnteil`() {
        assertEquals("""{"typ":"comic","seite":7}""", comicLocator(7))
        assertEquals(0.5, comicAnteil(4, 10))
    }
}
