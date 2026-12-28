package app.liber.server.backend

import app.liber.server.abs.AbsFehler
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.Ich
import app.liber.server.bibliothek.Lesestand
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.lesen.Extraktion
import app.liber.server.bibliothek.scan.Scanner
import app.liber.shared.FortschrittSetzen
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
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

/** E19: Fortschritt der eigenen Bibliothek über ABS (Token des Aufrufers), lokal für Bücher ohne ABS-Gegenstück. */
class NativFortschritteTest {
    private val ordner: Path = Files.createTempDirectory("liber-fortschritt")
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val db = BibliothekDb(anfrageDb)
    private val buecherPfad: Path = Files.createDirectories(ordner.resolve("buecher"))
    private val abs = FakeAbs(
        benutzer = mapOf("TOKEN-ADA" to ("usr_ada" to "ada"), "TOKEN-BEA" to ("usr_bea" to "bea")),
        items = mapOf("li_abs" to "Mit Gegenstück"),
    )
    private var jetzt = 5_000L
    private val fortschritte = NativFortschritte(abs.client, db) { jetzt }

    /** Die native ID des Buchs ohne ABS-Gegenstück. */
    private val lokalId: String

    init {
        TestMedien.epub(buecherPfad.resolve("Mit Gegenstueck.epub"), titel = "Mit Gegenstück")
        TestMedien.epub(buecherPfad.resolve("Nur hier.epub"), titel = "Nur hier")
        val wurzel = db.wurzel(buecherPfad, WurzelArt.BUECHER)
        val quelle = AbsIdQuelle { listOf(AbsItemPfad("li_abs", buecherPfad.resolve("Mit Gegenstueck.epub").toString())) }
        runBlocking {
            Scanner(db, listOf(wurzel), Extraktion(), CoverAblage(ordner.resolve("state"), ordner.resolve("cache")), absIds = quelle, absWartenMs = 0)
                .vollscan()
        }
        lokalId = db.zeilen().single { it.buch.relPfad == "Nur hier.epub" }.buch.id
        assertEquals("li_abs", db.zeilen().single { it.buch.relPfad == "Mit Gegenstueck.epub" }.buch.id)
    }

    @AfterTest
    fun aufraeumen() {
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    private fun aufrufer(token: String) = Aufrufer(token) { t ->
        val (id, name) = mapOf("TOKEN-ADA" to ("usr_ada" to "ada"), "TOKEN-BEA" to ("usr_bea" to "bea"))[t]
            ?: throw AbsFehler(401, "abgelaufen")
        Ich(id, name)
    }

    private val ada = aufrufer("TOKEN-ADA")

    @Test
    fun schreibenUndLesenUeberAbs() = runBlocking {
        fortschritte.setzen(ada, "li_abs", FortschrittSetzen(anteil = 0.4, locator = """{"href":"k2"}"""))
        // Geschrieben mit dem Token des Aufrufers, nichts lokal.
        val (token, id, body) = abs.patches.single()
        assertEquals("TOKEN-ADA", token)
        assertEquals("li_abs", id)
        assertEquals(0.4, body["ebookProgress"]!!.jsonPrimitive.content.toDouble())
        assertNull(db.lokalerFortschritt("usr_ada", "li_abs"))
        val f = assertNotNull(fortschritte.von(ada, "li_abs"))
        assertEquals(0.4, f.anteil)
        assertEquals("""{"href":"k2"}""", f.locator)
        assertEquals(0.4, fortschritte.anteilFuerDetail(ada, "li_abs"))
        assertEquals(listOf("li_abs"), fortschritte.alle(ada).map { it.buchId })
        assertEquals(listOf("Mit Gegenstück"), fortschritte.weiter(ada).map { it.titel })
        // Ein anderes Konto sieht davon nichts.
        assertNull(fortschritte.von(aufrufer("TOKEN-BEA"), "li_abs"))
    }

    @Test
    fun ohneAbsGegenstueckLokal() = runBlocking {
        fortschritte.setzen(ada, lokalId, FortschrittSetzen(anteil = 0.25, locator = "L1"))
        // ABS kannte das Buch nicht (404): lokal gespeichert, für Ada.
        assertEquals(1, abs.patches.size)
        val l = assertNotNull(db.lokalerFortschritt("usr_ada", lokalId))
        assertEquals(Lesestand(lokalId, 0.25, "L1", false, null, null, 5_000L), l)
        assertNull(db.lokalerFortschritt("usr_bea", lokalId))
        // Ab jetzt bleibt das Buch lokal, ABS wird nicht mehr gefragt.
        jetzt = 6_000L
        fortschritte.setzen(ada, lokalId, FortschrittSetzen(anteil = 0.5, locator = "L2"))
        assertEquals(1, abs.patches.size)
        val f = assertNotNull(fortschritte.von(ada, lokalId))
        assertEquals(0.5, f.anteil)
        assertEquals("L2", f.locator)
        assertEquals(6_000L, f.aktualisiert)
        assertEquals(0.5, fortschritte.anteilFuerDetail(ada, lokalId))
        // Zusammen mit dem ABS-Fortschritt in «alle» und «Weiterlesen», zuletzt geändert zuerst.
        fortschritte.setzen(ada, "li_abs", FortschrittSetzen(anteil = 0.1, locator = null))
        assertEquals(setOf("li_abs", lokalId), fortschritte.alle(ada).map { it.buchId }.toSet())
        assertEquals(listOf("Nur hier", "Mit Gegenstück"), fortschritte.weiter(ada).map { it.titel })
        jetzt = 10_000_000L
        fortschritte.setzen(ada, lokalId, FortschrittSetzen(anteil = 1.0, locator = "L3", fertig = true))
        assertEquals(listOf("Mit Gegenstück"), fortschritte.weiter(ada).map { it.titel }, "fertig: nicht mehr in Weiterlesen")
        assertTrue(fortschritte.alle(ada).single { it.buchId == lokalId }.fertig)
        // Nach einem Neustart (neue Instanz) ist der lokale Stand noch da.
        assertEquals(1.0, NativFortschritte(abs.client, db).von(ada, lokalId)?.anteil)
    }

    @Test
    fun unbekanntesBuchNirgends() = runBlocking {
        assertFailsWith<NichtGefunden> { fortschritte.setzen(ada, "gibt-es-nicht", FortschrittSetzen(anteil = 0.1, locator = null)) }
        assertTrue(db.lokaleFortschritte("usr_ada").isEmpty())
    }

    @Test
    fun absKaputtSchreibtNichtsLokal() = runBlocking {
        abs.patchStatus = HttpStatusCode.InternalServerError
        val fehler = assertFailsWith<AbsFehler> { fortschritte.setzen(ada, lokalId, FortschrittSetzen(anteil = 0.3, locator = null)) }
        assertEquals(500, fehler.status)
        assertNull(db.lokalerFortschritt("usr_ada", lokalId))
    }

    @Test
    fun abgelaufenesTokenGehtWeiter() = runBlocking {
        val weg = aufrufer("TOKEN-WEG")
        assertEquals(401, assertFailsWith<AbsFehler> { fortschritte.von(weg, lokalId) }.status)
        assertEquals(401, assertFailsWith<AbsFehler> { fortschritte.anteilFuerDetail(weg, lokalId) }.status)
        assertEquals(401, assertFailsWith<AbsFehler> { fortschritte.setzen(weg, lokalId, FortschrittSetzen(0.1, null)) }.status)
    }

    @Test
    fun lokalNeuFertigUndGrenzen() {
        // Fertig heisst Anteil 1, wie ABS (progress 1 bei isFinished).
        assertEquals(1.0, lokalNeu(null, "b", FortschrittSetzen(anteil = 0.4, locator = null, fertig = true), 1).anteil)
        // Sekunden höchstens 1e7, Locator höchstens 4 KB (sonst 422).
        assertEquals(1e7, lokalNeu(null, "b", FortschrittSetzen(anteil = 0.1, locator = null, sekunden = 5e9, dauer = 0.0), 1).sekunden)
        assertEquals(4096, lokalNeu(null, "b", FortschrittSetzen(anteil = 0.1, locator = "x".repeat(4096)), 1).locator?.length)
        assertFailsWith<UngueltigeEingabe> { lokalNeu(null, "b", FortschrittSetzen(anteil = 0.1, locator = "x".repeat(4097)), 1) }
        // Mehrbyte-Zeichen zählen als Bytes.
        assertFailsWith<UngueltigeEingabe> { lokalNeu(null, "b", FortschrittSetzen(anteil = 0.1, locator = "ü".repeat(2049)), 1) }
    }

    @Test
    fun gleichzeitigesSetzenVerliertNichts() = runBlocking {
        fortschritte.setzen(ada, lokalId, FortschrittSetzen(anteil = 0.1, locator = "A"))
        // Fertig und eine spätere Position gleichzeitig: Fertig darf nicht verloren gehen.
        val jobs = (1..20).map { i ->
            async(Dispatchers.IO) {
                fortschritte.setzen(ada, lokalId, FortschrittSetzen(anteil = i / 100.0, locator = "P$i", fertig = if (i == 7) true else null))
            }
        }
        jobs.forEach { it.await() }
        assertTrue(assertNotNull(db.lokalerFortschritt("usr_ada", lokalId)).fertig)
    }

    @Test
    fun lokalNeuWieAbs() {
        // Hörbuch: Anteil aus Sekunden/Dauer, Locator bleibt.
        val audio = lokalNeu(null, "b", FortschrittSetzen(anteil = 0.9, locator = null, sekunden = 30.0, dauer = 120.0), 7)
        assertEquals(Lesestand("b", 0.25, null, false, null, 30.0, 7), audio)
        // Fertig bleibt bei einem normalen Setzen, mit dem ersten Fertig-Zeitpunkt.
        val fertig = lokalNeu(audio, "b", FortschrittSetzen(anteil = 1.0, locator = null, fertig = true), 8)
        assertEquals(Lesestand("b", 1.0, null, true, 8, 30.0, 8), fertig)
        val weiter = lokalNeu(fertig, "b", FortschrittSetzen(anteil = 0.5, locator = "X"), 9)
        assertTrue(weiter.fertig)
        assertEquals(8L, weiter.fertigAm)
        // «Von vorn» setzt alles zurück, auch fertig.
        val vorn = lokalNeu(weiter, "b", FortschrittSetzen(anteil = 0.7, locator = "Y", vonVorn = true), 10)
        assertEquals(Lesestand("b", 0.0, null, false, null, 0.0, 10), vorn)
        // Unsinnige Anteile werden begrenzt.
        assertEquals(1.0, lokalNeu(null, "b", FortschrittSetzen(anteil = 7.0, locator = null), 1).anteil)
        assertEquals(0.0, lokalNeu(null, "b", FortschrittSetzen(anteil = Double.NaN, locator = null), 1).anteil)
        assertFalse(lokalNeu(null, "b", FortschrittSetzen(anteil = 0.1, locator = null), 1).fertig)
    }
}
