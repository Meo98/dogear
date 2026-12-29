package app.liber.server.backend

import app.liber.server.Einstellungen
import app.liber.server.anfrage.AnfrageDb
import app.liber.shared.AnfrageStand
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.Lesestand
import app.liber.server.bibliothek.NativeBibliothek
import app.liber.server.bibliothek.PAPIERKORB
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
import app.liber.shared.Art
import app.liber.shared.Fehler
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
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
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Zugang je Konto (Task 13): unter eigenen Konten liest jedes Konto, Löschen braucht das Recht; Hybrid bleibt. */
class ZugangTest {

    private val ordner: Path = Files.createTempDirectory("liber-zugang")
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
        kontenDb.anlegen("leser1", "ok:geheim-leser1", KontoTyp.NORMAL, Rechte.KEINE)
        kontenDb.anlegen("leser2", "ok:geheim-leser2", KontoTyp.NORMAL, Rechte(admin = false, aendern = false, loeschen = true, hochladen = false))
    }

    private val buch: Path = TestMedien.epub(buecherPfad.resolve("Leuchtfeuer.epub"), titel = "Das Leuchtfeuer")

    init {
        // Eine leere Wurzel mit gespeicherten Büchern gälte als offline (Ruling 13): ein zweites Buch bleibt liegen.
        TestMedien.epub(buecherPfad.resolve("Anker.epub"), titel = "Ein Anker")
        runBlocking { scanner.vollscan() }
    }

    private val id: String = bibDb.zeilen().single { it.buch.relPfad == "Leuchtfeuer.epub" }.buch.id

    private val eigene = NativeBibliothek(bibDb, wurzeln, ablage, scanner, KontoZugang(konten))

    @AfterTest
    fun aufraeumen() {
        eigene.scansBeenden()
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

    private fun mit(bib: NativeBibliothek = eigene, test: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        val backend = Backend(BackendArt.NATIV, konten, bib, KeineFortschritte())
        application { liber(backend, einst, shelfmark, anfragenDb = anfrageDb, abgleich = null, webSitzungen = WebSitzungen(anfrageDb), eigeneKonten = konten) }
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

    private suspend fun meldung(r: HttpResponse): String = LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()).meldung

    private fun korbLeer(): Boolean {
        val korb = buecherPfad.resolve(PAPIERKORB)
        return !Files.exists(korb) || korb.listDirectoryEntries().isEmpty()
    }

    @Test
    fun normaleKontenLesen() = mit {
        val t = token("leser1")
        for (pfad in listOf("/api/buch/$id", "/api/bibliothek", "/api/buch/$id/datei")) {
            val r = client.get(pfad) { bearerAuth(t) }
            assertEquals(HttpStatusCode.OK, r.status, "$pfad: ${r.bodyAsText()}")
        }
        // Ohne Token weiter 401.
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/buch/$id").status)
    }

    @Test
    fun loeschenNurMitRecht() = mit {
        val ohne = client.delete("/api/buch/$id") { bearerAuth(token("leser1")) }
        assertEquals(HttpStatusCode.Forbidden, ohne.status)
        assertEquals("Keine Berechtigung zum Löschen", meldung(ohne))
        assertTrue(Files.isRegularFile(buch))
        assertNotNull(bibDb.zeile(id))

        val t = token("leser2")
        val mit = client.delete("/api/buch/$id") { bearerAuth(t) }
        assertEquals(HttpStatusCode.NoContent, mit.status, mit.bodyAsText())
        assertFalse(Files.exists(buch, LinkOption.NOFOLLOW_LINKS))
        assertNull(bibDb.zeile(id))
        assertTrue(korbLeer())
        assertEquals(HttpStatusCode.NotFound, client.get("/api/buch/$id") { bearerAuth(t) }.status)
        assertTrue(Files.exists(buecherPfad.resolve("Anker.epub")))
    }

    @Test
    fun falschesBuchLoeschtDateien() = mit {
        val t = token("leser2")
        val ich = konten.ich(t)
        val a = anfrageDb.anlegen(ich.id, "hardcover:1001", "Das Leuchtfeuer", listOf("Bea Muster"), Art.BUCH, "1:https://indexer.test/details/a3")
        anfrageDb.aktualisieren(a.id, AnfrageStand.IN_BIBLIOTHEK, null, null, id)

        val r = client.post("/api/buch/$id/falsch") { bearerAuth(t) }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        assertFalse(Files.exists(buch, LinkOption.NOFOLLOW_LINKS))
        assertNull(bibDb.zeile(id))
        assertTrue(korbLeer())
        assertEquals(setOf("1:https://indexer.test/details/a3"), anfrageDb.gesperrte(ich.id, "hardcover:1001"))
        assertEquals(AnfrageStand.FEHLGESCHLAGEN, anfrageDb.eigene(ich.id, a.id)?.stand)
    }

    /** Hybrid (`nativ`+`abs`): mit [AdminZugang] bleibt Löschen 503, ein Nicht-Admin bekommt weiter 403 (E18). */
    @Test
    fun hybridUnveraendert() {
        val hybrid = NativeBibliothek(bibDb, wurzeln, ablage, scanner, AdminZugang { t -> konten.konto(Aufrufer(t) { konten.ich(it) }).typ == KontoTyp.ADMIN })
        try {
            mit(hybrid) {
                val r = client.delete("/api/buch/$id") { bearerAuth(token("admin1")) }
                assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
                assertEquals("Im Probebetrieb nicht verfügbar", meldung(r))
                val leser = client.delete("/api/buch/$id") { bearerAuth(token("leser2")) }
                assertEquals(HttpStatusCode.Forbidden, leser.status)
                assertEquals("Eigene Bibliothek im Probebetrieb nur für Admins", meldung(leser))
                assertTrue(Files.isRegularFile(buch))
                assertNotNull(bibDb.zeile(id))
            }
        } finally {
            hybrid.scansBeenden()
        }
    }
}
