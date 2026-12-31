package app.liber.app.daten

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.work.testing.WorkManagerTestInitHelper
import app.liber.app.daten.lokal.Download
import app.liber.app.daten.lokal.DownloadZustand
import app.liber.app.daten.lokal.LiberDb
import app.liber.app.daten.lokal.LokalerStand
import app.liber.app.daten.sync.FortschrittSpeicher
import app.liber.app.offline.DownloadAblage
import app.liber.app.offline.DownloadLauf
import app.liber.app.offline.Herunterlader
import app.liber.app.offline.LaufErgebnis
import app.liber.shared.BuchDetail
import app.liber.shared.BuchFormat
import app.liber.shared.BuchKurz
import app.liber.shared.FortschrittSetzen
import app.liber.shared.LiberJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Umschalten von ABS auf eigene Konten (Etappe 3): ABS-Tokens werden nicht übernommen, also antwortet der Server
 * jedem alten Token mit 401. Die App muss zur Anmeldung zurück, darf dabei aber weder offene Stände noch Downloads
 * verlieren; beide hängen am Konto-Schlüssel `<url>|<benutzer>`, und der bleibt nach der Neuanmeldung gleich.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UmschaltenTest {
    private val kontext = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(kontext, LiberDb::class.java).allowMainThreadQueries().build()
        .also { it.openHelper.writableDatabase }
    private val ablage = DownloadAblage(kontext, db.downloads())

    private val url = "https://x.test"
    private val konto = "$url|Leser1"
    private val sitzung = run {
        val datei = File.createTempFile("sitzung", ".preferences_pb").also { it.delete(); it.deleteOnExit() }
        Sitzung(PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO)) { datei })
    }

    /** Alle Anfragen in Reihenfolge, mit dem Text eines PUT-Körpers. */
    private val anfragen = Collections.synchronizedList(mutableListOf<Pair<HttpRequestData, String?>>())

    /** false = der Server kennt das Token nicht (401 auf alles), true = angemeldet (GET-Stand 204, PUT 204). */
    @Volatile
    private var angemeldet = false

    private val api = ServerApi(
        neuerHttpClient(
            MockEngine { anfrage ->
                anfragen += anfrage to (anfrage.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString()
                respond("", if (angemeldet) HttpStatusCode.NoContent else HttpStatusCode.Unauthorized)
            },
        ),
        sitzung,
    )

    private val fortschritt = FortschrittSpeicher(
        server = api,
        staende = db.staende(),
        konto = { sitzung.zustand.first()?.let { "${it.serverUrl}|${it.benutzer}" } },
        uhr = { 5_000L },
        syncAnstossen = {},
    )

    @Before
    fun vor() {
        WorkManagerTestInitHelper.initializeTestWorkManager(kontext)
        runBlocking { sitzung.speichern(url, "alt", "Leser1") }
    }

    @After
    fun zu() {
        db.close()
        File(kontext.filesDir, "downloads").deleteRecursively()
    }

    private fun detail(id: String, format: BuchFormat) =
        BuchDetail(BuchKurz(id, "Titel $id", null, null, format, 1, null), null, null, null, 10)

    private suspend fun zeile(id: String, format: BuchFormat, zustand: DownloadZustand) = db.downloads().speichern(
        Download(
            id, "Titel $id", format, LiberJson.encodeToString(BuchDetail.serializer(), detail(id, format)),
            zustand, if (zustand == DownloadZustand.FERTIG) 1f else 0f, 0, null, 1,
        ),
    )

    /** Legt die Dateien eines Downloads an und liefert sie. */
    private fun dateien(id: String, vararg namen: String): List<File> = namen.map { name ->
        File(kontext.filesDir, "downloads/$id/$name").also {
            it.parentFile!!.mkdirs()
            it.writeText("$id/$name")
        }
    }

    private suspend fun fertigesEbookUndHoerbuch(): List<File> {
        zeile("e1", BuchFormat.EPUB, DownloadZustand.FERTIG)
        zeile("h1", BuchFormat.HOERBUCH, DownloadZustand.FERTIG)
        return dateien("e1", "detail.json", "buch.epub") +
            dateien("h1", "detail.json", "inhalt.json", "spuren/0.audio", "spuren/1.audio")
    }

    private suspend fun downloadsUnversehrt(dateien: List<File>, vararg ids: String) {
        for (id in ids) assertEquals(DownloadZustand.FERTIG, assertNotNull(db.downloads().holen(id), id).zustand, id)
        for (f in dateien) assertTrue(f.isFile, "$f fehlt")
    }

    @Test
    fun altesTokenFuehrtZurAnmeldungOhneVerlust() = runBlocking {
        val dateien = fertigesEbookUndHoerbuch()
        val offen = LiberJson.encodeToString(FortschrittSetzen.serializer(), FortschrittSetzen(0.42, null))
        db.staende().speichern(LokalerStand(konto, "e1", offen, 4_000L, true, false, null))

        // Altes ABS-Token: der Abgleich und ein Bibliotheksaufruf scheitern mit 401.
        fortschritt.abgleichen()
        assertFailsWith<ApiFehler.AnmeldungAbgelaufen> { api.bibliothek() }
        assertNull(sitzung.zustand.first(), "nach 401 zurück zur Anmeldung")

        // Nichts geht verloren, auch nicht beim Aufräumen des nächsten App-Starts.
        assertTrue(assertNotNull(db.staende().holen(konto, "e1")).offen, "Stand nicht mehr offen")
        downloadsUnversehrt(dateien, "e1", "h1")
        ablage.verwaisteWegraeumen()
        downloadsUnversehrt(dateien, "e1", "h1")

        // Neu angemeldet mit demselben Namen: der offene Stand geht genau einmal hinaus, kein Download startet.
        sitzung.speichern(url, "neu", "Leser1")
        angemeldet = true
        anfragen.clear()
        fortschritt.abgleichen()

        val puts = anfragen.filter { it.first.method == HttpMethod.Put }
        assertEquals(1, puts.size, "PUTs: ${puts.map { it.first.url }}")
        val (put, koerper) = puts.single()
        assertEquals("/api/buch/e1/fortschritt", put.url.encodedPath)
        assertEquals("Bearer neu", put.headers["Authorization"])
        assertEquals(0.42, LiberJson.decodeFromString(FortschrittSetzen.serializer(), assertNotNull(koerper)).anteil)
        val gets = anfragen.filter { it.first.method == HttpMethod.Get }.map { it.first.url.encodedPath }
        assertTrue(gets.all { it == "/api/buch/e1/fortschritt" }, "unerwartete GETs: $gets")
        assertTrue(!assertNotNull(db.staende().holen(konto, "e1")).offen)
        downloadsUnversehrt(dateien, "e1", "h1")
    }

    @Test
    fun laufenderDownloadBei401() = runBlocking {
        val dateien = fertigesEbookUndHoerbuch()
        zeile("e2", BuchFormat.EPUB, DownloadZustand.WARTET)
        val herunterlader = Herunterlader(api, ablage.ordner, { Long.MAX_VALUE / 2 }, fortschritt::merken)
        val lauf = DownloadLauf(db.downloads(), ablage.ordner, { Long.MAX_VALUE / 2 }, { 0L }, { _, _ -> }, herunterlader::laden)

        assertEquals(LaufErgebnis.FEHLER, lauf.ausfuehren("e2", 0) { false })

        val e2 = assertNotNull(db.downloads().holen("e2"))
        assertEquals(DownloadZustand.FEHLER, e2.zustand)
        assertEquals("Anmeldung abgelaufen", e2.fehler)
        assertNull(sitzung.zustand.first())
        downloadsUnversehrt(dateien, "e1", "h1")
        ablage.verwaisteWegraeumen()
        downloadsUnversehrt(dateien, "e1", "h1")
    }
}
