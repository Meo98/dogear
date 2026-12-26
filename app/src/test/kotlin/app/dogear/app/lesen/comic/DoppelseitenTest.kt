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

class SeitenAbbildungTest {
    private val hoch = (0 until 50).map { listOf(it) }
    private val quer = doppelseiten(50)

    @Test
    fun `gruppeVonSeiteFindetDieGruppeDerSeite`() {
        assertEquals(20, gruppeVonSeite(hoch, 20))
        assertEquals(10, gruppeVonSeite(quer, 20)) // [19,20]
        assertEquals(0, gruppeVonSeite(quer, 0))
        assertEquals(0, gruppeVonSeite(quer, 999)) // unbekannt → Anfang
    }

    @Test
    fun `neueSeiteBleibtInnerhalbDerGruppe`() {
        assertEquals(19, neueSeite(quer, 10, 19)) // liegt schon drin → unverändert
        assertEquals(20, neueSeite(quer, 10, 20))
        assertEquals(22, neueSeite(quer, 11, 20)) // weitergeblättert → letzte der Gruppe [21,22]
    }

    @Test
    fun `drehenBewegtDiePositionNicht`() {
        var seite = 3
        repeat(4) {
            seite = neueSeite(quer, gruppeVonSeite(quer, seite), seite) // hoch → quer
            seite = neueSeite(hoch, gruppeVonSeite(hoch, seite), seite) // quer → hoch
        }
        assertEquals(3, seite)
    }
}
