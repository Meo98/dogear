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
import app.liber.server.bibliothek.suchausdruck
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
import app.liber.shared.LiberJson
import app.liber.shared.MetadatenAendern
import app.liber.shared.MetadatenStand
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Metadaten bearbeiten und Cover hochladen unter eigenen Konten (Task 12, Entscheide 13 und 20, K3). */
class MetadatenNativTest {

    private val ordner: Path = Files.createTempDirectory("liber-metadaten-nativ")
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

    private val buch = buecherPfad.resolve("Leuchtfeuer.epub")

    init {
        kontenDb.anlegen("admin1", "ok:geheim-admin1", KontoTyp.ADMIN, Rechte.ALLE)
        // leser1 darf hochladen, aber nicht ändern; leser2 darf ändern, aber nicht hochladen.
        kontenDb.anlegen("leser1", "ok:geheim-leser1", KontoTyp.NORMAL, Rechte(admin = false, aendern = false, loeschen = true, hochladen = true))
        kontenDb.anlegen("leser2", "ok:geheim-leser2", KontoTyp.NORMAL, Rechte(admin = false, aendern = true, loeschen = false, hochladen = false))
        TestMedien.epub(buch, titel = "Das Leuchtfeuer")
        // Eine leere Wurzel mit gespeicherten Büchern gälte als offline (Ruling 13): ein zweites Buch bleibt liegen.
        TestMedien.epub(buecherPfad.resolve("Anker.epub"), titel = "Ein Anker", autor = "Bea Muster")
        runBlocking { scanner.vollscan() }
    }

    private val bibliothek = NativeBibliothek(bibDb, wurzeln, ablage, scanner) { true }
    private val verwaltung = NativeVerwaltung(bibDb, ablage, scanner)
    private val id: String = bibDb.zeilen().single { it.buch.relPfad == "Leuchtfeuer.epub" }.buch.id
    private val png = TestMedien.pngBytes(40, 60, farbe = 0xCC3322)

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

    private fun mitEigen(e: Einstellungen = einst, test: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        val backend = Backend(BackendArt.NATIV, konten, bibliothek, KeineFortschritte())
        application {
            liber(
                backend, e, shelfmark, anfragenDb = anfrageDb, abgleich = null, webSitzungen = WebSitzungen(anfrageDb),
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

    private suspend fun ApplicationTestBuilder.lesen(t: String): MetadatenStand {
        val r = client.get("/api/verwaltung/buch/$id/metadaten") { bearerAuth(t) }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return LiberJson.decodeFromString(MetadatenStand.serializer(), r.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.setzen(t: String, m: MetadatenAendern): HttpResponse =
        client.put("/api/verwaltung/buch/$id/metadaten") {
            bearerAuth(t)
            contentType(ContentType.Application.Json)
            setBody(LiberJson.encodeToString(MetadatenAendern.serializer(), m))
        }

    /** Der gelesene Stand mit neuem Titel als Änderung. */
    private fun MetadatenStand.mitTitel(titel: String) =
        MetadatenAendern(titel, autoren, reihe, reihenNummer, beschreibung, stand)

    private suspend fun ApplicationTestBuilder.titelSetzen(t: String, titel: String): MetadatenStand {
        val r = setzen(t, lesen(t).mitTitel(titel))
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return LiberJson.decodeFromString(MetadatenStand.serializer(), r.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.hochladen(t: String, bytes: ByteArray): HttpResponse =
        client.put("/api/verwaltung/buch/$id/cover") {
            bearerAuth(t)
            header(HttpHeaders.ContentType, ContentType.Image.PNG.toString())
            setBody(bytes)
        }

    /** Body ohne `Content-Length` (chunked). */
    private class OhneLaenge(private val bytes: ByteArray) : OutgoingContent.WriteChannelContent() {
        override val contentType = ContentType.Image.PNG
        override val contentLength: Long? = null
        override suspend fun writeTo(channel: ByteWriteChannel) {
            channel.writeFully(bytes)
        }
    }

    private suspend fun ApplicationTestBuilder.coverEtag(t: String): String? {
        val r = client.get("/api/buch/$id/cover") { bearerAuth(t) }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return r.headers[HttpHeaders.ETag]
    }

    private suspend fun meldung(r: HttpResponse): String = LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()).meldung

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun vonHand(): Set<String> = bibDb.zeile(id)!!.vonHand

    @Test
    fun bearbeitenUeberstehtRescan() = mitEigen {
        val t = token("admin1")
        val vorher = lesen(t)
        assertEquals("Das Leuchtfeuer", vorher.titel)
        val nachher = titelSetzen(t, "Von Hand gesetzt")
        assertEquals("Von Hand gesetzt", nachher.titel)
        assertTrue(nachher.stand > vorher.stand, "neuer Stand")
        assertEquals(setOf("titel"), vonHand())

        // Rescan ohne Änderung: Titel und Stand bleiben.
        scanner.vollscan()
        assertEquals(nachher, lesen(t))

        // Neuer OPF-Titel und neuer Autor: Der Titel von Hand bleibt, der Autor folgt der Datei.
        TestMedien.epub(buch, titel = "Ein ganz anderer Titel aus der Datei", autor = "Bea Neu")
        val bericht = scanner.vollscan()
        assertEquals(1, bericht.geaendert, "$bericht")
        val danach = lesen(t)
        assertEquals("Von Hand gesetzt", danach.titel)
        assertEquals(listOf("Bea Neu"), danach.autoren)
        assertTrue(danach.stand > nachher.stand, "Inhalt (Autor) geändert: Stand wächst")
        assertTrue("titel" in vonHand())
        assertFalse("autoren" in vonHand())
    }

    @Test
    fun nurGeaenderteFelderGesperrt() = mitEigen {
        val t = token("admin1")
        val st = lesen(t)
        // Unverändert gespeichert: nichts gesperrt, Stand bleibt.
        val gleich = setzen(t, st.mitTitel(st.titel))
        assertEquals(HttpStatusCode.OK, gleich.status, gleich.bodyAsText())
        assertEquals(st, LiberJson.decodeFromString(MetadatenStand.serializer(), gleich.bodyAsText()))
        assertEquals(emptySet(), vonHand())

        val r = setzen(t, st.copy().let { MetadatenAendern(it.titel, listOf("Ada Beispiel", "Bea Zweite"), "Küstenreihe", "2", "Zeile eins\nZeile <zwei>", it.stand) })
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        val neu = LiberJson.decodeFromString(MetadatenStand.serializer(), r.bodyAsText())
        assertEquals(listOf("Ada Beispiel", "Bea Zweite"), neu.autoren)
        assertEquals("Küstenreihe", neu.reihe)
        assertEquals("2", neu.reihenNummer)
        assertEquals("Zeile eins\nZeile <zwei>", neu.beschreibung)
        assertEquals(setOf("autoren", "reihen", "beschreibung"), vonHand())
        assertEquals("Zeile eins<br>Zeile &lt;zwei&gt;", bibDb.zeile(id)!!.beschreibungHtml)

        // Ungültiges Feld: 400 mit Feldname.
        val leer = setzen(t, MetadatenAendern("  ", neu.autoren, neu.reihe, neu.reihenNummer, neu.beschreibung, neu.stand))
        assertEquals(HttpStatusCode.BadRequest, leer.status)
        assertEquals("Ungültig: titel", meldung(leer))
    }

    @Test
    fun standKonflikt() = mitEigen {
        val t = token("admin1")
        val alt = lesen(t)
        titelSetzen(t, "Erste Änderung")
        val r = setzen(t, alt.mitTitel("Zweite Änderung"))
        assertEquals(HttpStatusCode.Conflict, r.status)
        assertEquals("Inzwischen geändert – bitte neu laden", meldung(r))
        assertEquals("Erste Änderung", lesen(t).titel)
    }

    @Test
    fun keinVerlorenesUpdate() = mitEigen {
        val t = token("admin1")
        // Neue Datei: Der Scan liest das Buch neu und schreibt es (Titel aus der Datei).
        TestMedien.epub(buch, titel = "Ein neuer Titel aus der Datei", autor = "Bea Neu")
        var gelaufen = 0
        scanner.vorSchreiben = {
            // Zwischen Extraktion und Schreiben: Titel und Cover von Hand.
            runBlocking {
                titelSetzen(t, "Im Scan von Hand")
                assertEquals(HttpStatusCode.NoContent, hochladen(t, png).status)
            }
            gelaufen++
        }
        try {
            withContext(Dispatchers.IO) { scanner.vollscan() }
        } finally {
            scanner.vorSchreiben = null
        }
        assertEquals(1, gelaufen, "Haken lief")
        val z = bibDb.zeile(id)!!
        assertEquals("Im Scan von Hand", z.buch.titel)
        assertEquals(listOf("Bea Neu"), z.buch.autoren, "der Rest kommt aus der Datei")
        assertEquals(sha256(png), z.coverHash)
        assertTrue(z.vonHand.containsAll(setOf("titel", "cover")), "${z.vonHand}")
        assertEquals("\"${sha256(png).take(16)}-400\"", coverEtag(t))
    }

    @Test
    fun sucheFolgt() = mitEigen {
        val t = token("admin1")
        assertEquals(listOf(id), bibDb.suchen(suchausdruck("Leuchtfeuer")!!))
        titelSetzen(t, "Zauberwald")
        assertEquals(listOf(id), bibDb.suchen(suchausdruck("Zauberwald")!!))
        assertEquals(listOf(id), bibDb.suchen(suchausdruck("auberwa")!!), "Teilwort")
        assertEquals(emptyList(), bibDb.suchen(suchausdruck("Leuchtfeuer")!!))
    }

    @Test
    fun coverUploadUeberstehtRescan() = mitEigen {
        val t = token("admin1")
        val vorher = coverEtag(t)
        assertEquals(HttpStatusCode.NoContent, hochladen(t, png).status)
        val neu = "\"${sha256(png).take(16)}-400\""
        assertEquals(neu, coverEtag(t))
        assertTrue(neu != vorher)
        assertEquals(setOf("cover"), vonHand())
        val stand = lesen(t).stand

        scanner.vollscan()
        assertEquals(neu, coverEtag(t))
        // Neue Datei mit eigenem Cover: Das hochgeladene bleibt.
        TestMedien.epub(buch, titel = "Das Leuchtfeuer, zweite Auflage")
        scanner.vollscan()
        assertEquals(neu, coverEtag(t))
        assertEquals("Das Leuchtfeuer, zweite Auflage", lesen(t).titel)
        assertTrue(lesen(t).stand > stand)
    }

    @Test
    fun coverNurBilder() = mitEigen {
        val t = token("admin1")
        val svg = """<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>""".toByteArray()
        val r = hochladen(t, svg)
        assertEquals(HttpStatusCode.UnsupportedMediaType, r.status)
        assertEquals("Nur JPEG, PNG oder WebP", meldung(r))
        val ohne = client.put("/api/verwaltung/buch/$id/cover") {
            bearerAuth(t)
            setBody(OhneLaenge(png))
        }
        assertEquals(HttpStatusCode.LengthRequired, ohne.status)
        val gross = hochladen(t, png + ByteArray(10 * 1024 * 1024))
        assertEquals(HttpStatusCode.PayloadTooLarge, gross.status)
        assertEquals("Cover zu gross (höchstens 10 MB)", meldung(gross))
        assertEquals(emptySet(), vonHand(), "nichts gespeichert")
    }

    @Test
    fun rechte() = mitEigen {
        val stand = lesen(token("admin1"))
        val leser1 = token("leser1")
        assertEquals(HttpStatusCode.Forbidden, client.get("/api/verwaltung/buch/$id/metadaten") { bearerAuth(leser1) }.status)
        val r = setzen(leser1, stand.mitTitel("Darf nicht"))
        assertEquals(HttpStatusCode.Forbidden, r.status)
        assertEquals("Keine Berechtigung", meldung(r))
        assertEquals(HttpStatusCode.Forbidden, hochladen(leser1, png).status)
        // leser2 darf ändern, aber nicht hochladen.
        val leser2 = token("leser2")
        assertEquals(HttpStatusCode.Forbidden, hochladen(leser2, png).status)
        assertEquals(HttpStatusCode.OK, setzen(leser2, stand.mitTitel("Darf")).status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/verwaltung/buch/$id/metadaten").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/verwaltung/buch/gibtsnicht/metadaten") { bearerAuth(leser2) }.status)
        assertEquals(setOf("titel"), vonHand())
    }

    @Test
    fun pruefmodus503() = mitEigen(einst.copy(verwaltungNurLesen = true)) {
        val t = token("admin1")
        val st = lesen(t)
        val r = setzen(t, st.mitTitel("Im Prüfmodus"))
        assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
        assertEquals("Prüfmodus: nur lesen", meldung(r))
        assertEquals(HttpStatusCode.ServiceUnavailable, hochladen(t, png).status)
        assertEquals(st, lesen(t))
        assertEquals(emptySet(), vonHand())
    }
}
