package ch.buecherei.shared

import kotlin.test.Test
import kotlin.test.assertEquals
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
    fun buchKurzRundreise() {
        val buch = BuchKurz("b1", "Titel", null, "Reihe", BuchFormat.EPUB, 1700000000000L, null)
        val json = BuecherJson.encodeToString(BuchKurz.serializer(), buch)
        val zurueck = BuecherJson.decodeFromString(BuchKurz.serializer(), json)
        assertEquals(buch, zurueck)
        assertNull(zurueck.fortschritt)
    }
}
