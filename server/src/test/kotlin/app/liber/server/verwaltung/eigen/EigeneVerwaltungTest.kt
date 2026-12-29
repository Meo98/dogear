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
import app.liber.server.konten.sha256Hex
import app.liber.server.liber
import app.liber.server.quelle.ShelfmarkClient
import app.liber.server.verwaltung.VerwaltungTestHilfe
import app.liber.server.verwaltung.VerwaltungTestHilfe.antwortJson
import app.liber.server.web.WEB_HEADER
import app.liber.server.web.WebSitzungen
import app.liber.shared.AnmeldeAntwort
import app.liber.shared.Faehigkeit
import app.liber.shared.Fehler
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import app.liber.shared.KontoInfo
import app.liber.shared.LiberJson
import app.liber.shared.VerwaltungUebersicht
import app.liber.shared.VerwaltungsRechte
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Eigene Verwaltung (Task 8): Rechte mit Fähigkeiten, Übersicht, Scan und Benutzerverwaltung unter `eigen`. */
class EigeneVerwaltungTest {

    private val ordner: Path = Files.createTempDirectory("liber-eigene-verwaltung")
    private val medien: Path = Files.createDirectories(ordner.resolve("medien"))
    private val buecherPfad: Path = Files.createDirectories(medien.resolve("buecher"))
    private val anfrageDb = AnfrageDb(ordner.resolve("liber.db"))
    private val bibDb = BibliothekDb(anfrageDb)
    private val wurzeln = listOf(bibDb.wurzel(buecherPfad, WurzelArt.BUECHER))
    private val ablage = CoverAblage(ordner.resolve("state"), ordner.resolve("cache"))
    private val scanner = Scanner(bibDb, wurzeln, Extraktion(), ablage)
    private val einst = Einstellungen(0, "http://abs.test", medien, ordner.resolve("cache"))

    private var jetzt = 1_000_000_000L
    private val kontenDb = KontenDb(anfrageDb, uhr = { jetzt })
    private val bremse = Anmeldebremse(uhr = { jetzt })

    /** Billig statt Argon2: «Hash» ist `ok:<passwort>`; zählt die Hash-Rechnungen. */
    private class BilligePasswoerter : Passwoerter {
        val gehasht = AtomicInteger()
        override fun hashen(passwort: String): String {
            gehasht.incrementAndGet()
            return "ok:$passwort"
        }
        override fun pruefen(passwort: String, hash: String) = passwort.isNotEmpty() && hash == "ok:$passwort"
        override fun brauchtNeuHash(hash: String) = false
        override fun dummyPruefen(passwort: String, wieHash: String?) = false
    }

    private val passwoerter = BilligePasswoerter()
    private val konten = EigeneKonten(kontenDb, bremse, uhr = { jetzt }, passwoerter = passwoerter)
    private val admin1 = kontenDb.anlegen("admin1", "ok:geheim-admin1", KontoTyp.ADMIN, Rechte.ALLE)
    private val leser1 = kontenDb.anlegen("leser1", "ok:geheim-leser1", KontoTyp.NORMAL, Rechte.KEINE)

    /** Alle Widerrufe (wie PubProxy und Web-Sitzungen sie bekommen). */
    private val widerrufen = CopyOnWriteArrayList<Set<String>>()

    init {
        TestMedien.epub(buecherPfad.resolve("Leuchtfeuer.epub"), titel = "Das Leuchtfeuer")
        runBlocking { scanner.vollscan() }
        konten.beimWiderruf { widerrufen += it }
    }

    // Unter `eigen` liest jedes Konto; das Admin-Recht für den Scan prüft die Verwaltung selbst.
    private val bibliothek = NativeBibliothek(bibDb, wurzeln, ablage, scanner) { true }

    @AfterTest
    fun aufraeumen() {
        bibliothek.scansBeenden()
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
                eigeneKonten = konten, eigeneVerwaltung = EigeneVerwaltung(konten, bibliothek),
            )
        }
        test()
    }

    private suspend fun ApplicationTestBuilder.anmelden(name: String, passwort: String = "geheim-$name"): HttpResponse =
        client.post("/api/anmelden") {
            contentType(ContentType.Application.Json)
            setBody("""{"benutzer":"$name","passwort":"$passwort"}""")
        }

    private suspend fun ApplicationTestBuilder.token(name: String, passwort: String = "geheim-$name"): String {
        val r = anmelden(name, passwort)
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return LiberJson.decodeFromString(AnmeldeAntwort.serializer(), r.bodyAsText()).token
    }

    private suspend fun ApplicationTestBuilder.senden(
        methode: HttpMethod,
        pfad: String,
        token: String?,
        body: String? = null,
    ): HttpResponse {
        val bauen: io.ktor.client.request.HttpRequestBuilder.() -> Unit = {
            if (token != null) bearerAuth(token)
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }
        return when (methode) {
            HttpMethod.Get -> client.get(pfad, bauen)
            HttpMethod.Post -> client.post(pfad, bauen)
            HttpMethod.Put -> client.put(pfad, bauen)
            HttpMethod.Delete -> client.delete(pfad, bauen)
            else -> error("unerwartet")
        }
    }

    private suspend fun ApplicationTestBuilder.rechte(token: String?): HttpResponse =
        senden(HttpMethod.Get, "/api/verwaltung/rechte", token)

    private suspend fun rechteAus(r: HttpResponse): VerwaltungsRechte {
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return LiberJson.decodeFromString(VerwaltungsRechte.serializer(), r.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.aendern(token: String, id: String, body: String): HttpResponse =
        senden(HttpMethod.Put, "/api/verwaltung/konten/$id", token, body)

    private fun aenderung(admin: Boolean = false, aendern: Boolean = false, loeschen: Boolean = false, hochladen: Boolean = false, aktiv: Boolean = true) =
        """{"admin":$admin,"aendern":$aendern,"loeschen":$loeschen,"hochladen":$hochladen,"aktiv":$aktiv}"""

    private fun neuesKonto(name: String, passwort: String) =
        """{"name":"$name","passwort":"$passwort","admin":false,"aendern":true,"loeschen":false,"hochladen":false}"""

    private suspend fun meldung(r: HttpResponse): String = LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()).meldung

    private val alleFaehigkeiten = listOf(Faehigkeit.KONTO, Faehigkeit.KONTEN, Faehigkeit.IGNORIERLISTE, Faehigkeit.EIGENE_ANBIETER)

    @Test
    fun rechteMitFaehigkeiten() = mitEigen {
        assertEquals(VerwaltungsRechte(true, true, true, true, false, null, alleFaehigkeiten), rechteAus(rechte(token("admin1"))))
        assertEquals(VerwaltungsRechte(false, false, false, false, false, null, alleFaehigkeiten), rechteAus(rechte(token("leser1"))))
        assertEquals(HttpStatusCode.Unauthorized, rechte(null).status)
        assertEquals(HttpStatusCode.Unauthorized, rechte("A".repeat(43)).status)
    }

    @Test
    fun rechteUnterAbsOhneFaehigkeiten() {
        val admin = VerwaltungTestHilfe.fixture("authorize-admin.json")
        VerwaltungTestHilfe.mitAbs({ req ->
            if (req.url.encodedPath == "/api/authorize") antwortJson(admin) else respond("", HttpStatusCode.NotFound)
        }) {
            val r = client.get("/api/verwaltung/rechte") { bearerAuth("TEST-TOKEN") }
            assertEquals(emptyList<String>(), rechteAus(r).faehigkeiten)
            assertTrue("\"faehigkeiten\":[]" in r.bodyAsText().replace(" ", ""), r.bodyAsText())
        }
    }

    @Test
    fun webSitzungVerwaltetKonten() = mitEigen {
        // Unter `eigen` trägt die Web-Sitzung nur einen Verweis (kein Token): die Routen dürfen nicht `call.token()` nehmen.
        val r = client.post("/api/web/anmelden") {
            contentType(ContentType.Application.Json)
            header(WEB_HEADER, "1")
            setBody("""{"benutzer":"admin1","passwort":"geheim-admin1"}""")
        }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        val cookie = assertNotNull(r.headers[HttpHeaders.SetCookie]).substringBefore(';')
        assertTrue(rechteAus(client.get("/api/verwaltung/rechte") { header(HttpHeaders.Cookie, cookie) }).admin)
        assertEquals(HttpStatusCode.OK, client.get("/api/verwaltung/konten") { header(HttpHeaders.Cookie, cookie) }.status)
        val gesperrt = client.put("/api/verwaltung/konten/${leser1.id}") {
            header(HttpHeaders.Cookie, cookie)
            header(WEB_HEADER, "1")
            contentType(ContentType.Application.Json)
            setBody(aenderung(aktiv = false))
        }
        assertEquals(HttpStatusCode.OK, gesperrt.status, gesperrt.bodyAsText())
    }

    @Test
    fun kontoAnlegenUndAnmelden() = mitEigen {
        val admin = token("admin1")
        val r = senden(HttpMethod.Post, "/api/verwaltung/konten", admin, neuesKonto("leser2", "geheim-leser2"))
        assertEquals(HttpStatusCode.Created, r.status, r.bodyAsText())
        val info = LiberJson.decodeFromString(KontoInfo.serializer(), r.bodyAsText())
        assertEquals("leser2", info.name)
        assertEquals(listOf(false, true, false, false, true), listOf(info.admin, info.aendern, info.loeschen, info.hochladen, info.aktiv))
        assertEquals(HttpStatusCode.OK, anmelden("leser2").status)

        val doppelt = senden(HttpMethod.Post, "/api/verwaltung/konten", admin, neuesKonto("LESER2", "geheim-leser2"))
        assertEquals(HttpStatusCode.Conflict, doppelt.status)
        assertEquals("Name schon vergeben", meldung(doppelt))

        val kurz = senden(HttpMethod.Post, "/api/verwaltung/konten", admin, neuesKonto("leser3", "kurz"))
        assertEquals(HttpStatusCode.UnprocessableEntity, kurz.status)
        assertEquals("Passwort zu kurz (mindestens 8 Zeichen)", meldung(kurz))

        val name = senden(HttpMethod.Post, "/api/verwaltung/konten", admin, neuesKonto("leser 3", "geheim-leser3"))
        assertEquals(HttpStatusCode.UnprocessableEntity, name.status)
        assertEquals("Ungültiger Name", meldung(name))

        // Zu lang: abgelehnt, ohne zu hashen.
        val vorher = passwoerter.gehasht.get()
        val lang = senden(HttpMethod.Post, "/api/verwaltung/konten", admin, neuesKonto("leser3", "x".repeat(257)))
        assertEquals(HttpStatusCode.UnprocessableEntity, lang.status)
        assertEquals("Passwort zu lang", meldung(lang))
        assertEquals(vorher, passwoerter.gehasht.get())
        assertNull(kontenDb.nachName("leser3"))
    }

    @Test
    fun kontenListe() = mitEigen {
        val r = senden(HttpMethod.Get, "/api/verwaltung/konten", token("admin1"))
        assertEquals(HttpStatusCode.OK, r.status)
        val liste = LiberJson.decodeFromString(ListSerializer(KontoInfo.serializer()), r.bodyAsText())
        assertEquals(listOf("admin1", "leser1"), liste.map { it.name })
        assertTrue(liste.single { it.name == "admin1" }.admin)
        // Kein Passwort-Hash nach aussen.
        assertTrue("ok:geheim" !in r.bodyAsText())
    }

    @Test
    fun nurAdminVerwaltetKonten() = mitEigen {
        val leser = token("leser1")
        assertEquals(HttpStatusCode.Forbidden, senden(HttpMethod.Get, "/api/verwaltung/konten", leser).status)
        assertEquals(HttpStatusCode.Forbidden, senden(HttpMethod.Post, "/api/verwaltung/konten", leser, neuesKonto("leser2", "geheim-leser2")).status)
        assertEquals(HttpStatusCode.Forbidden, aendern(leser, leser1.id, aenderung(admin = true)).status)
        assertEquals(HttpStatusCode.Forbidden, senden(HttpMethod.Put, "/api/verwaltung/konten/${admin1.id}/passwort", leser, """{"neu":"geheim-uebernahme"}""").status)
        assertEquals(HttpStatusCode.Forbidden, senden(HttpMethod.Delete, "/api/verwaltung/konten/${admin1.id}", leser).status)
        assertEquals(HttpStatusCode.Unauthorized, senden(HttpMethod.Get, "/api/verwaltung/konten", null).status)
        // Nichts verändert.
        assertEquals(KontoTyp.NORMAL, kontenDb.nachId(leser1.id)?.typ)
        assertEquals("ok:geheim-admin1", kontenDb.nachName("admin1")?.second)
        assertNull(kontenDb.nachName("leser2"))
    }

    @Test
    fun sperrenWirktSofort() = mitEigen {
        val admin = token("admin1")
        val leser = token("leser1")
        // Konto-Cache warm.
        assertEquals(HttpStatusCode.OK, rechte(leser).status)
        assertEquals(HttpStatusCode.OK, aendern(admin, leser1.id, aenderung(aktiv = false)).status)
        // Ohne Uhrvorlauf: der 60-s-Cache darf das gesperrte Konto nicht weiter durchlassen.
        assertEquals(HttpStatusCode.Unauthorized, rechte(leser).status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/bibliothek") { bearerAuth(leser) }.status)
        assertTrue(widerrufen.any { sha256Hex(leser) in it }, "Widerruf erreicht PubProxy und Web-Sitzungen nicht")
        assertTrue(kontenDb.tokens(leser1.id).isEmpty())
        assertEquals(HttpStatusCode.Unauthorized, anmelden("leser1").status)
        // Wieder entsperrt: der alte Token bleibt ungültig, neu anmelden geht.
        assertEquals(HttpStatusCode.OK, aendern(admin, leser1.id, aenderung(aktiv = true)).status)
        assertEquals(HttpStatusCode.Unauthorized, rechte(leser).status)
        assertEquals(HttpStatusCode.OK, rechte(token("leser1")).status)
    }

    @Test
    fun rechteAendernWirktSofort() = mitEigen {
        val admin = token("admin1")
        val leser = token("leser1")
        assertEquals(false, rechteAus(rechte(leser)).aendern)
        val r = aendern(admin, leser1.id, aenderung(aendern = true, hochladen = true))
        assertEquals(HttpStatusCode.OK, r.status)
        val info = LiberJson.decodeFromString(KontoInfo.serializer(), r.bodyAsText())
        assertEquals(listOf(false, true, false, true, true), listOf(info.admin, info.aendern, info.loeschen, info.hochladen, info.aktiv))
        // Ohne Uhrvorlauf neue Rechte, und der Token bleibt gültig.
        val neu = rechteAus(rechte(leser))
        assertEquals(listOf(false, true, false, true), listOf(neu.admin, neu.aendern, neu.loeschen, neu.hochladen))
        assertEquals(HttpStatusCode.OK, aendern(admin, leser1.id, aenderung(admin = true)).status)
        assertTrue(rechteAus(rechte(leser)).admin)
        assertEquals(HttpStatusCode.OK, senden(HttpMethod.Get, "/api/verwaltung/konten", leser).status)
        assertEquals(HttpStatusCode.NotFound, aendern(admin, "unbekannt", aenderung()).status)
    }

    @Test
    fun loeschenWirktSofort() = mitEigen {
        val admin = token("admin1")
        val leser = token("leser1")
        assertEquals(HttpStatusCode.OK, rechte(leser).status)
        assertEquals(HttpStatusCode.NoContent, senden(HttpMethod.Delete, "/api/verwaltung/konten/${leser1.id}", admin).status)
        assertEquals(HttpStatusCode.Unauthorized, rechte(leser).status)
        assertTrue(widerrufen.any { sha256Hex(leser) in it })
        assertNull(kontenDb.nachId(leser1.id))
        assertEquals(HttpStatusCode.NotFound, senden(HttpMethod.Delete, "/api/verwaltung/konten/${leser1.id}", admin).status)
    }

    @Test
    fun letzterAdmin409() = mitEigen {
        val admin = token("admin1")
        val herab = aendern(admin, admin1.id, aenderung(aendern = true))
        assertEquals(HttpStatusCode.Conflict, herab.status)
        assertEquals("Das letzte aktive Admin-Konto muss bleiben", meldung(herab))
        val sperren = aendern(admin, admin1.id, aenderung(admin = true, aktiv = false))
        assertEquals(HttpStatusCode.Conflict, sperren.status)
        val weg = senden(HttpMethod.Delete, "/api/verwaltung/konten/${admin1.id}", admin)
        assertEquals(HttpStatusCode.Conflict, weg.status)
        assertEquals("Das letzte aktive Admin-Konto muss bleiben", meldung(weg))
        // Nichts verändert, der Admin bleibt angemeldet.
        assertEquals(KontoTyp.ADMIN, kontenDb.nachId(admin1.id)?.typ)
        assertTrue(rechteAus(rechte(admin)).admin)
    }

    @Test
    fun passwortSetzenWiderruft() = mitEigen {
        val admin = token("admin1")
        val leser = token("leser1")
        assertEquals(HttpStatusCode.OK, rechte(leser).status)
        val pfad = "/api/verwaltung/konten/${leser1.id}/passwort"
        val kurz = senden(HttpMethod.Put, pfad, admin, """{"neu":"kurz"}""")
        assertEquals(HttpStatusCode.UnprocessableEntity, kurz.status)
        assertEquals(HttpStatusCode.OK, rechte(leser).status)

        assertEquals(HttpStatusCode.NoContent, senden(HttpMethod.Put, pfad, admin, """{"neu":"geheim-leser1-neu"}""").status)
        assertEquals(HttpStatusCode.Unauthorized, rechte(leser).status)
        assertTrue(widerrufen.any { sha256Hex(leser) in it })
        assertEquals(HttpStatusCode.Unauthorized, anmelden("leser1").status)
        assertEquals(HttpStatusCode.OK, anmelden("leser1", "geheim-leser1-neu").status)
        assertEquals(HttpStatusCode.NotFound, senden(HttpMethod.Put, "/api/verwaltung/konten/unbekannt/passwort", admin, """{"neu":"geheim-leser1-neu"}""").status)
    }

    @Test
    fun pruefmodus() = mitEigen(einst.copy(verwaltungNurLesen = true)) {
        val admin = token("admin1")
        val r = senden(HttpMethod.Post, "/api/verwaltung/konten", admin, neuesKonto("leser2", "geheim-leser2"))
        assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
        assertEquals("Prüfmodus: nur lesen", meldung(r))
        // Vor allem anderen, auch vor der Anmeldung.
        assertEquals(HttpStatusCode.ServiceUnavailable, senden(HttpMethod.Delete, "/api/verwaltung/konten/${leser1.id}", null).status)
        assertEquals(HttpStatusCode.ServiceUnavailable, aendern(admin, leser1.id, aenderung(aktiv = false)).status)
        assertEquals(HttpStatusCode.ServiceUnavailable, senden(HttpMethod.Post, "/api/verwaltung/scan", admin).status)
        assertEquals(HttpStatusCode.OK, senden(HttpMethod.Get, "/api/verwaltung/konten", admin).status)
        assertNull(kontenDb.nachName("leser2"))
        assertEquals(true, kontenDb.nachId(leser1.id)?.aktiv)
    }

    @Test
    fun uebersichtBrauchtRecht() = mitEigen {
        assertEquals(HttpStatusCode.Forbidden, senden(HttpMethod.Get, "/api/verwaltung/uebersicht", token("leser1")).status)
        val r = senden(HttpMethod.Get, "/api/verwaltung/uebersicht", token("admin1"))
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        val u = LiberJson.decodeFromString(VerwaltungUebersicht.serializer(), r.bodyAsText())
        assertTrue(u.fehlend.isEmpty() && u.doppelt.isEmpty())
        assertEquals(HttpStatusCode.Unauthorized, senden(HttpMethod.Get, "/api/verwaltung/uebersicht", null).status)
    }

    @Test
    fun scanNurAdmin() = mitEigen {
        TestMedien.epub(buecherPfad.resolve("Nebelhorn.epub"), titel = "Das Nebelhorn")
        assertEquals(HttpStatusCode.Forbidden, senden(HttpMethod.Post, "/api/verwaltung/scan", token("leser1")).status)
        assertTrue(bibDb.zeilen().none { it.buch.relPfad == "Nebelhorn.epub" })
        assertEquals(HttpStatusCode.Accepted, senden(HttpMethod.Post, "/api/verwaltung/scan", token("admin1")).status)
        // Der Scanner lief: das neue Buch ist da.
        val bis = System.currentTimeMillis() + 30_000
        while (bibDb.zeilen().none { it.buch.relPfad == "Nebelhorn.epub" } && System.currentTimeMillis() < bis) Thread.sleep(20)
        assertTrue(bibDb.zeilen().any { it.buch.relPfad == "Nebelhorn.epub" })
    }
}
