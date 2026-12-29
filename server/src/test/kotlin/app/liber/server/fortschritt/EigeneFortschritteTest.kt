package app.liber.server.fortschritt

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.NichtAngemeldet
import app.liber.server.backend.NichtGefunden
import app.liber.server.backend.UngueltigeEingabe
import app.liber.server.backend.ZuVieleVersuche
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.BuchZeile
import app.liber.server.bibliothek.FtsText
import app.liber.server.bibliothek.Ich
import app.liber.server.bibliothek.Lesestand
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.konten.KontenDb
import app.liber.server.konten.KontoTyp
import app.liber.server.konten.Rechte
import app.liber.server.vorschlag.verlauf
import app.liber.shared.BuchFormat
import app.liber.shared.FortschrittSetzen
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Entscheid 10: Libers eigener Fortschritt in `fortschritt`, Serveruhr, Nachtrag aus `fortschritt_lokal`. */
class EigeneFortschritteTest {
    private val ordner: Path = Files.createTempDirectory("liber-eigener-fortschritt")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val bib = BibliothekDb(anfrageDb)
    private val konten = KontenDb(anfrageDb, uhr = { 1_000L })
    private val db = FortschrittDb(anfrageDb)

    /** Serveruhr; die Gerätezeit kommt im Protokoll nicht vor. */
    private var jetzt = 10_000_000L
    private val fortschritte = EigeneFortschritte(db, bib) { jetzt }

    private val buch1 = "0f8e2a64-1111-4c1e-9d55-000000000001"
    private val buch2 = "0f8e2a64-2222-4c1e-9d55-000000000002"
    private val leser1Id = konten.anlegen("leser1", "hash-leser1", KontoTyp.NORMAL, Rechte.KEINE).id
    private val leser2Id = konten.anlegen("leser2", "hash-leser2", KontoTyp.NORMAL, Rechte.KEINE).id
    private val leser1 = Aufrufer("TOKEN-LESER1") { Ich(leser1Id, "leser1") }
    private val leser2 = Aufrufer("TOKEN-LESER2") { Ich(leser2Id, "leser2") }

    init {
        val w = bib.wurzel(ordner.resolve("buecher"), WurzelArt.BUECHER)
        for ((id, format) in listOf(buch1 to BuchFormat.EPUB, buch2 to BuchFormat.HOERBUCH)) {
            val b = Buch(
                id = id, titel = "Erfundenes Buch $id", untertitel = null, autoren = listOf("Erika Muster"),
                sprecher = emptyList(), reihen = emptyList(), format = format, hinzugefuegt = 1000, geaendert = 1000,
                dauer = if (format == BuchFormat.HOERBUCH) 1000.0 else null, groesse = 1, beschreibung = null, isbn = null,
                genres = emptyList(), gruppe = w.id.toString(), relPfad = "$id.bin", fehlt = false, ungueltig = false,
            )
            val z = BuchZeile(
                buch = b, wurzelId = w.id, istDatei = true, dev = null, ino = null, fingerprint = null,
                beschreibungHtml = null, asin = null, sprache = null, verlag = null, jahr = null, tags = emptyList(),
                cover = null, coverHash = null, gescannt = 1000, fehltSeit = null, vonHand = emptySet(),
            )
            bib.speichern(z, emptyList(), null, null, FtsText(b.titel, "", "", ""))
        }
    }

    @AfterTest
    fun aufraeumen() {
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    private fun begonnen(benutzer: String, buch: String): Long? = synchronized(anfrageDb) {
        anfrageDb.verbindung.prepareStatement("SELECT begonnen FROM fortschritt WHERE benutzer = ? AND buch = ?").use { ps ->
            ps.setString(1, benutzer); ps.setString(2, buch)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else null }
        }
    }

    @Test
    fun fertigNurAusdruecklich() = runBlocking {
        fortschritte.setzen(leser1, buch1, FortschrittSetzen(anteil = 0.9, locator = "a", fertig = true))
        val fertig = assertNotNull(db.von(leser1Id, buch1))
        assertTrue(fertig.fertig)
        assertEquals(1.0, fertig.anteil)
        assertEquals(jetzt, fertig.fertigAm)

        jetzt += 60_000
        fortschritte.setzen(leser1, buch1, FortschrittSetzen(anteil = 0.4, locator = "b", fertig = null))
        val danach = assertNotNull(db.von(leser1Id, buch1))
        assertTrue(danach.fertig, "ein normales Setzen löscht «fertig» nie")
        assertEquals(fertig.fertigAm, danach.fertigAm, "fertigAm bleibt")
        assertEquals("b", danach.locator)

        jetzt += 60_000
        fortschritte.setzen(leser1, buch1, FortschrittSetzen(anteil = 0.0, locator = null, vonVorn = true))
        val vorn = assertNotNull(db.von(leser1Id, buch1))
        assertEquals(0.0, vorn.anteil)
        assertFalse(vorn.fertig)
        assertNull(vorn.fertigAm)
    }

    @Test
    fun hoerbuchAutoFertigAmEnde() = runBlocking {
        fortschritte.setzen(leser1, buch2, FortschrittSetzen(anteil = 0.0, locator = null, sekunden = 995.0, dauer = 1000.0))
        val ende = assertNotNull(db.von(leser1Id, buch2))
        assertTrue(ende.fertig, "Rest 5 s < 10 s: fertig")
        assertEquals(1.0, ende.anteil)
        assertEquals(jetzt, ende.fertigAm)

        jetzt += 1000
        fortschritte.setzen(leser1, buch2, FortschrittSetzen(anteil = 0.0, locator = null, sekunden = 10.0, dauer = 1000.0))
        val zurueck = assertNotNull(db.von(leser1Id, buch2))
        assertTrue(zurueck.fertig, "kein automatisches «wieder unfertig»")
        assertEquals(ende.fertigAm, zurueck.fertigAm)
        assertEquals(10.0, zurueck.sekunden)

        // Frisches Buch (anderer Leser): Rest 11 s ist noch nicht das Ende.
        fortschritte.setzen(leser2, buch2, FortschrittSetzen(anteil = 0.0, locator = null, sekunden = 989.0, dauer = 1000.0))
        val fast = assertNotNull(db.von(leser2Id, buch2))
        assertFalse(fast.fertig)
        assertNull(fast.fertigAm)
        assertEquals(0.989, fast.anteil, 1e-9)
    }

    @Test
    fun onlineRueckwaertsGehtDurch() = runBlocking {
        fortschritte.setzen(leser1, buch1, FortschrittSetzen(anteil = 0.8, locator = "weit"))
        jetzt += 1000
        fortschritte.setzen(leser1, buch1, FortschrittSetzen(anteil = 0.3, locator = "zurueck"))
        val f = assertNotNull(fortschritte.von(leser1, buch1))
        assertEquals(0.3, f.anteil)
        assertEquals("zurueck", f.locator)
        assertEquals(0.3, fortschritte.anteilFuerDetail(leser1, buch1))
    }

    @Test
    fun serveruhrUndMonoton() = runBlocking {
        fortschritte.setzen(leser1, buch1, FortschrittSetzen(anteil = 0.1, locator = null))
        val erst = assertNotNull(db.von(leser1Id, buch1)).aktualisiert
        assertEquals(jetzt, erst)
        // Gleiche Serverzeit: trotzdem streng wachsend.
        fortschritte.setzen(leser1, buch1, FortschrittSetzen(anteil = 0.2, locator = null))
        assertEquals(erst + 1, assertNotNull(db.von(leser1Id, buch1)).aktualisiert)
        // Serveruhr springt zurück: wächst trotzdem.
        jetzt -= 5000
        fortschritte.setzen(leser1, buch1, FortschrittSetzen(anteil = 0.3, locator = null))
        assertEquals(erst + 2, assertNotNull(db.von(leser1Id, buch1)).aktualisiert)
        assertEquals(begonnen(leser1Id, buch1), erst, "begonnen wird einmal gesetzt")
    }

    @Test
    fun uhrabweichungEinsStunde() = runBlocking {
        val stunde = 3_600_000L
        // Gerät A geht eine Stunde vor, Gerät B eine Stunde nach. Die Gerätezeit steckt nur hier im Testablauf:
        // FortschrittSetzen hat kein Zeitfeld, also kann sie den Server nicht erreichen.
        val geraetA = { jetzt + stunde }
        val geraetB = { jetzt - stunde }
        assertTrue(geraetA() - geraetB() == 2 * stunde)

        fortschritte.setzen(leser1, buch1, FortschrittSetzen(anteil = 0.5, locator = "a"))
        val serverA = jetzt
        jetzt += 1000
        fortschritte.setzen(leser1, buch2, FortschrittSetzen(anteil = 0.0, locator = null, sekunden = 100.0, dauer = 1000.0))
        val serverB = jetzt

        assertEquals(serverA, assertNotNull(db.von(leser1Id, buch1)).aktualisiert, "Serveruhr, nicht Gerät A (+1 h)")
        assertEquals(serverB, assertNotNull(db.von(leser1Id, buch2)).aktualisiert, "Serveruhr, nicht Gerät B (−1 h)")
        // «Weiter» folgt der Serverzeit: B schrieb zuletzt, obwohl seine Uhr zwei Stunden hinter A liegt.
        assertEquals(listOf(buch2, buch1), fortschritte.weiter(leser1).map { it.id })
        assertEquals(serverB, assertNotNull(fortschritte.von(leser1, buch2)).aktualisiert)
    }

    @Test
    fun weiterUndVerlauf() = runBlocking {
        fortschritte.setzen(leser1, buch1, FortschrittSetzen(anteil = 0.2, locator = "x"))
        jetzt += 1000
        fortschritte.setzen(leser1, buch2, FortschrittSetzen(anteil = 0.0, locator = null, sekunden = 999.0, dauer = 1000.0))
        val fertigAm = jetzt

        assertEquals(listOf(buch1), fortschritte.weiter(leser1).map { it.id }, "nur angefangen und nicht fertig")
        val alle = fortschritte.alle(leser1)
        assertEquals(listOf(buch2, buch1), alle.map { it.buchId }, "neueste zuerst")
        val v = verlauf(bib.alle(), alle)
        assertEquals(listOf(buch2, buch1), v.map { it.buch.id })
        assertEquals(fertigAm, v.first().fertigAm)
        assertNull(v.last().fertigAm)

        // Null-Stand (von vorn) zählt nicht als angefangen.
        jetzt += 1000
        fortschritte.setzen(leser1, buch1, FortschrittSetzen(anteil = 0.0, locator = null, vonVorn = true))
        assertEquals(emptyList(), fortschritte.weiter(leser1).map { it.id })
    }

    @Test
    fun andererBenutzerSiehtNichts() = runBlocking {
        fortschritte.setzen(leser1, buch1, FortschrittSetzen(anteil = 0.6, locator = "geheim"))
        assertEquals(emptyList(), fortschritte.alle(leser2))
        assertEquals(emptyList(), fortschritte.weiter(leser2))
        assertNull(fortschritte.von(leser2, buch1))
        assertNull(fortschritte.anteilFuerDetail(leser2, buch1))
        assertEquals(1, fortschritte.alle(leser1).size)
    }

    @Test
    fun unbekanntesBuchNichtGefunden() = runBlocking {
        assertFailsWith<NichtGefunden> {
            fortschritte.setzen(leser1, "0f8e2a64-9999-4c1e-9d55-000000000009", FortschrittSetzen(anteil = 0.1, locator = null))
        }
        assertEquals(emptyList(), fortschritte.alle(leser1))
    }

    @Test
    fun anmeldefehlerGehenWeiter() = runBlocking {
        // Unter eigenen Konten wirft ich() selbst; nichts darf das zu «kein Fortschritt» machen.
        val abgelaufen = Aufrufer("TOKEN-ALT") { throw NichtAngemeldet() }
        val gebremst = Aufrufer("TOKEN-VIEL") { throw ZuVieleVersuche(99) }
        for (a in listOf(abgelaufen, gebremst)) {
            val erwartet = if (a === abgelaufen) NichtAngemeldet::class else ZuVieleVersuche::class
            assertEquals(erwartet, runCatching { fortschritte.alle(a) }.exceptionOrNull()?.let { it::class })
            assertEquals(erwartet, runCatching { fortschritte.weiter(a) }.exceptionOrNull()?.let { it::class })
            assertEquals(erwartet, runCatching { fortschritte.von(a, buch1) }.exceptionOrNull()?.let { it::class })
            assertEquals(erwartet, runCatching { fortschritte.anteilFuerDetail(a, buch1) }.exceptionOrNull()?.let { it::class })
            assertEquals(
                erwartet,
                runCatching { fortschritte.setzen(a, buch1, FortschrittSetzen(anteil = 0.1, locator = null)) }.exceptionOrNull()?.let { it::class },
            )
        }
    }

    @Test
    fun lokaleNachtragen() {
        // leser1/buch1: nur lokal → wird kopiert.
        bib.lokalSetzen(leser1Id, Lesestand(buch1, 0.4, "lok", fertig = false, fertigAm = null, sekunden = null, aktualisiert = 5000))
        // Unbekannter Benutzer (ABS-UUID ohne Konto) → bleibt nur lokal.
        bib.lokalSetzen("fremd-uuid", Lesestand(buch1, 0.7, null, fertig = false, fertigAm = null, sekunden = null, aktualisiert = 6000))
        // leser1/buch2: `fortschritt` ist neuer → bleibt.
        bib.lokalSetzen(leser1Id, Lesestand(buch2, 0.1, null, fertig = false, fertigAm = null, sekunden = 100.0, aktualisiert = 4000))
        jetzt = 9000
        runBlocking {
            fortschritte.setzen(leser1, buch2, FortschrittSetzen(anteil = 0.0, locator = null, sekunden = 500.0, dauer = 1000.0))
        }

        assertEquals(1, db.lokaleNachtragen())

        val kopiert = assertNotNull(db.von(leser1Id, buch1))
        assertEquals(Lesestand(buch1, 0.4, "lok", false, null, null, 5000), kopiert)
        assertEquals(5000L, begonnen(leser1Id, buch1), "begonnen = aktualisiert der lokalen Zeile")
        assertNotNull(bib.lokalerFortschritt(leser1Id, buch1), "Quelle bleibt stehen (kopieren, nicht verschieben)")
        assertNotNull(bib.lokalerFortschritt("fremd-uuid", buch1))
        assertEquals(500.0, assertNotNull(db.von(leser1Id, buch2)).sekunden, "neuerer eigener Stand bleibt")
        assertEquals(9000L, assertNotNull(db.von(leser1Id, buch2)).aktualisiert)
        assertEquals(1, db.alle(leser1Id).count { it.buchId == buch1 })

        assertEquals(0, db.lokaleNachtragen(), "zweiter Aufruf kopiert nichts")

        // Ist die lokale Zeile neuer als die eigene, gewinnt sie.
        bib.lokalSetzen(leser1Id, Lesestand(buch1, 0.6, "neu", fertig = false, fertigAm = null, sekunden = null, aktualisiert = 7000))
        assertEquals(1, db.lokaleNachtragen())
        assertEquals("neu", assertNotNull(db.von(leser1Id, buch1)).locator)
        assertEquals(5000L, begonnen(leser1Id, buch1), "begonnen bleibt beim Nachführen")
    }

    @Test
    fun locatorZuLang422() = runBlocking {
        val lang = "x".repeat(4097)
        assertFailsWith<UngueltigeEingabe> { fortschritte.setzen(leser1, buch1, FortschrittSetzen(anteil = 0.1, locator = lang)) }
        assertNull(db.von(leser1Id, buch1))
        // Genau an der Grenze geht es noch.
        fortschritte.setzen(leser1, buch1, FortschrittSetzen(anteil = 0.1, locator = "x".repeat(4096)))
        assertEquals(4096, assertNotNull(db.von(leser1Id, buch1)).locator?.length)
    }
}
