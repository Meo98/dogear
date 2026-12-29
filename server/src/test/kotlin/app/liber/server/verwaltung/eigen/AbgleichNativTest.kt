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
import app.liber.server.verwaltung.CoverVorschau
import app.liber.server.verwaltung.TrefferRegister
import app.liber.server.verwaltung.anbieter.Anbieter
import app.liber.server.verwaltung.anbieter.AnbieterCache
import app.liber.server.verwaltung.anbieter.AnbieterDienst
import app.liber.server.verwaltung.anbieter.AnbieterFehler
import app.liber.server.verwaltung.anbieter.AnbieterTreffer
import app.liber.server.web.WebSitzungen
import app.liber.shared.AnmeldeAntwort
import app.liber.shared.Fehler
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import app.liber.shared.LiberJson
import app.liber.shared.MetadatenStand
import app.liber.shared.Treffer
import app.liber.shared.TrefferFeld
import app.liber.shared.TrefferUebernehmen
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Treffer der eigenen Anbieter suchen und übernehmen (Task 14b, Entscheide 13 und 17). Anbieter und Cover nur gemockt. */
class AbgleichNativTest {

    private val ordner: Path = Files.createTempDirectory("liber-abgleich-nativ")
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
        TestMedien.epub(buecherPfad.resolve("Anker.epub"), titel = "Ein Anker", autor = "Bea Muster")
        runBlocking { scanner.vollscan() }
    }

    private val bibliothek = NativeBibliothek(bibDb, wurzeln, ablage, scanner) { true }
    private val verwaltung = NativeVerwaltung(bibDb, ablage, scanner)
    private val id: String = bibDb.zeilen().single { it.buch.relPfad == "Leuchtfeuer.epub" }.buch.id
    private val png = TestMedien.pngBytes(40, 60, farbe = 0x22AA55)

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

    /** Anbieter ohne Netz: feste Treffer, zählt Aufrufe; [fehler] wirft wie ein toter Anbieter, [haengt] antwortet nie. */
    private class FesterAnbieter(
        override val name: String,
        var treffer: List<AnbieterTreffer>,
        var fehler: Boolean = false,
        var haengt: Boolean = false,
    ) : Anbieter {
        var aufrufe = 0
        override suspend fun suchen(titel: String, autor: String): List<AnbieterTreffer> {
            aufrufe++
            if (haengt) awaitCancellation()
            if (fehler) throw AnbieterFehler(500)
            return treffer
        }
    }

    private val openlibrary = FesterAnbieter(
        "openlibrary",
        listOf(
            AnbieterTreffer(
                titel = "Leuchtfeuer am Kap",
                autoren = listOf("Ada Beispiel", "Bea Zweite"),
                jahr = "2019",
                beschreibung = "Eine erfundene Geschichte.",
                reihe = "Küstenreihe",
                reihenNummer = "2",
                coverUrl = "https://covers.openlibrary.org/b/id/4711-L.jpg",
            ),
            AnbieterTreffer(titel = "Ohne Cover", autoren = listOf("Cleo Drei")),
            AnbieterTreffer(titel = "Kaputtes Cover", coverUrl = "https://covers.openlibrary.org/b/id/404-L.jpg"),
            AnbieterTreffer(titel = "Komische Nummer", reihe = "Reihe", reihenNummer = "Band eins"),
        ),
    )
    private val audible = FesterAnbieter("audible", listOf(AnbieterTreffer(titel = "Leuchtfeuer gelesen", sprecher = listOf("Dora Stimme"))))
    private val itunes = FesterAnbieter(
        "itunes",
        listOf(
            AnbieterTreffer(
                titel = "Leuchtfeuer im Laden",
                coverUrl = "https://is1-ssl.mzstatic.com/image/thumb/a/100x100bb.jpg",
                coverSpeicherbar = false,
            ),
        ),
    )
    private val google = FesterAnbieter("google", emptyList())

    private val dienst = AnbieterDienst(listOf(openlibrary, audible, itunes, google), AnbieterCache(anfrageDb))

    /** Alle Cover-Abrufe der Vorschau (volle URL). */
    private val abrufe: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private val vorschau = CoverVorschau(
        CoverVorschau.httpClient(
            MockEngine { req ->
                abrufe += req.url.toString()
                if (req.url.encodedPath.contains("404")) {
                    respond("weg", HttpStatusCode.NotFound)
                } else {
                    respond(png, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
                }
            },
        ),
        // Dokumentationsbereich (RFC 3849), den nichtOeffentlich nicht ausschliesst; nie echtes DNS.
        aufloesen = { listOf(InetAddress.getByName("2001:db8::1")) },
    )

    private var jetzt = 1_000_000L
    private val register = TrefferRegister(kappen = AnbieterTreffer::gekappt, uhr = { jetzt })

    private fun mitEigen(
        anbieter: AnbieterDienst? = dienst,
        warteMs: Long = 8_000,
        test: suspend ApplicationTestBuilder.() -> Unit,
    ) = testApplication {
        val backend = Backend(BackendArt.NATIV, konten, bibliothek, KeineFortschritte())
        val eigen = EigeneVerwaltung(
            konten, bibliothek, verwaltung = verwaltung,
            anbieter = anbieter, coverVorschau = vorschau, treffer = register, anbieterWarteMs = warteMs,
        )
        application {
            liber(
                backend, einst, shelfmark, anfragenDb = anfrageDb, abgleich = null, webSitzungen = WebSitzungen(anfrageDb),
                eigeneKonten = konten, eigeneVerwaltung = eigen,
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

    private suspend fun ApplicationTestBuilder.suche(t: String, anbieter: String = "openlibrary", titel: String = "Leuchtfeuer"): HttpResponse =
        client.get("/api/verwaltung/buch/$id/treffer?anbieter=$anbieter&titel=$titel&autor=") { bearerAuth(t) }

    private suspend fun ApplicationTestBuilder.treffer(t: String, anbieter: String = "openlibrary"): List<Treffer> {
        val r = suche(t, anbieter)
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return LiberJson.decodeFromString(ListSerializer(Treffer.serializer()), r.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.stand(t: String): MetadatenStand {
        val r = client.get("/api/verwaltung/buch/$id/metadaten") { bearerAuth(t) }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return LiberJson.decodeFromString(MetadatenStand.serializer(), r.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.uebernehmen(t: String, body: String): HttpResponse =
        client.post("/api/verwaltung/buch/$id/abgleich") {
            bearerAuth(t)
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private suspend fun ApplicationTestBuilder.uebernehmen(t: String, trefferId: String, felder: List<TrefferFeld>, stand: Long): HttpResponse =
        uebernehmen(t, LiberJson.encodeToString(TrefferUebernehmen.serializer(), TrefferUebernehmen(trefferId, felder, stand)))

    private suspend fun meldung(r: HttpResponse): String = LiberJson.decodeFromString(Fehler.serializer(), r.bodyAsText()).meldung

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun vonHand(): Set<String> = bibDb.zeile(id)!!.vonHand

    @Test
    fun trefferUndUebernehmen() = mitEigen {
        val t = token("admin1")
        val roh = suche(t)
        assertEquals(HttpStatusCode.OK, roh.status, roh.bodyAsText())
        // Nach aussen nur IDs und Text, keine URL.
        assertFalse("openlibrary.org" in roh.bodyAsText(), roh.bodyAsText())
        val liste = LiberJson.decodeFromString(ListSerializer(Treffer.serializer()), roh.bodyAsText())
        assertEquals(4, liste.size)
        val erster = liste[0]
        assertEquals("openlibrary", erster.anbieter)
        assertEquals("Leuchtfeuer am Kap", erster.titel)
        assertEquals("Ada Beispiel, Bea Zweite", erster.autoren)
        assertEquals("Küstenreihe", erster.reihe)
        assertEquals("2", erster.reihenNummer)
        assertTrue(erster.hatCover)
        assertFalse(liste[1].hatCover)

        val vorher = stand(t)
        val r = uebernehmen(t, erster.trefferId, listOf(TrefferFeld.TITEL, TrefferFeld.AUTOREN), vorher.stand)
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        val nachher = LiberJson.decodeFromString(MetadatenStand.serializer(), r.bodyAsText())
        assertEquals("Leuchtfeuer am Kap", nachher.titel)
        assertEquals(listOf("Ada Beispiel", "Bea Zweite"), nachher.autoren)
        assertEquals(vorher.reihe, nachher.reihe, "Reihe nicht gewählt")
        assertEquals(vorher.beschreibung, nachher.beschreibung)
        assertTrue(nachher.stand > vorher.stand)
        assertEquals(setOf("titel", "autoren"), vonHand())
        assertTrue(abrufe.isEmpty(), "kein Cover gewählt, kein Abruf")

        // Ein Rescan nimmt die Übernahme nicht zurück.
        TestMedien.epub(buch, titel = "Ein neuer Titel aus der Datei", autor = "Eva Datei")
        scanner.vollscan()
        assertEquals("Leuchtfeuer am Kap", stand(t).titel)
        assertEquals(listOf("Ada Beispiel", "Bea Zweite"), stand(t).autoren)

        // Alter Stand: 409.
        val alt = uebernehmen(t, erster.trefferId, listOf(TrefferFeld.REIHE), vorher.stand)
        assertEquals(HttpStatusCode.Conflict, alt.status)
        assertEquals("Inzwischen geändert – bitte neu laden", meldung(alt))

        // Reihe und Beschreibung dazu.
        val r2 = uebernehmen(t, erster.trefferId, listOf(TrefferFeld.REIHE, TrefferFeld.BESCHREIBUNG), stand(t).stand)
        assertEquals(HttpStatusCode.OK, r2.status, r2.bodyAsText())
        val danach = LiberJson.decodeFromString(MetadatenStand.serializer(), r2.bodyAsText())
        assertEquals("Küstenreihe", danach.reihe)
        assertEquals("2", danach.reihenNummer)
        assertEquals("Eine erfundene Geschichte.", danach.beschreibung)
        assertEquals(setOf("titel", "autoren", "reihen", "beschreibung"), vonHand())

        // `audible.de` aus METADATEN_ANBIETER geht an den Anbieter `audible`.
        val gelesen = treffer(t, "audible.de")
        assertEquals(listOf("Leuchtfeuer gelesen"), gelesen.map { it.titel })
        assertEquals("audible.de", gelesen.single().anbieter)
        assertEquals(1, audible.aufrufe)
        assertEquals(HttpStatusCode.BadRequest, suche(t, "audnexus").status)
    }

    @Test
    fun coverUebernehmen() = mitEigen {
        val t = token("admin1")
        val erster = treffer(t)[0]
        val hashVorher = bibDb.zeile(id)!!.coverHash
        val r = uebernehmen(t, erster.trefferId, listOf(TrefferFeld.COVER), stand(t).stand)
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        assertEquals(listOf("https://covers.openlibrary.org/b/id/4711-L.jpg"), abrufe.toList())
        val z = bibDb.zeile(id)!!
        assertEquals(sha256(png), z.coverHash)
        assertTrue(z.coverHash != hashVorher)
        assertEquals(setOf("cover"), z.vonHand)
        assertEquals("\"${sha256(png).take(16)}-400\"", client.get("/api/buch/$id/cover") { bearerAuth(t) }.headers[HttpHeaders.ETag])

        // Rescan behält das übernommene Cover.
        scanner.vollscan()
        assertEquals(sha256(png), bibDb.zeile(id)!!.coverHash)

        // leser2 darf ändern, aber nicht hochladen: Cover → 403, Text ginge.
        val l2 = token("leser2")
        val seiner = treffer(l2)[0]
        val verboten = uebernehmen(l2, seiner.trefferId, listOf(TrefferFeld.TITEL, TrefferFeld.COVER), stand(l2).stand)
        assertEquals(HttpStatusCode.Forbidden, verboten.status)
        assertEquals("Keine Berechtigung", meldung(verboten))
        assertEquals("Das Leuchtfeuer", stand(l2).titel, "nichts übernommen")
    }

    @Test
    fun coverNichtGeladen502OhneAenderung() = mitEigen {
        val t = token("admin1")
        val kaputt = treffer(t).single { it.titel == "Kaputtes Cover" }
        val vorher = stand(t)
        val hash = bibDb.zeile(id)!!.coverHash
        val r = uebernehmen(t, kaputt.trefferId, listOf(TrefferFeld.TITEL, TrefferFeld.COVER), vorher.stand)
        assertEquals(HttpStatusCode.BadGateway, r.status)
        assertEquals("Cover konnte nicht geladen werden", meldung(r))
        assertEquals(vorher, stand(t))
        assertEquals(hash, bibDb.zeile(id)!!.coverHash)
        assertEquals(emptySet(), vonHand())
    }

    @Test
    fun itunesNurText() = mitEigen {
        val t = token("admin1")
        val laden = treffer(t, "itunes").single()
        // Die Vorschau zeigt das Cover …
        assertTrue(laden.hatCover)
        val v = client.get("/api/verwaltung/treffer/${laden.trefferId}/cover") { bearerAuth(t) }
        assertEquals(HttpStatusCode.OK, v.status)
        assertEquals(1, abrufe.size)
        // … «Übernehmen» speichert es nie, auch wenn der Client es verlangt.
        val hash = bibDb.zeile(id)!!.coverHash
        val r = uebernehmen(t, laden.trefferId, listOf(TrefferFeld.TITEL, TrefferFeld.COVER), stand(t).stand)
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        assertEquals("Leuchtfeuer im Laden", stand(t).titel)
        assertEquals(hash, bibDb.zeile(id)!!.coverHash)
        assertEquals(setOf("titel"), vonHand())
        assertEquals(1, abrufe.size, "kein Download beim Übernehmen")

        // Auch ohne Recht «hochladen» kein 403: das Cover wird ohnehin übergangen.
        val l2 = token("leser2")
        val seiner = treffer(l2, "itunes").single()
        val nurCover = uebernehmen(l2, seiner.trefferId, listOf(TrefferFeld.COVER), stand(l2).stand)
        assertEquals(HttpStatusCode.OK, nurCover.status, nurCover.bodyAsText())
        assertEquals(hash, bibDb.zeile(id)!!.coverHash)
        assertEquals(1, abrufe.size)
    }

    @Test
    fun coverVorschauNurMitRecht() = mitEigen {
        val t = token("admin1")
        val erster = treffer(t)[0]
        val leser1 = token("leser1")
        val ohne = client.get("/api/verwaltung/treffer/${erster.trefferId}/cover") { bearerAuth(leser1) }
        assertEquals(HttpStatusCode.Forbidden, ohne.status)
        assertEquals("Keine Berechtigung", meldung(ohne))
        assertEquals(HttpStatusCode.Forbidden, suche(leser1).status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/verwaltung/treffer/${erster.trefferId}/cover").status)
        // leser2 darf ändern, sieht aber nur eigene Treffer.
        val fremd = client.get("/api/verwaltung/treffer/${erster.trefferId}/cover") { bearerAuth(token("leser2")) }
        assertEquals(HttpStatusCode.NotFound, fremd.status)
        assertEquals("Treffer abgelaufen – bitte neu suchen", meldung(fremd))
        assertTrue(abrufe.isEmpty())

        val eigen = client.get("/api/verwaltung/treffer/${erster.trefferId}/cover") { bearerAuth(t) }
        assertEquals(HttpStatusCode.OK, eigen.status)
        assertEquals("image/png", eigen.headers[HttpHeaders.ContentType])
        // Treffer ohne Cover: 404 ohne Abruf.
        val ohneCover = treffer(t)[1]
        assertEquals(HttpStatusCode.NotFound, client.get("/api/verwaltung/treffer/${ohneCover.trefferId}/cover") { bearerAuth(t) }.status)
        assertEquals(1, abrufe.size)
    }

    @Test
    fun keineUrlVomClient() = mitEigen {
        val t = token("admin1")
        val erster = treffer(t)[0]
        val st = stand(t)
        // Eine URL im Body (oder in der Query) kennt der Server nicht; er nimmt nur die gemerkte des Treffers.
        val r = client.post("/api/verwaltung/buch/$id/abgleich?url=https://books.google.com/boese.png") {
            bearerAuth(t)
            contentType(ContentType.Application.Json)
            setBody(
                """{"trefferId":"${erster.trefferId}","felder":["COVER"],"stand":${st.stand},""" +
                    """"url":"https://books.google.com/boese.png","coverUrl":"https://archive.org/boese.png"}""",
            )
        }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        assertEquals(listOf("https://covers.openlibrary.org/b/id/4711-L.jpg"), abrufe.toList())
        val v = client.get("/api/verwaltung/treffer/${erster.trefferId}/cover?url=https://books.google.com/boese.png") { bearerAuth(t) }
        assertEquals(HttpStatusCode.OK, v.status)
        assertEquals(2, abrufe.size)
        assertTrue(abrufe.none { "boese" in it }, abrufe.toString())
        // Ohne Treffer-ID gibt es keinen anderen Weg zu einer URL.
        val ohne = uebernehmen(t, """{"felder":["COVER"],"stand":${stand(t).stand},"url":"https://books.google.com/boese.png"}""")
        assertEquals(HttpStatusCode.BadRequest, ohne.status)
        assertEquals(2, abrufe.size)
    }

    @Test
    fun abgelaufenerTreffer404() = mitEigen {
        val t = token("admin1")
        val erster = treffer(t)[0]
        val st = stand(t)
        jetzt += 30 * 60_000
        val r = uebernehmen(t, erster.trefferId, listOf(TrefferFeld.TITEL), st.stand)
        assertEquals(HttpStatusCode.NotFound, r.status)
        assertEquals("Treffer abgelaufen – bitte neu suchen", meldung(r))
        assertEquals(HttpStatusCode.NotFound, client.get("/api/verwaltung/treffer/${erster.trefferId}/cover") { bearerAuth(t) }.status)
        assertEquals(HttpStatusCode.NotFound, uebernehmen(t, "x".repeat(22), listOf(TrefferFeld.TITEL), st.stand).status)
        // Ein Treffer gilt nur für das Buch, bei dem gesucht wurde.
        jetzt -= 30 * 60_000
        val anker = bibDb.zeilen().single { it.buch.relPfad == "Anker.epub" }.buch
        val fremd = client.post("/api/verwaltung/buch/${anker.id}/abgleich") {
            bearerAuth(t)
            contentType(ContentType.Application.Json)
            setBody(LiberJson.encodeToString(TrefferUebernehmen.serializer(), TrefferUebernehmen(erster.trefferId, listOf(TrefferFeld.TITEL), anker.geaendert)))
        }
        assertEquals(HttpStatusCode.NotFound, fremd.status)
        assertEquals(st, stand(t))
        assertEquals(emptySet(), vonHand())
    }

    @Test
    fun ungueltigesErgebnis422() = mitEigen {
        val t = token("admin1")
        val komisch = treffer(t).single { it.titel == "Komische Nummer" }
        val st = stand(t)
        val r = uebernehmen(t, komisch.trefferId, listOf(TrefferFeld.REIHE), st.stand)
        assertEquals(HttpStatusCode.UnprocessableEntity, r.status)
        assertEquals("Ungültig: reihenNummer", meldung(r))
        assertEquals(st, stand(t))
        assertEquals(HttpStatusCode.BadRequest, uebernehmen(t, komisch.trefferId, emptyList(), st.stand).status)
    }

    @Test
    fun anbieterWeg502() = mitEigen(warteMs = 300) {
        val t = token("admin1")
        openlibrary.fehler = true
        val r = suche(t)
        assertEquals(HttpStatusCode.BadGateway, r.status)
        assertEquals("Anbieter gerade nicht erreichbar", meldung(r))
        // Ein Anbieter, der nie antwortet, hält die Anfrage nur begrenzt.
        itunes.haengt = true
        val start = System.nanoTime()
        val h = suche(t, "itunes")
        assertEquals(HttpStatusCode.BadGateway, h.status)
        assertEquals("Anbieter gerade nicht erreichbar", meldung(h))
        assertTrue((System.nanoTime() - start) / 1_000_000 < 5_000, "begrenzt")
        // Unbekanntes Buch: 404 ohne Anbieterabfrage.
        val vorher = google.aufrufe
        assertEquals(HttpStatusCode.NotFound, client.get("/api/verwaltung/buch/gibtsnicht/treffer?anbieter=google&titel=x") { bearerAuth(t) }.status)
        assertEquals(vorher, google.aufrufe)
    }

    @Test
    fun ohneAnbieter503() = mitEigen(anbieter = null) {
        val r = suche(token("admin1"))
        assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
        assertEquals("Anbieter gerade nicht erreichbar", meldung(r))
    }
}
