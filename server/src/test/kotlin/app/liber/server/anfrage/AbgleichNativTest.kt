package app.liber.server.anfrage

import app.liber.server.Einstellungen
import app.liber.server.abs.AbsClient
import app.liber.server.backend.AbsIdQuelle
import app.liber.server.backend.AbsItemPfad
import app.liber.server.backend.Backend
import app.liber.server.backend.BackendArt
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.Ich
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.lesen.Extraktion
import app.liber.server.bibliothek.scan.Scanner
import app.liber.server.idTauglichFuer
import app.liber.server.quelle.ShelfmarkClient
import app.liber.shared.AnfrageStand
import app.liber.shared.Art
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Fix-Welle C, I2: Unter `nativ` speichert der Abgleich nur Buch-IDs, die auch der ABS-Weg kennt; ein Buch mit
 * eigener (nicht übernommener) ID wird übersprungen und später erneut versucht.
 */
class AbgleichNativTest {
    private val ordner = Files.createTempDirectory("liber-abgleich-nativ")
    private val db = AnfrageDb(ordner.resolve("liber.db"))
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val fertig = "1:https://indexer.test/details/h1"
    private val einst = Einstellungen(0, "http://abs.test", Paths.get("/tmp/medien"), Paths.get("/tmp/cache"))

    @AfterTest
    fun aufraeumen() {
        db.close()
        ordner.toFile().deleteRecursively()
    }

    private fun fixture(name: String): String = checkNotNull(javaClass.getResource(name)) { "Fixture fehlt: $name" }.readText()

    private val shelfmark = ShelfmarkClient(
        "http://shelfmark.test",
        ShelfmarkClient.httpClient(MockEngine { respond(fixture("/shelfmark/aktivitaet.json"), HttpStatusCode.OK, json) }),
    )

    /** Ein frisches Hörbuch «Die Verwandlung» mit der ID li_neu. */
    private val bibliothek = Backend.abs(
        AbsClient(
            "http://abs.test",
            AbsClient.httpClient(MockEngine { req ->
                when {
                    req.method == HttpMethod.Post -> respond("", HttpStatusCode.OK)
                    req.url.encodedPath == "/api/libraries" -> respond(fixture("/abs/libraries.json"), HttpStatusCode.OK, json)
                    req.url.encodedPath == "/api/libraries/lib_buecher/items" -> respond(
                        """{"results":[{"id":"li_neu","addedAt":5000000,"media":{"metadata":{"title":"Die Verwandlung",""" +
                            """"authorName":"Franz Kafka"},"numAudioFiles":2}}]}""",
                        HttpStatusCode.OK, json,
                    )
                    req.url.encodedPath == "/api/me" -> respond(fixture("/abs/me.json"), HttpStatusCode.OK, json)
                    else -> respond("", HttpStatusCode.NotFound)
                }
            }),
        ),
        einst,
    ).bibliothek

    private val admin = Aufrufer("ADMIN-TOKEN") { Ich("u", "u") }

    @Test
    fun nichtUebernommeneIdWirdNichtGespeichert() = runBlocking {
        val a = db.anlegen("u", "hardcover:1001", "Die Verwandlung", listOf("Franz Kafka"), Art.HOERBUCH, fertig, jetzt = 4_000_000)
        var tauglich = false
        val abgleich = Abgleich(db, shelfmark, bibliothek, hintergrund = admin, uhr = { 4_100_000 }, idTauglich = { tauglich })
        abgleich.einmal()
        val zuerst = db.eigene("u", a.id)!!
        assertEquals(AnfrageStand.FERTIG, zuerst.stand, "übersprungen, bleibt offen")
        assertNull(zuerst.buchId)
        // Später (z. B. nach der Umschlüsselung auf die ABS-ID) passt die ID: dann zugeordnet.
        tauglich = true
        abgleich.einmal()
        val danach = db.eigene("u", a.id)!!
        assertEquals(AnfrageStand.IN_BIBLIOTHEK, danach.stand)
        assertEquals("li_neu", danach.buchId)
    }

    @Test
    fun tauglichNurUnterNativUndNurUebernommeneIds() = runBlocking {
        val buecherPfad = Files.createDirectories(ordner.resolve("buecher"))
        TestMedien.epub(buecherPfad.resolve("Abs.epub"), titel = "Abs")
        TestMedien.epub(buecherPfad.resolve("Eigen.epub"), titel = "Eigen")
        val bib = BibliothekDb(db)
        val wurzel = bib.wurzel(buecherPfad, WurzelArt.BUECHER)
        val quelle = AbsIdQuelle { listOf(AbsItemPfad("li_abs", buecherPfad.resolve("Abs.epub").toString())) }
        Scanner(bib, listOf(wurzel), Extraktion(), CoverAblage(ordner.resolve("state"), ordner.resolve("cache")), absIds = quelle, absWartenMs = 0)
            .vollscan()
        val eigen = bib.zeilen().single { it.buch.relPfad == "Eigen.epub" }.buch.id

        val nativ = idTauglichFuer(BackendArt.NATIV, bib)
        assertTrue(nativ("li_abs"))
        assertFalse(nativ(eigen), "eigene ID kennt der ABS-Weg nicht")
        assertTrue(nativ("li_nur_in_abs"), "ABS-Bücher (Nicht-Admin-Weg) sind nie in buch")
        val abs = idTauglichFuer(BackendArt.ABS, bib)
        assertTrue(abs(eigen), "unter abs kommen alle IDs aus ABS")
        assertTrue(idTauglichFuer(BackendArt.NATIV, null)("x"))
    }
}
