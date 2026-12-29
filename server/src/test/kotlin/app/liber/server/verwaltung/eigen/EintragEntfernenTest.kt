package app.liber.server.verwaltung.eigen

import app.liber.server.Einstellungen
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.Backend
import app.liber.server.backend.BackendArt
import app.liber.server.backend.Fortschritte
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.Lesestand
import app.liber.server.bibliothek.NativeBibliothek
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.lesen.Extraktion
import app.liber.server.bibliothek.scan.Scanner
import app.liber.server.konten.Anmeldebremse
import app.liber.server.konten.EigeneKonten
import app.liber.server.konten.KontenDb
import app.liber.server.konten.KontoTyp
import app.liber.server.konten.Passwoerter
import app.liber.server.konten.Rechte
import app.liber.server.liber
import app.liber.server.quelle.ShelfmarkClient
import app.liber.server.web.WebSitzungen
import app.liber.shared.AnmeldeAntwort
import app.liber.shared.Fehler
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import app.liber.shared.IgnoriertInfo
import app.liber.shared.LiberJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Eintrag entfernen und Ignorierliste unter eigenen Konten (Task 11, Entscheid 15, W4). */
class EintragEntfernenTest {

    private val ordner: Path = Files.createTempDirectory("liber-eintrag-entfernen")
    private val medien: Path = Files.createDirectories(ordner.resolve("medien"))
    private val buecherPfad: Path = Files.createDirectories(medien.resolve("buecher"))
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val bibDb = BibliothekDb(anfrageDb)
    private val wurzeln = listOf(bibDb.wurzel(buecherPfad, WurzelArt.BUECHER))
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

    init {
        kontenDb.anlegen("admin1", "ok:geheim-admin1", KontoTyp.ADMIN, Rechte.ALLE)
        // Admin ohne gesetzten «löschen»-Haken: Admin hat trotzdem alle Rechte.
        kontenDb.anlegen("admin2", "ok:geheim-admin2", KontoTyp.ADMIN, Rechte(admin = true, aendern = false, loeschen = false, hochladen = false))
        kontenDb.anlegen("leser1", "ok:geheim-leser1", KontoTyp.NORMAL, Rechte(admin = false, aendern = true, loeschen = false, hochladen = true))
        kontenDb.anlegen("leser2", "ok:geheim-leser2", KontoTyp.NORMAL, Rechte(admin = false, aendern = false, loeschen = true, hochladen = false))
        TestMedien.epub(buecherPfad.resolve("Leuchtfeuer.epub"), titel = "Das Leuchtfeuer")
        // Eine leere Wurzel mit gespeicherten Büchern gälte als offline (Ruling 13): ein zweites Buch bleibt liegen.
        TestMedien.epub(buecherPfad.resolve("Anker.epub"), titel = "Ein Anker", autor = "Bea Muster")
        runBlocking { scanner.vollscan() }
    }

    private val bibliothek = NativeBibliothek(bibDb, wurzeln, ablage, scanner) { true }
    private val verwaltung = NativeVerwaltung(bibDb, ablage, scanner)

    @AfterTest
    fun aufraeumen() {
        bibliothek.scansBeenden()
        verwaltung.scansBeenden()
        anfrageDb.close()
        ordner.toFile().deleteRecursively()
    }

    private class KeineFortschritte : Fortschritte {
        override suspend fun alle(a: Aufrufer): List<Lesestand> = emptyList()
        override suspend fun weiter(a: Aufrufer): List<Buch> = emptyList()
        override suspend fun von(a: Aufrufer, id: String): Fortschritt? = null
        override suspend fun anteilFuerDetail(a: Aufrufer, id: String): Double? = null
        override suspend fun setzen(a: Aufrufer, id: String, f: FortschrittSetzen) = error("unerwartet")
    }

    private val shelfmark = ShelfmarkClient("http://shelfmark.test", ShelfmarkClient.httpClient(MockEngine { throw java.io.IOException("weg") }))

    private fun mitEigen(test: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        val backend = Backend(BackendArt.NATIV, konten, bibliothek, KeineFortschritte())
        application {
            liber(
                backend, einst, shelfmark, anfragenDb = anfrageDb, abgleich = null, webSitzungen = WebSitzungen(anfrageDb),
                eigeneKonten = konten, eigeneVerwaltung = EigeneVerwaltung(konten, bibliothek, verwaltung = verwaltung),
            )
        }
        test()
    }

    private suspend fun ApplicationTestBuilder.token(name: String): String {
        val r = client.post("/api/anmelden") {
            contentType(ContentType.Application.Json)
            setBody("""{"benutzer":"$name","passwort":"geheim-$name"}""")
        }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return LiberJson.decodeFromString(AnmeldeAntwort.serializer(), r.bodyAsText()).token
    }

    private suspend fun ApplicationTestBuilder.entfernen(token: String?, id: String, grund: String): HttpResponse =
        client.delete("/api/verwaltung/eintrag/$id?grund=$grund") { if (token != null) bearerAuth(token) }

    private suspend fun ApplicationTestBuilder.ignoriert(token: String): List<IgnoriertInfo> {
        val r = client.get("/api/verwaltung/ignoriert") { bearerAuth(token) }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return LiberJson.decodeFromString(ListSerializer(IgnoriertInfo.serializer()), r.bodyAsText())
    }

    private suspend fun meldung(r: HttpResponse): String = LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()).meldung

    private fun id(rel: String): String = bibDb.zeilen().single { it.buch.relPfad == rel }.buch.id

    /** Legt eine Kopie des Leuchtfeuers an und scannt: zwei doppelte Einträge. */
    private suspend fun doppelAnlegen(): String {
        Files.copy(buecherPfad.resolve("Leuchtfeuer.epub"), buecherPfad.resolve("Leuchtfeuer Kopie.epub"))
        scanner.vollscan()
        return id("Leuchtfeuer Kopie.epub")
    }

    @Test
    fun fehltNurWennFehlt() = mitEigen {
        val t = token("leser2")
        val id = id("Leuchtfeuer.epub")
        val vorhanden = entfernen(t, id, "fehlt")
        assertEquals(HttpStatusCode.Conflict, vorhanden.status)
        assertEquals("Eintrag hat sich geändert – Liste neu laden", meldung(vorhanden))

        Files.delete(buecherPfad.resolve("Leuchtfeuer.epub"))
        scanner.vollscan()
        assertEquals(HttpStatusCode.NoContent, entfernen(t, id, "fehlt").status)

        assertNull(bibDb.zeile(id), "Zeile weg")
        val liste = ignoriert(t)
        assertEquals(listOf("Leuchtfeuer.epub"), liste.map { it.pfad })
        assertEquals(listOf("buecher"), liste.map { it.art })
        assertEquals(listOf("fehlt"), liste.map { it.grund })
        assertEquals(listOf("Das Leuchtfeuer"), liste.map { it.titel })
        assertEquals(HttpStatusCode.BadRequest, entfernen(t, id, "weg").status)
    }

    @Test
    fun doppeltNurInGruppe() = mitEigen {
        val t = token("leser2")
        val original = id("Leuchtfeuer.epub")
        val ohne = entfernen(t, original, "doppelt")
        assertEquals(HttpStatusCode.Conflict, ohne.status)
        assertEquals("Eintrag hat sich geändert – Liste neu laden", meldung(ohne))

        val kopie = doppelAnlegen()
        assertEquals(HttpStatusCode.NoContent, entfernen(t, kopie, "doppelt").status)
        assertTrue(Files.exists(buecherPfad.resolve("Leuchtfeuer Kopie.epub")), "Datei bleibt")
        assertNull(bibDb.zeile(kopie))
        // Das Original ist nun allein: kein zweites Entfernen.
        assertEquals(HttpStatusCode.Conflict, entfernen(t, original, "doppelt").status)

        scanner.vollscan()
        assertEquals(listOf(original, id("Anker.epub")).sorted(), bibDb.alle().map { it.id }.sorted(), "Kopie bleibt nach dem Scan weg")
    }

    @Test
    fun hardlinkDoppelBleibt() = mitEigen {
        // Zwei Hardlinks derselben Datei: Entfernt man einen als «doppelt», bleibt der andere (gleiches dev/ino).
        val t = token("leser2")
        Files.createLink(buecherPfad.resolve("Leuchtfeuer Link.epub"), buecherPfad.resolve("Leuchtfeuer.epub"))
        scanner.vollscan()
        val original = id("Leuchtfeuer.epub")
        assertEquals(HttpStatusCode.NoContent, entfernen(t, id("Leuchtfeuer Link.epub"), "doppelt").status)

        scanner.vollscan()
        val bleibt = bibDb.zeile(original)
        assertNull(bleibt?.fehltSeit, "das verbliebene Buch ist noch da, nicht fehlend")
        assertEquals("Leuchtfeuer.epub", bleibt?.buch?.relPfad)
        assertTrue(bibDb.zeilen().none { it.buch.relPfad == "Leuchtfeuer Link.epub" }, "der Link bleibt ignoriert")
    }

    @Test
    fun zuruecknehmen() = mitEigen {
        val t = token("leser2")
        val kopie = doppelAnlegen()
        assertEquals(HttpStatusCode.NoContent, entfernen(t, kopie, "doppelt").status)
        val eintrag = ignoriert(t).single()

        assertEquals(HttpStatusCode.NotFound, client.delete("/api/verwaltung/ignoriert/${eintrag.id + 99}") { bearerAuth(t) }.status)
        assertEquals(HttpStatusCode.NoContent, client.delete("/api/verwaltung/ignoriert/${eintrag.id}") { bearerAuth(t) }.status)
        assertTrue(ignoriert(t).isEmpty())

        // Der angestossene Scan legt die Kopie wieder an.
        withTimeout(10_000) {
            while (bibDb.zeilen().none { it.buch.relPfad == "Leuchtfeuer Kopie.epub" }) delay(20)
        }
    }

    @Test
    fun rechte() = mitEigen {
        val leser = token("leser1")
        val id = id("Leuchtfeuer.epub")
        Files.delete(buecherPfad.resolve("Leuchtfeuer.epub"))
        runBlocking { scanner.vollscan() }

        assertEquals(HttpStatusCode.Unauthorized, entfernen(null, id, "fehlt").status)
        assertEquals(HttpStatusCode.Forbidden, entfernen(leser, id, "fehlt").status)
        assertEquals(HttpStatusCode.Forbidden, client.get("/api/verwaltung/ignoriert") { bearerAuth(leser) }.status)

        // Admin ohne «löschen»-Haken darf.
        val admin = token("admin2")
        assertEquals(HttpStatusCode.NoContent, entfernen(admin, id, "fehlt").status)
        val eintrag = ignoriert(admin).single()
        assertEquals(HttpStatusCode.Forbidden, client.delete("/api/verwaltung/ignoriert/${eintrag.id}") { bearerAuth(leser) }.status)
        assertEquals(1, ignoriert(admin).size, "nichts entfernt")
        assertEquals(HttpStatusCode.NoContent, client.delete("/api/verwaltung/ignoriert/${eintrag.id}") { bearerAuth(admin) }.status)
    }

    /** Scheitert das Löschen der Zeile, bleibt auch kein Eintrag auf der Ignorierliste (eine Transaktion). */
    @Test
    fun loeschenScheitertOhneIgnorierEintrag() = runBlocking {
        val kopie = doppelAnlegen()
        // Die Datenbank verweigert jedes Löschen in `buch`.
        anfrageDb.verbindung.createStatement().use {
            it.execute("CREATE TRIGGER test_kein_loeschen BEFORE DELETE ON buch BEGIN SELECT RAISE(ABORT, 'test: kein Löschen'); END")
        }
        assertFailsWith<Exception> { verwaltung.eintragEntfernen(kopie, app.liber.shared.EntfernGrund.DOPPELT, bibDb.alle()) }
        assertNotNull(bibDb.zeile(kopie), "Zeile bleibt")
        assertEquals(emptyList(), bibDb.ignoriert(), "kein Ignorier-Eintrag ohne gelöschte Zeile")
    }
}
