package app.liber.server.bibliothek

import app.liber.server.Einstellungen
import app.liber.server.anfrage.AnfrageDb
import app.liber.shared.AnfrageStand
import app.liber.server.backend.Backend
import app.liber.server.backend.BackendArt
import app.liber.server.backend.Fortschritte
import app.liber.server.backend.KontoZugang
import app.liber.server.backend.NichtVerfuegbar
import app.liber.server.bibliothek.lesen.Extraktion
import app.liber.server.bibliothek.scan.Scanner
import app.liber.server.bibliothek.scan.Watcher
import app.liber.server.fortschritt.FortschrittDb
import app.liber.server.konten.Anmeldebremse
import app.liber.server.konten.EigeneKonten
import app.liber.server.konten.KontenDb
import app.liber.server.konten.KontoTyp
import app.liber.server.konten.Passwoerter
import app.liber.server.konten.Rechte
import app.liber.server.lesen.PfadVerboten
import app.liber.server.liber
import app.liber.server.quelle.ShelfmarkClient
import app.liber.server.web.WebSitzungen
import app.liber.shared.Art
import app.liber.shared.Fehler
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import app.liber.shared.LiberJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeFalse
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.listDirectoryEntries
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Löschen mit Dateien unter eigenen Konten (Task 13, Entscheid 16): Papierkorb, Pfadprüfung, keine Symlinks. */
class LoeschenTest {

    private val ordner: Path = Files.createTempDirectory("liber-loeschen")
    private val medien: Path = Files.createDirectories(ordner.resolve("medien"))
    private val buecherPfad: Path = Files.createDirectories(medien.resolve("buecher"))
    private val hoerPfad: Path = Files.createDirectories(medien.resolve("hoerbuecher"))

    /** Liegt ausserhalb jeder Wurzel: darf nie angefasst werden. */
    private val aussen: Path = Files.createDirectories(ordner.resolve("aussen"))
    private val wichtig: Path = Files.writeString(aussen.resolve("wichtig.txt"), "bleibt")

    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val bibDb = BibliothekDb(anfrageDb)
    private val wurzeln = listOf(bibDb.wurzel(buecherPfad, WurzelArt.BUECHER), bibDb.wurzel(hoerPfad, WurzelArt.HOERBUECHER))
    private val ablage = CoverAblage(ordner.resolve("state"), ordner.resolve("cache"))
    private val scanner = Scanner(bibDb, wurzeln, Extraktion(), ablage, eigeneRegeln = true)
    private val einst = Einstellungen(0, "http://abs.test", medien, ordner.resolve("cache"))

    private val kontenDb = KontenDb(anfrageDb)

    /** Billig statt Argon2: «Hash» ist `ok:<passwort>`. */
    private class BilligePasswoerter : Passwoerter {
        override fun hashen(passwort: String): String = "ok:$passwort"
        override fun pruefen(passwort: String, hash: String) = passwort.isNotEmpty() && hash == "ok:$passwort"
        override fun brauchtNeuHash(hash: String) = false
        override fun dummyPruefen(passwort: String, wieHash: String?) = false
    }

    private val konten = EigeneKonten(kontenDb, Anmeldebremse(), passwoerter = BilligePasswoerter())
    private val admin = kontenDb.anlegen("admin1", "ok:geheim-admin1", KontoTyp.ADMIN, Rechte.ALLE)
    private val leser = kontenDb.anlegen("leser1", "ok:geheim-leser1", KontoTyp.NORMAL, Rechte(admin = false, aendern = false, loeschen = true, hochladen = false))

    private val epub: Path = TestMedien.epub(buecherPfad.resolve("Leuchtfeuer.epub"), titel = "Das Leuchtfeuer")

    /** Hörbuch-Ordner mit Unterordner `CD 1` (die Bytes müssen kein echtes Audio sein). */
    private val hoerbuch: Path = Files.createDirectories(hoerPfad.resolve("Die Reise")).also {
        Files.write(Files.createDirectories(it.resolve("CD 1")).resolve("01.mp3"), ByteArray(256) { 7 })
    }

    init {
        // Eine leere Wurzel mit gespeicherten Büchern gälte als offline (Ruling 13): je ein zweites Buch bleibt liegen.
        TestMedien.epub(buecherPfad.resolve("Anker.epub"), titel = "Ein Anker")
        Files.write(Files.createDirectories(hoerPfad.resolve("Zweite Reise")).resolve("01.mp3"), ByteArray(256) { 3 })
        runBlocking { scanner.vollscan() }
    }

    private val bibliothek = NativeBibliothek(bibDb, wurzeln, ablage, scanner, KontoZugang(konten))

    @AfterTest
    fun aufraeumen() {
        bibliothek.scansBeenden()
        anfrageDb.close()
        // Schreibschutz aus einem abgebrochenen Test zurücknehmen, sonst bleibt der Temp-Ordner liegen.
        for (w in listOf(buecherPfad, hoerPfad)) runCatching { Files.setPosixFilePermissions(w, PosixFilePermissions.fromString("rwxr-xr-x")) }
        ordner.toFile().deleteRecursively()
    }

    private fun id(rel: String): String = bibDb.zeilen().single { it.buch.relPfad == rel }.buch.id

    private suspend fun aufrufer(name: String): Aufrufer {
        val t = konten.anmelden(name, "geheim-$name").token
        return Aufrufer(t) { konten.ich(it) }
    }

    private fun korb(wurzel: Path): Path = wurzel.resolve(PAPIERKORB)

    private fun leer(p: Path): Boolean = !Files.exists(p) || p.listDirectoryEntries().isEmpty()

    @Test
    fun einzeldateiUndOrdner() = runBlocking {
        val a = aufrufer("admin1")
        val epubId = id("Leuchtfeuer.epub")
        val hoerId = id("Die Reise")

        assertTrue(bibliothek.loeschen(a, epubId))
        assertTrue(bibliothek.loeschen(a, hoerId))

        assertFalse(Files.exists(epub, LinkOption.NOFOLLOW_LINKS))
        assertFalse(Files.exists(hoerbuch, LinkOption.NOFOLLOW_LINKS))
        assertNull(bibDb.zeile(epubId))
        assertNull(bibDb.zeile(hoerId))
        // Die Wurzeln stehen, die Papierkörbe sind leer, das Übrige bleibt.
        assertTrue(Files.isDirectory(buecherPfad))
        assertTrue(Files.isDirectory(hoerPfad))
        assertTrue(leer(korb(buecherPfad)))
        assertTrue(leer(korb(hoerPfad)))
        assertTrue(Files.exists(buecherPfad.resolve("Anker.epub")))
        assertTrue(Files.exists(hoerPfad.resolve("Zweite Reise/01.mp3")))
    }

    @Test
    fun papierkorbWirdNichtGescannt() = runBlocking {
        // Reste eines abgebrochenen Löschens (Start ohne Aufräumen).
        val rest = Files.createDirectories(korb(buecherPfad).resolve("li_rest-1"))
        TestMedien.epub(rest.resolve("Rest.epub"), titel = "Ein Rest")
        TestMedien.epub(korb(buecherPfad).resolve("li_rest2-2.epub"), titel = "Noch ein Rest")
        scanner.vollscan()
        assertTrue(bibDb.zeilen().none { it.buch.relPfad.startsWith(PAPIERKORB) }, bibDb.zeilen().map { it.buch.relPfad }.toString())

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val watcher = Watcher(wurzeln, scanner, scope, debounceMs = 300, stabilMs = 200)
        val stapel = Channel<List<String>>(Channel.UNLIMITED)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { watcher.stapel.collect { stapel.send(it) } }
        try {
            watcher.starten()
            TestMedien.epub(korb(buecherPfad).resolve("li_rest3-3.epub"), titel = "Dritter Rest")
            TestMedien.epub(Files.createDirectories(korb(buecherPfad).resolve("li_rest4-4")).resolve("Vier.epub"), titel = "Vierter Rest")
            TestMedien.epub(buecherPfad.resolve("Neu.epub"), titel = "Neu")
            val gesehen = mutableListOf<String>()
            withTimeout(10_000) {
                while ("Neu.epub" !in gesehen) gesehen += stapel.receive()
            }
            assertTrue(gesehen.none { it.startsWith(PAPIERKORB) }, gesehen.toString())
            assertNotNull(bibDb.zeilen().singleOrNull { it.buch.relPfad == "Neu.epub" })
            assertTrue(bibDb.zeilen().none { it.buch.relPfad.startsWith(PAPIERKORB) })
        } finally {
            watcher.stoppen()
            scope.cancel()
        }

        papierkorbAufraeumen(wurzeln)
        assertTrue(leer(korb(buecherPfad)))
        assertTrue(Files.exists(buecherPfad.resolve("Neu.epub")))
    }

    /** Ordner mit einem Link auf eine Datei und einem auf einen Ordner ausserhalb; [sicher] wählt den Löschweg. */
    private fun symlinkOrdnerLoeschen(sicher: Boolean) {
        val mappe = Files.createDirectories(buecherPfad.resolve("Mappe"))
        TestMedien.epub(mappe.resolve("Mappe.epub"), titel = "Eine Mappe")
        Files.createSymbolicLink(mappe.resolve("wichtig.txt"), wichtig)
        Files.createSymbolicLink(mappe.resolve("aussen"), aussen)

        val eintrag = inPapierkorb(buecherPfad, mappe, "li_mappe")
        assertTrue(eintrag.startsWith(korb(buecherPfad)), eintrag.toString())
        papierkorbLeeren(eintrag, sicher = sicher)

        assertFalse(Files.exists(mappe, LinkOption.NOFOLLOW_LINKS))
        assertFalse(Files.exists(eintrag, LinkOption.NOFOLLOW_LINKS))
        assertTrue(leer(korb(buecherPfad)))
        assertEquals("bleibt", Files.readString(wichtig))
        assertEquals(listOf(wichtig), aussen.listDirectoryEntries())
    }

    @Test
    fun symlinkImOrdnerFolgtNicht() = symlinkOrdnerLoeschen(sicher = true)

    /** Derselbe Fall über den Ersatzweg `walkFileTree` (ohne `SecureDirectoryStream`). */
    @Test
    fun symlinkImOrdnerFolgtNichtOhneSecureDirectoryStream() = symlinkOrdnerLoeschen(sicher = false)

    @Test
    fun buchpfadIstSymlinkNachAussen() {
        val link = Files.createSymbolicLink(buecherPfad.resolve("Link.epub"), wichtig)
        val ordnerLink = Files.createSymbolicLink(buecherPfad.resolve("Verweis"), aussen)
        assertFailsWith<PfadVerboten> { inPapierkorb(buecherPfad, link, "li_link") }
        assertFailsWith<PfadVerboten> { inPapierkorb(buecherPfad, ordnerLink, "li_link") }
        // Auch ein Pfad durch einen verlinkten Ordner hinaus.
        assertFailsWith<PfadVerboten> { inPapierkorb(buecherPfad, ordnerLink.resolve("wichtig.txt"), "li_link") }
        assertTrue(Files.isSymbolicLink(link))
        assertTrue(Files.isSymbolicLink(ordnerLink))
        assertEquals("bleibt", Files.readString(wichtig))
        assertTrue(leer(korb(buecherPfad)))
    }

    /** P19: Ein Symlink als Buchpfad fällt nie, auch wenn sein Ziel in der Wurzel liegt (das wäre ein anderes Buch). */
    @Test
    fun buchpfadIstSymlinkInDieWurzel() {
        val link = Files.createSymbolicLink(buecherPfad.resolve("Link.epub"), epub)
        assertFailsWith<PfadVerboten> { inPapierkorb(buecherPfad, link, "li_link") }
        assertTrue(Files.isSymbolicLink(link))
        assertTrue(Files.isRegularFile(epub, LinkOption.NOFOLLOW_LINKS))
        assertTrue(leer(korb(buecherPfad)))
    }

    @Test
    fun relpfadMitPunktPunkt() {
        assertFailsWith<PfadVerboten> { inPapierkorb(buecherPfad, buecherPfad.resolve("../../aussen"), "li_x") }
        assertFailsWith<PfadVerboten> { inPapierkorb(buecherPfad, buecherPfad.resolve("Leuchtfeuer.epub/../../hoerbuecher"), "li_x") }
        assertFailsWith<PfadVerboten> { inPapierkorb(buecherPfad, buecherPfad.resolve(".."), "li_x") }
        assertEquals("bleibt", Files.readString(wichtig))
        assertTrue(Files.isDirectory(hoerbuch))
        assertTrue(Files.exists(epub))
        assertTrue(leer(korb(buecherPfad)))
    }

    @Test
    fun wurzelSelbst() {
        Files.createDirectories(buecherPfad.resolve("Mappe"))
        for (p in listOf(buecherPfad, buecherPfad.resolve("."), buecherPfad.resolve("Mappe/.."), buecherPfad.resolve(""))) {
            assertFailsWith<PfadVerboten>(p.toString()) { inPapierkorb(buecherPfad, p, "li_x") }
        }
        // Auch der Papierkorb selbst ist kein Buch.
        Files.createDirectories(korb(buecherPfad))
        assertFailsWith<PfadVerboten> { inPapierkorb(buecherPfad, korb(buecherPfad), "li_x") }
        assertTrue(Files.exists(epub))
        assertTrue(Files.isDirectory(buecherPfad))
    }

    /** Ein Papierkorb, der ein Symlink nach aussen ist, nimmt nichts auf. */
    @Test
    fun papierkorbAlsSymlinkVerweigert() {
        Files.createSymbolicLink(korb(buecherPfad), aussen)
        assertFailsWith<PfadVerboten> { inPapierkorb(buecherPfad, epub, "li_x") }
        assertTrue(Files.exists(epub))
        assertEquals(listOf(wichtig), aussen.listDirectoryEntries())
        papierkorbAufraeumen(wurzeln)
        assertEquals("bleibt", Files.readString(wichtig))
    }

    @Test
    fun fehlendeDateiNichtGefunden() {
        assertFailsWith<app.liber.server.backend.NichtGefunden> { inPapierkorb(buecherPfad, buecherPfad.resolve("Weg.epub"), "li_x") }
    }

    // --- Review Focus 5: schreibgeschützt -------------------------------------------------------------------

    private class KeineFortschritte : Fortschritte {
        override suspend fun alle(a: Aufrufer): List<Lesestand> = emptyList()
        override suspend fun weiter(a: Aufrufer): List<Buch> = emptyList()
        override suspend fun von(a: Aufrufer, id: String): Fortschritt? = null
        override suspend fun anteilFuerDetail(a: Aufrufer, id: String): Double? = null
        override suspend fun setzen(a: Aufrufer, id: String, f: FortschrittSetzen) = error("unerwartet")
    }

    @Test
    fun schreibgeschuetztMeldet503UndBehaeltZeile() {
        val epubId = id("Leuchtfeuer.epub")
        val hoerId = id("Die Reise")
        val fortschritte = FortschrittDb(anfrageDb)
        fortschritte.aendern(leser.id, epubId, null) { Lesestand(epubId, 0.4, null, false, null, null, 1_000) }
        val anfrage = anfrageDb.anlegen(leser.id, "hardcover:1001", "Das Leuchtfeuer", emptyList(), Art.BUCH, "1:https://indexer.test/details/a3")
        anfrageDb.aktualisieren(anfrage.id, AnfrageStand.IN_BIBLIOTHEK, null, null, epubId)
        // Im Hörbuch-Ordner liegt der Papierkorb schon: Auch dann scheitert das Verschieben aus der Wurzel.
        Files.createDirectories(korb(hoerPfad))
        for (w in listOf(buecherPfad, hoerPfad)) Files.setPosixFilePermissions(w, PosixFilePermissions.fromString("r-xr-xr-x"))
        // Als root greift chmod nicht.
        assumeFalse("läuft als root", Files.isWritable(buecherPfad))

        testApplication {
            val backend = Backend(BackendArt.NATIV, konten, bibliothek, KeineFortschritte())
            val shelfmark = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine { throw java.io.IOException("weg") }))
            application { liber(backend, einst, shelfmark, anfragenDb = anfrageDb, abgleich = null, webSitzungen = WebSitzungen(anfrageDb), eigeneKonten = konten) }
            val t = konten.anmelden("leser1", "geheim-leser1").token
            for (r in listOf(
                client.delete("/api/buch/$epubId") { bearerAuth(t) },
                client.post("/api/buch/$epubId/falsch") { bearerAuth(t) },
                client.delete("/api/buch/$hoerId") { bearerAuth(t) },
            )) {
                assertEquals(HttpStatusCode.ServiceUnavailable, r.status, r.bodyAsText())
                assertEquals(Fehler(SCHREIBGESCHUETZT), LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()))
            }
        }
        // Nichts verändert: Zeilen, Fortschritt, Anfrage, Dateien.
        assertNotNull(bibDb.zeile(epubId))
        assertNotNull(bibDb.zeile(hoerId))
        assertEquals(0.4, fortschritte.von(leser.id, epubId)?.anteil)
        assertEquals(AnfrageStand.IN_BIBLIOTHEK, anfrageDb.eigene(leser.id, anfrage.id)?.stand)
        assertEquals(emptySet(), anfrageDb.gesperrte(leser.id, "hardcover:1001"))
        assertTrue(Files.isRegularFile(epub))
        assertTrue(Files.isRegularFile(hoerbuch.resolve("CD 1/01.mp3")))
        assertFalse(Files.exists(korb(buecherPfad)))
        assertTrue(leer(korb(hoerPfad)))
    }

    /** Direkt: [NichtVerfuegbar] mit dem festen Text, nichts verschoben. */
    @Test
    fun schreibgeschuetztDirekt() {
        Files.setPosixFilePermissions(buecherPfad, PosixFilePermissions.fromString("r-xr-xr-x"))
        assumeFalse("läuft als root", Files.isWritable(buecherPfad))
        val e = assertFailsWith<NichtVerfuegbar> { inPapierkorb(buecherPfad, epub, "li_x") }
        assertEquals(SCHREIBGESCHUETZT, e.message)
        assertTrue(Files.isRegularFile(epub))
    }

    /** Scheitert die Datenbank nach dem Verschieben, kommt das Buch an seinen Ort zurück; der Fehler bleibt. */
    @Test
    fun datenbankFehlerNachVerschiebenHoltBuchZurueck() = runBlocking {
        val a = aufrufer("admin1")
        val epubId = id("Leuchtfeuer.epub")
        val hoerId = id("Die Reise")
        anfrageDb.verbindung.createStatement().use {
            it.execute("CREATE TRIGGER test_kein_loeschen BEFORE DELETE ON buch BEGIN SELECT RAISE(ABORT, 'test: kein Löschen'); END")
        }
        assertFailsWith<Exception> { bibliothek.loeschen(a, epubId) }
        assertFailsWith<Exception> { bibliothek.loeschen(a, hoerId) }
        assertTrue(Files.isRegularFile(epub), "Datei wieder am alten Ort")
        assertTrue(Files.isRegularFile(hoerbuch.resolve("CD 1/01.mp3")), "Ordner wieder am alten Ort")
        assertNotNull(bibDb.zeile(epubId))
        assertNotNull(bibDb.zeile(hoerId))
        assertTrue(leer(korb(buecherPfad)))
        assertTrue(leer(korb(hoerPfad)))
    }
}
