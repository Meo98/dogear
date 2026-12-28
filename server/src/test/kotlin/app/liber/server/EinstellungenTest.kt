package app.liber.server

import app.liber.server.backend.BackendArt
import java.nio.file.Paths
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EinstellungenTest {

    @Test
    fun portAusLiberPort() {
        assertEquals(9001, Einstellungen.ausUmgebung(mapOf("LIBER_PORT" to "9001", "DOGEAR_PORT" to "9002")).port)
    }

    @Test
    fun alterNameDogearPortGiltWeiter() {
        assertEquals(9002, Einstellungen.ausUmgebung(mapOf("DOGEAR_PORT" to "9002")).port)
    }

    @Test
    fun ohnePortVorgabe8095() {
        assertEquals(8095, Einstellungen.ausUmgebung(emptyMap()).port)
    }

    @Test
    fun liberOriginAlsListe() {
        assertEquals(emptySet(), Einstellungen.ausUmgebung(emptyMap()).webOrigins)
        assertEquals(
            setOf("https://liber.test:8924", "https://zweit.test"),
            Einstellungen.ausUmgebung(mapOf("LIBER_ORIGIN" to " https://liber.test:8924/ ,https://zweit.test,, ")).webOrigins,
        )
    }

    private fun absWeb(wert: String?): String? =
        Einstellungen.ausUmgebung(if (wert == null) emptyMap() else mapOf("ABS_WEB_URL" to wert)).absWebUrl

    @Test
    fun absWebUrlNurHttpsOhneQuery() {
        assertNull(absWeb(null))
        assertNull(absWeb(""))
        assertNull(absWeb("   "))
        assertEquals("https://abs.example:8922/audiobookshelf", absWeb("https://abs.example:8922/audiobookshelf/"))
        assertEquals("https://abs.example", absWeb(" https://abs.example/ "))
        assertEquals("https://abs.example", absWeb("https://abs.example"))
        // Kein http ausserhalb von localhost, keine anderen Schemata, nichts Relatives.
        assertNull(absWeb("http://abs.example/audiobookshelf"))
        assertNull(absWeb("javascript:alert(1)"))
        assertNull(absWeb("ftp://abs.example/"))
        assertNull(absWeb("/audiobookshelf"))
        assertNull(absWeb("abs.example/audiobookshelf"))
        assertNull(absWeb("https:///nur-pfad"))
        // Ohne Query und Fragment, ohne Zugangsdaten in der URL.
        assertNull(absWeb("https://abs.example/audiobookshelf?x=1"))
        assertNull(absWeb("https://abs.example/audiobookshelf#oben"))
        assertNull(absWeb("https://benutzer:geheim@abs.example/"))
        assertNull(absWeb("https://abs .example/"))
    }

    @Test
    fun absWebUrlLocalhostHttpErlaubt() {
        assertEquals("http://localhost:13378/audiobookshelf", absWeb("http://localhost:13378/audiobookshelf/"))
        assertEquals("http://127.0.0.1:13378", absWeb("http://127.0.0.1:13378"))
        assertEquals("HTTP://LOCALHOST:13378", absWeb("HTTP://LOCALHOST:13378/"))
        assertNull(absWeb("http://localhost.example/"))
        assertNull(absWeb("http://127.0.0.2/"))
    }

    @Test
    fun nurLesenAusUmgebung() {
        assertFalse(Einstellungen.ausUmgebung(emptyMap()).verwaltungNurLesen)
        assertTrue(Einstellungen.ausUmgebung(mapOf("VERWALTUNG_NUR_LESEN" to "1")).verwaltungNurLesen)
        assertFalse(Einstellungen.ausUmgebung(mapOf("VERWALTUNG_NUR_LESEN" to "0")).verwaltungNurLesen)
        assertFalse(Einstellungen.ausUmgebung(mapOf("VERWALTUNG_NUR_LESEN" to "ja")).verwaltungNurLesen)
    }

    @Test
    fun backendVorgabeNativ() {
        assertEquals(BackendArt.NATIV, Einstellungen.ausUmgebung(emptyMap()).backend)
        assertEquals(BackendArt.NATIV, Einstellungen(0, "http://abs.test", Paths.get("/m"), Paths.get("/c")).backend)
    }

    @Test
    fun backendNativ() {
        assertEquals(BackendArt.NATIV, Einstellungen.ausUmgebung(mapOf("LIBER_BACKEND" to "nativ")).backend)
        assertEquals(BackendArt.NATIV, Einstellungen.ausUmgebung(mapOf("LIBER_BACKEND" to " NATIV ")).backend)
    }

    @Test
    fun backendAbsAusdruecklich() {
        assertEquals(BackendArt.ABS, Einstellungen.ausUmgebung(mapOf("LIBER_BACKEND" to "abs")).backend)
        assertEquals(BackendArt.ABS, Einstellungen.ausUmgebung(mapOf("LIBER_BACKEND" to " ABS ")).backend)
    }

    @Test
    fun backendUnbekanntOderLeerWirdNativ() {
        assertEquals(BackendArt.NATIV, Einstellungen.ausUmgebung(mapOf("LIBER_BACKEND" to "native")).backend)
        assertEquals(BackendArt.NATIV, Einstellungen.ausUmgebung(mapOf("LIBER_BACKEND" to "audiobookshelf")).backend)
        assertEquals(BackendArt.NATIV, Einstellungen.ausUmgebung(mapOf("LIBER_BACKEND" to "")).backend)
        assertEquals(BackendArt.NATIV, Einstellungen.ausUmgebung(mapOf("LIBER_BACKEND" to "  ")).backend)
    }

    @Test
    fun schattenNurBeiEins() {
        assertFalse(Einstellungen.ausUmgebung(emptyMap()).schatten)
        assertTrue(Einstellungen.ausUmgebung(mapOf("LIBER_SCHATTEN" to "1")).schatten)
        assertFalse(Einstellungen.ausUmgebung(mapOf("LIBER_SCHATTEN" to "0")).schatten)
        assertFalse(Einstellungen.ausUmgebung(mapOf("LIBER_SCHATTEN" to "ja")).schatten)
    }

    @Test
    fun wurzelnAusMedienDir() {
        val e = Einstellungen.ausUmgebung(mapOf("MEDIEN_DIR" to "/daten/medien"))
        assertEquals(Paths.get("/daten/medien/buecher"), e.buecherDir)
        assertEquals(Paths.get("/daten/medien/hoerbuecher"), e.hoerbuecherDir)
        val vorgabe = Einstellungen.ausUmgebung(emptyMap())
        assertEquals(Paths.get("/srv/medien/buecher"), vorgabe.buecherDir)
        assertEquals(Paths.get("/srv/medien/hoerbuecher"), vorgabe.hoerbuecherDir)
        val direkt = Einstellungen(0, "http://abs.test", Paths.get("/m"), Paths.get("/c"))
        assertEquals(Paths.get("/m/buecher"), direkt.buecherDir)
        assertEquals(Paths.get("/m/hoerbuecher"), direkt.hoerbuecherDir)
    }

    @Test
    fun wurzelnEigeneWerte() {
        val e = Einstellungen.ausUmgebung(
            mapOf("MEDIEN_DIR" to "/m", "BUECHER_DIR" to "/m/lesen", "HOERBUECHER_DIR" to "/m/hoeren"),
        )
        assertEquals(Paths.get("/m/lesen"), e.buecherDir)
        assertEquals(Paths.get("/m/hoeren"), e.hoerbuecherDir)
        // Leer zählt als nicht gesetzt.
        assertEquals(Paths.get("/m/buecher"), Einstellungen.ausUmgebung(mapOf("MEDIEN_DIR" to "/m", "BUECHER_DIR" to " ")).buecherDir)
    }

    @Test
    fun scanZeitUngueltigVorgabe() {
        assertEquals(LocalTime.of(3, 30), Einstellungen.ausUmgebung(emptyMap()).scanZeit)
        assertEquals(LocalTime.of(4, 15), Einstellungen.ausUmgebung(mapOf("LIBER_SCAN_ZEIT" to "04:15")).scanZeit)
        for (falsch in listOf("25:00", "3 Uhr", "", "03:60", "-1:00")) {
            assertEquals(LocalTime.of(3, 30), Einstellungen.ausUmgebung(mapOf("LIBER_SCAN_ZEIT" to falsch)).scanZeit, falsch)
        }
    }
}
