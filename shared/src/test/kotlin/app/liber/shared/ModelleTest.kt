package app.liber.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class ModelleTest {
    @Test
    fun ausEndungErkenntFormate() {
        assertEquals(BuchFormat.EPUB, BuchFormat.ausEndung("epub"))
        assertEquals(BuchFormat.CBR, BuchFormat.ausEndung("CBR"))
        assertEquals(BuchFormat.CBZ, BuchFormat.ausEndung("cbz"))
        assertEquals(BuchFormat.PDF, BuchFormat.ausEndung("pdf"))
        assertEquals(BuchFormat.ANDERES, BuchFormat.ausEndung(null))
        assertEquals(BuchFormat.ANDERES, BuchFormat.ausEndung("mobi"))
    }

    @Test
    fun fortschrittSetzenAltKompatibel() {
        val f = LiberJson.decodeFromString(
            FortschrittSetzen.serializer(), """{"anteil":0.4,"locator":null}""",
        )
        assertNull(f.sekunden)
        assertNull(f.dauer)
        assertNull(f.fertig)
    }

    @Test
    fun vonVornAltKompatibel() {
        val f = LiberJson.decodeFromString(
            FortschrittSetzen.serializer(), """{"anteil":0.4,"locator":null}""",
        )
        assertFalse(f.vonVorn)
    }

    @Test
    fun buchKurzRundreise() {
        val buch = BuchKurz("b1", "Titel", null, "Reihe", BuchFormat.EPUB, 1700000000000L, null)
        val json = LiberJson.encodeToString(BuchKurz.serializer(), buch)
        val zurueck = LiberJson.decodeFromString(BuchKurz.serializer(), json)
        assertEquals(buch, zurueck)
        assertNull(zurueck.fortschritt)
    }

    @Test
    fun anfordernOhneAngebotId() {
        val a = LiberJson.decodeFromString(
            AnfordernAnfrage.serializer(), """{"quelleId":"hardcover:1","art":"HOERBUCH"}""",
        )
        assertEquals(Art.HOERBUCH, a.art)
        assertNull(a.angebotId)
    }

    @Test
    fun anfrageOhneNochmalsFeldAltKompatibel() {
        val a = LiberJson.decodeFromString(
            Anfrage.serializer(),
            """{"id":1,"quelleId":"q:1","titel":"A","autoren":[],"art":"BUCH","stand":"FEHLGESCHLAGEN","fortschritt":null,"meldung":null,"buchId":null,"erstellt":1}""",
        )
        assertEquals(false, a.nochmalsMoeglich)
    }
}
