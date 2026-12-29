package app.liber.server

import app.liber.server.backend.BackendArt
import app.liber.server.backend.KontenArt
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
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

    // Etappe 2 (E22): LIBER_KONTEN=abs|eigen, leer oder fehlend = abs, Unbekanntes bricht ab.
    @Test
    fun kontenVorgabeAbs() {
        assertEquals(KontenArt.ABS, Einstellungen.ausUmgebung(emptyMap()).konten)
        assertEquals(KontenArt.ABS, Einstellungen.ausUmgebung(mapOf("LIBER_KONTEN" to "")).konten)
        assertEquals(KontenArt.ABS, Einstellungen.ausUmgebung(mapOf("LIBER_KONTEN" to " ABS ")).konten)
    }

    @Test
    fun kontenEigen() {
        assertEquals(KontenArt.EIGEN, Einstellungen.ausUmgebung(mapOf("LIBER_KONTEN" to "Eigen")).konten)
    }

    @Test
    fun kontenUnbekanntBrichtAb() {
        val fehler = assertFailsWith<IllegalArgumentException> { Einstellungen.ausUmgebung(mapOf("LIBER_KONTEN" to "eigenn")) }
        assertEquals("LIBER_KONTEN «eigenn» unbekannt: erlaubt sind abs oder eigen", fehler.message)
    }

    @Test
    fun dateienAusUmgebung() {
        val e = Einstellungen.ausUmgebung(
            mapOf("LIBER_ERSTER_ADMIN_DATEI" to "/run/credentials/liber/admin", "GOOGLE_BOOKS_KEY_FILE" to "/run/credentials/liber/google"),
        )
        assertEquals(Paths.get("/run/credentials/liber/admin"), e.ersterAdminDatei)
        assertEquals(Paths.get("/run/credentials/liber/google"), e.googleBooksKeyDatei)
        val leer = Einstellungen.ausUmgebung(mapOf("LIBER_ERSTER_ADMIN_DATEI" to "", "GOOGLE_BOOKS_KEY_FILE" to " "))
        assertNull(leer.ersterAdminDatei)
        assertNull(leer.googleBooksKeyDatei)
        val ohne = Einstellungen.ausUmgebung(emptyMap())
        assertNull(ohne.ersterAdminDatei)
        assertNull(ohne.googleBooksKeyDatei)
    }
}
