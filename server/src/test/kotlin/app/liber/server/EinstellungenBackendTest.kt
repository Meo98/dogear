package app.liber.server

import app.liber.server.backend.BackendArt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Fix-Welle C: LIBER_BACKEND leer oder fehlend heisst nativ (E19), ein unbekannter Wert bricht den Start ab. */
class EinstellungenBackendTest {
    @Test
    fun unbekannterWertBrichtAb() {
        for (wert in listOf("native", "audiobookshelf", "nativ2", "a bs")) {
            val fehler = assertFailsWith<IllegalArgumentException> { Einstellungen.ausUmgebung(mapOf("LIBER_BACKEND" to wert)) }
            assertTrue(fehler.message!!.contains("LIBER_BACKEND"), fehler.message)
            assertTrue(fehler.message!!.contains("nativ") && fehler.message!!.contains("abs"), fehler.message)
        }
    }

    @Test
    fun leerOderFehlendBleibtNativ() {
        assertEquals(BackendArt.NATIV, Einstellungen.ausUmgebung(emptyMap()).backend)
        assertEquals(BackendArt.NATIV, Einstellungen.ausUmgebung(mapOf("LIBER_BACKEND" to "")).backend)
        assertEquals(BackendArt.NATIV, Einstellungen.ausUmgebung(mapOf("LIBER_BACKEND" to "  ")).backend)
        assertEquals(BackendArt.ABS, Einstellungen.ausUmgebung(mapOf("LIBER_BACKEND" to " Abs ")).backend)
    }
}
