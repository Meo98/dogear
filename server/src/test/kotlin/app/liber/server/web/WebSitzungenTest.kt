package app.liber.server.web

import app.liber.server.anfrage.AnfrageDb
import java.nio.file.Files
import java.security.MessageDigest
import java.sql.DriverManager
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebSitzungenTest {

    private val pfad = Files.createTempDirectory("liber-web").resolve("liber.db")
    private val db = AnfrageDb(pfad)
    private var jetzt = 1_000_000_000L
    private val sitzungen = WebSitzungen(db, uhr = { jetzt })

    private val tag = 24 * 60 * 60 * 1000L

    @AfterTest
    fun schliessen() = db.close()

    /** Alle Spaltenwerte der Tabelle als Text, direkt aus SQLite (ohne Cache). */
    private fun tabelle(): List<List<String>> =
        DriverManager.getConnection("jdbc:sqlite:$pfad").use { c ->
            c.createStatement().use { st ->
                st.executeQuery("SELECT hash, abs_token, benutzer, erstellt, zuletzt FROM web_sitzung").use { rs ->
                    buildList { while (rs.next()) add((1..5).map { rs.getString(it) }) }
                }
            }
        }

    @Test
    fun anlegenUndAufloesen() {
        val id = sitzungen.anlegen("ABS-TOKEN-1", "leser")
        // 32 Byte base64url ohne Padding = 43 Zeichen.
        assertTrue(Regex("[A-Za-z0-9_-]{43}").matches(id), id)
        assertEquals(WebSitzung("ABS-TOKEN-1", "leser"), sitzungen.aufloesen(id))
        assertNull(sitzungen.aufloesen("unbekannt"))
        // Jede Sitzung bekommt eine eigene ID.
        assertNotEquals(id, sitzungen.anlegen("ABS-TOKEN-1", "leser"))
    }

    @Test
    fun speichertNurHash() {
        val id = sitzungen.anlegen("ABS-TOKEN-1", "leser")
        val zeilen = tabelle()
        assertEquals(1, zeilen.size)
        val erwartet = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
            .joinToString("") { "%02x".format(it) }
        assertEquals(erwartet, zeilen[0][0])
        assertTrue(zeilen.flatten().none { it.contains(id) }, "rohe Sitzungs-ID in der Tabelle")
        // Eine neue Instanz (ohne Cache) findet die Sitzung über den Hash.
        assertEquals(WebSitzung("ABS-TOKEN-1", "leser"), WebSitzungen(db, uhr = { jetzt }).aufloesen(id))
        // Der Hash selbst taugt nicht als Sitzungs-ID.
        assertNull(WebSitzungen(db, uhr = { jetzt }).aufloesen(erwartet))
    }

    @Test
    fun nach30TagenAbgelaufen() {
        val id = sitzungen.anlegen("ABS-TOKEN-1", "leser")
        assertEquals("leser", sitzungen.aufloesen(id)?.benutzer) // liegt jetzt im Cache
        jetzt += 30 * tag + 1
        // Ohne Cache (frische Instanz) und mit Cache: abgelaufen.
        assertNull(WebSitzungen(db, uhr = { jetzt }).aufloesen(id))
        assertNull(sitzungen.aufloesen(id))
        // Knapp vor der Grenze gilt sie noch.
        val id2 = sitzungen.anlegen("ABS-TOKEN-2", "leser")
        jetzt += 30 * tag - 1
        assertEquals("leser", WebSitzungen(db, uhr = { jetzt }).aufloesen(id2)?.benutzer)
        jetzt += 30 * tag + 1
        // Aufräumen beim nächsten Anlegen entfernt die Abgelaufenen.
        sitzungen.anlegen("ABS-TOKEN-3", "leser")
        assertEquals(listOf("ABS-TOKEN-3"), tabelle().map { it[1] })
    }

    @Test
    fun zuletztGleitet() {
        val id = sitzungen.anlegen("ABS-TOKEN-1", "leser")
        jetzt += 29 * tag
        assertEquals("leser", sitzungen.aufloesen(id)?.benutzer)
        assertEquals(jetzt.toString(), tabelle().single()[4])
        // Innerhalb einer Stunde kein weiterer Schreibzugriff.
        val gesetzt = jetzt
        jetzt += 30 * 60 * 1000L
        assertEquals("leser", WebSitzungen(db, uhr = { jetzt }).aufloesen(id)?.benutzer)
        assertEquals(gesetzt.toString(), tabelle().single()[4])
        // 29 + 2 Tage nach dem Anlegen, aber nur 2 Tage nach der letzten Nutzung: noch gültig.
        jetzt = gesetzt + 2 * tag
        assertEquals("leser", sitzungen.aufloesen(id)?.benutzer)
        assertFalse(tabelle().isEmpty())
    }

    @Test
    fun hoechstens90TageAbAnlegen() {
        val id = sitzungen.anlegen("ABS-TOKEN-1", "leser")
        // Alle 29 Tage benutzt: gleitend nie abgelaufen, aber nach 90 Tagen ab `erstellt` ist Schluss.
        repeat(3) {
            jetzt += 29 * tag
            assertEquals("leser", sitzungen.aufloesen(id)?.benutzer)
        }
        jetzt += 3 * tag - 1 // genau 90 Tage minus 1 ms
        assertEquals("leser", WebSitzungen(db, uhr = { jetzt }).aufloesen(id)?.benutzer)
        assertEquals("leser", sitzungen.aufloesen(id)?.benutzer) // liegt jetzt im Cache
        jetzt += 2
        // Mit Cache und ohne Cache (frische Instanz): abgelaufen.
        assertNull(sitzungen.aufloesen(id))
        assertNull(WebSitzungen(db, uhr = { jetzt }).aufloesen(id))
        // Aufräumen entfernt sie, obwohl `zuletzt` jung ist.
        sitzungen.aufraeumen()
        assertTrue(tabelle().isEmpty())
    }

    @Test
    fun beendenWaehrendLadenHinterlaesstKeinenCache() {
        val id = sitzungen.anlegen("ABS-TOKEN-1", "leser")
        var gestartet = false
        lateinit var abmelder: Thread
        lateinit var mitLuecke: WebSitzungen
        // Genau zwischen Datenbank-Lesen und Cache-Schreiben meldet sich ein anderer Thread ab.
        mitLuecke = WebSitzungen(db, uhr = { jetzt }, nachLaden = {
            if (!gestartet) {
                gestartet = true
                abmelder = Thread { mitLuecke.beenden(id) }.also { it.start() }
                Thread.sleep(200)
            }
        })
        mitLuecke.aufloesen(id) // darf die Sitzung noch sehen (vor dem Abmelden geladen)
        abmelder.join()
        assertTrue(tabelle().isEmpty())
        // Der Cache darf die beendete Sitzung nicht wieder aufleben lassen.
        assertNull(mitLuecke.aufloesen(id))
    }

    @Test
    fun beendenLoescht() {
        val id = sitzungen.anlegen("ABS-TOKEN-1", "leser")
        assertEquals("leser", sitzungen.aufloesen(id)?.benutzer) // liegt jetzt im Cache
        sitzungen.beenden(id)
        assertNull(sitzungen.aufloesen(id))
        assertTrue(tabelle().isEmpty())
    }
}
