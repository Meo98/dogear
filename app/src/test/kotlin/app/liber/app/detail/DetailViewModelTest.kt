package app.liber.app.detail

import androidx.room.Room
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.liber.app.daten.lokal.LiberDb
import app.liber.app.daten.lokal.Download
import app.liber.app.daten.lokal.DownloadZustand
import app.liber.app.daten.sync.FortschrittWeg
import app.liber.app.offline.DownloadAblage
import app.liber.app.beendenUndMainZuruecksetzen
import app.liber.app.testApi
import app.liber.app.ui.Laden
import app.liber.shared.BuchDetail
import app.liber.shared.BuchFormat
import app.liber.shared.BuchKurz
import app.liber.shared.LiberJson
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import app.liber.shared.Art
import app.liber.shared.FalscheVersion
import app.liber.shared.Fehler
import app.liber.shared.VerwaltungsRechte
import app.liber.app.verwaltung.CoverFehler
import kotlinx.coroutines.launch
import io.ktor.http.HttpMethod
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DetailViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val kontext = RuntimeEnvironment.getApplication()
    private lateinit var db: LiberDb
    private lateinit var ablage: DownloadAblage

    private val epub = BuchDetail(BuchKurz("b1", "Titel", null, null, BuchFormat.EPUB, 1, 0.3), null, null, null, 10)
    private val hoerbuch = BuchDetail(BuchKurz("h1", "Hörbuch", null, null, BuchFormat.HOERBUCH, 1, 0.3), null, null, 3600.0, 10)

    private val gesendet = CopyOnWriteArrayList<Triple<String, FortschrittSetzen, Boolean>>()
    private val weg = object : FortschrittWeg {
        override suspend fun lesen(buchId: String): Fortschritt? = null
        override suspend fun schreiben(buchId: String, f: FortschrittSetzen, ausdruecklich: Boolean) {
            gesendet += Triple(buchId, f, ausdruecklich)
        }
    }

    @BeforeTest
    fun start() {
        Dispatchers.setMain(dispatcher)
        WorkManagerTestInitHelper.initializeTestWorkManager(kontext)
        db = Room.inMemoryDatabaseBuilder(kontext, LiberDb::class.java).allowMainThreadQueries().build()
        // Room 2.6: DB auf dem Test-Thread öffnen, sonst kann close() gegen einen trägen Öffner verklemmen.
        db.openHelper.writableDatabase
        ablage = DownloadAblage(kontext, db.downloads())
    }

    private val viewModels = mutableListOf<DetailViewModel>()

    /** Rechte wie für die bisherigen Tests: löschen darf das Konto. */
    private val mitLoeschen = VerwaltungsRechte.KEINE.copy(loeschen = true)

    private fun neu(
        api: app.liber.app.daten.ServerApi,
        ablage: DownloadAblage,
        weg: FortschrittWeg,
        id: String,
        rechte: VerwaltungsRechte = mitLoeschen,
    ) = DetailViewModel(api, ablage, weg, id, rechte).also { viewModels += it }

    @AfterTest
    fun ende() {
        // Laufende Room-Flows und Aufrufe der ViewModels zuerst beenden und abwarten, sonst hängt db.close()
        // bzw. ein später zurückkehrender Aufruf trifft das schon zurückgesetzte Dispatchers.Main.
        beendenUndMainZuruecksetzen(viewModels)
        db.close()
        File(kontext.filesDir, "downloads").deleteRecursively()
    }

    private fun offlineApi() = testApi { throw IOException("kein Netz") }

    private fun onlineApi(d: BuchDetail) = testApi {
        respond(
            LiberJson.encodeToString(BuchDetail.serializer(), d),
            HttpStatusCode.OK,
            headersOf(HttpHeaders.ContentType, "application/json"),
        )
    }

    private fun zeile(d: BuchDetail, zustand: DownloadZustand) = Download(
        d.kurz.id, d.kurz.titel, d.kurz.format, LiberJson.encodeToString(BuchDetail.serializer(), d),
        zustand, 1f, 5, null, 1,
    )

    @Test
    fun offlineZeigtLokalesDetail() = runBlocking<Unit> {
        db.downloads().speichern(zeile(epub, DownloadZustand.FERTIG))
        val vm = neu(offlineApi(), ablage, weg, "b1")
        val z = withTimeout(5000) { vm.zustand.first { it !is Laden.Laeuft } }
        assertEquals(Laden.Fertig(epub), z)
        assertEquals(DownloadZustand.FERTIG, withTimeout(5000) { vm.download.first { it != null } }!!.zustand)
    }

    @Test
    fun offlineOhneDownloadZeigtFehler() = runBlocking<Unit> {
        val vm = neu(offlineApi(), ablage, weg, "b1")
        val z = withTimeout(5000) { vm.zustand.first { it !is Laden.Laeuft } }
        assertIs<Laden.Fehler>(z)
    }

    @Test
    fun herunterladenStartetAblage() = runBlocking<Unit> {
        val vm = neu(onlineApi(epub), ablage, weg, "b1")
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        // Erst nach dem Ende von herunterladen() ist auch die Arbeit eingereiht (die Zeile steht davor).
        vm.herunterladen().join()
        val d = withTimeout(5000) { vm.download.first { it != null } }
        assertEquals(DownloadZustand.WARTET, d!!.zustand)
        val arbeit = WorkManager.getInstance(kontext).getWorkInfosForUniqueWork("download-b1").get()
        assertEquals(1, arbeit.size)
        assertEquals(WorkInfo.State.ENQUEUED, arbeit.single().state)
    }

    @Test
    fun loeschenRaeumtDownloadAb() = runBlocking<Unit> {
        db.downloads().speichern(zeile(epub, DownloadZustand.FERTIG))
        val vm = neu(onlineApi(epub), ablage, weg, "b1")
        withTimeout(5000) { vm.download.first { it != null } }
        vm.loeschen()
        withTimeout(5000) { vm.download.first { it == null } }
        assertNull(db.downloads().holen("b1"))
    }

    @Test
    fun vonVornIstAusdruecklich() = runBlocking<Unit> {
        val vm = neu(onlineApi(epub), ablage, weg, "b1")
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        vm.vonVorn(istHoerbuch = false).join()
        val (id, f, ausdruecklich) = assertNotNull(gesendet.singleOrNull())
        assertEquals("b1", id)
        assertEquals(FortschrittSetzen(anteil = 0.0, locator = null, sekunden = null, vonVorn = true), f)
        assertEquals(true, ausdruecklich)
    }

    private fun scheiternderWeg(bleibtOffen: Boolean) = object : FortschrittWeg {
        override suspend fun lesen(buchId: String): Fortschritt? = null
        override suspend fun schreiben(buchId: String, f: FortschrittSetzen, ausdruecklich: Boolean) =
            throw app.liber.app.daten.ApiFehler.Server("Fehler 500")
        override suspend fun offen(buchId: String) = bleibtOffen
    }

    @Test
    fun vonVornWirdNachgeholtWennStandOffenBleibt() = runBlocking<Unit> {
        val vm = neu(onlineApi(epub), ablage, scheiternderWeg(bleibtOffen = true), "b1")
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        vm.vonVorn(istHoerbuch = false).join()
        assertEquals("Zurücksetzen wird nachgeholt", vm.meldung.value)
    }

    @Test
    fun vonVornFehlerWirdGemeldet() = runBlocking<Unit> {
        val scheitert = scheiternderWeg(bleibtOffen = false)
        val vm = neu(onlineApi(epub), ablage, scheitert, "b1")
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        assertEquals(null, vm.meldung.value)
        vm.vonVorn(istHoerbuch = false).join()
        assertEquals("Zurücksetzen fehlgeschlagen: Fehler 500", vm.meldung.value)
        vm.meldungGezeigt()
        assertEquals(null, vm.meldung.value)
    }

    @Test
    fun vonVornHoerbuchSetztSekundenNull() = runBlocking<Unit> {
        val vm = neu(onlineApi(hoerbuch), ablage, weg, "h1")
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        vm.vonVorn(istHoerbuch = true).join()
        val (_, f, ausdruecklich) = gesendet.single()
        assertEquals(0.0, f.sekunden)
        assertEquals(true, f.vonVorn)
        assertEquals(true, ausdruecklich)
    }

    @Test
    fun vonVornWartetErstAufVorher() = runBlocking<Unit> {
        val vm = neu(onlineApi(hoerbuch), ablage, weg, "h1")
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        val frei = kotlinx.coroutines.CompletableDeferred<Unit>()
        val job = vm.vonVorn(istHoerbuch = true) { frei.await() }
        // Solange der Dienst sein letztes Speichern nicht beendet hat, darf der Reset nicht gehen.
        kotlinx.coroutines.delay(200)
        assertEquals(0, gesendet.size)
        frei.complete(Unit)
        job.join()
        assertEquals(1, gesendet.size)
    }

    @Test
    fun loeschenBehaeltDenLokalenStand() = runBlocking<Unit> {
        db.downloads().speichern(zeile(epub, DownloadZustand.FERTIG))
        val stand = app.liber.app.daten.lokal.LokalerStand("K1", "b1", "{}", 1, false, false, null)
        db.staende().speichern(stand)
        val vm = neu(onlineApi(epub), ablage, weg, "b1")
        withTimeout(5000) { vm.download.first { it != null } }
        vm.loeschen().join()
        assertNull(db.downloads().holen("b1"))
        assertEquals(stand, db.staende().holen("K1", "b1"))
    }

    // --- Aus der Bibliothek löschen / «Falsches Buch» (nur MockEngine, nie echte Löschungen) ---

    private val angefordertesEpub = epub.copy(ausAnfrage = true)
    private val ereignisse = CopyOnWriteArrayList<String>()
    private val jsonKopf = headersOf(HttpHeaders.ContentType, "application/json")

    /** Server, der Löschungen nur aufzeichnet; [loeschStatus] antwortet auf DELETE und POST …/falsch. */
    private fun loeschApi(
        d: BuchDetail,
        loeschStatus: HttpStatusCode = HttpStatusCode.NoContent,
        falsch: FalscheVersion = FalscheVersion("hardcover:1001", Art.HOERBUCH, "Gesuchter Titel", listOf("Gesuchte Autorin")),
    ) = testApi { req ->
        val pfad = req.url.encodedPath
        when {
            req.method == HttpMethod.Delete && pfad == "/api/buch/${d.kurz.id}" -> {
                ereignisse += "DELETE $pfad"
                if (loeschStatus.value < 300) respond("", loeschStatus)
                else respond(LiberJson.encodeToString(Fehler.serializer(), Fehler("Keine Berechtigung zum Löschen")), loeschStatus, jsonKopf)
            }
            req.method == HttpMethod.Post && pfad == "/api/buch/${d.kurz.id}/falsch" -> {
                ereignisse += "POST $pfad"
                respond(LiberJson.encodeToString(FalscheVersion.serializer(), falsch), HttpStatusCode.OK, jsonKopf)
            }
            pfad == "/api/quelle/angebote" -> {
                ereignisse += "ANGEBOTE ${req.url.parameters["quelleId"]} ${req.url.parameters["art"]}"
                respond("[]", HttpStatusCode.OK, jsonKopf)
            }
            else -> respond(LiberJson.encodeToString(BuchDetail.serializer(), d), HttpStatusCode.OK, jsonKopf)
        }
    }

    @Test
    fun loeschenNurMitRecht() = runBlocking<Unit> {
        val vm = neu(loeschApi(epub), ablage, weg, "b1", rechte = VerwaltungsRechte.KEINE.copy(aendern = true))
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        // Ohne «loeschen» fragt das Detail nicht, und «Bestätigen» löscht nichts.
        vm.loeschenFragen()
        assertNull(vm.frage.value)
        vm.bestaetigen().join()
        assertEquals(emptyList(), ereignisse.toList())
        // Kommt das Recht dazu (neu geladene Rechte), geht es.
        vm.rechteSetzen(mitLoeschen)
        vm.loeschenFragen()
        assertEquals(LoeschFrage.LOESCHEN, vm.frage.value)
    }

    @Test
    fun coverHochladenMeldetKlar() = runBlocking<Unit> {
        // Antworten des Cover-Uploads der Reihe nach; ohne Body = ohne Liber-Meldung (z. B. ein Proxy).
        val antworten = ArrayDeque(
            listOf(
                HttpStatusCode.NoContent to null,
                HttpStatusCode.PayloadTooLarge to null,
                HttpStatusCode.UnsupportedMediaType to null,
                HttpStatusCode.LengthRequired to null,
                HttpStatusCode.Conflict to """{"meldung":"Cover liegen im Buchordner"}""",
                HttpStatusCode.PayloadTooLarge to """{"meldung":"Vom Server"}""",
            ),
        )
        val uploads = CopyOnWriteArrayList<String>()
        val api = testApi { req ->
            if (req.method == HttpMethod.Put) {
                uploads += "${req.url.encodedPath} ${req.body.contentType}"
                val (status, body) = antworten.removeFirst()
                respond(body ?: "", status, if (body != null) jsonKopf else io.ktor.http.Headers.Empty)
            } else {
                respond(LiberJson.encodeToString(BuchDetail.serializer(), epub), HttpStatusCode.OK, jsonKopf)
            }
        }
        val rechte = VerwaltungsRechte.KEINE.copy(aendern = true, hochladen = true)
        val vm = neu(api, ablage, weg, "b1", rechte)
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        val veraltet = CopyOnWriteArrayList<Unit>()
        val sammler = launch(Dispatchers.Unconfined) { vm.rechteVeraltet.collect { veraltet += it } }
        val bild = { byteArrayOf(1, 2, 3) to "image/jpeg" }

        vm.coverHochladen { bild() }.join()
        assertEquals("Cover geändert", vm.meldung.value)
        assertEquals(1, vm.coverVersion.value)
        assertEquals(listOf("/api/verwaltung/buch/b1/cover image/jpeg"), uploads.toList())
        val texte = mutableListOf<String?>()
        repeat(5) {
            vm.meldungGezeigt()
            vm.coverHochladen { bild() }.join()
            texte += vm.meldung.value
        }
        assertEquals(
            listOf<String?>(
                "Cover zu gross (höchstens 10 MB)",
                "Nur JPEG, PNG oder WebP",
                "Upload ohne Längenangabe abgelehnt",
                "Cover liegen im Buchordner",
                "Vom Server",
            ),
            texte,
        )
        // Nur der 409 (Cover im Buchordner) lässt die Rechte neu laden; die Version bleibt bei Fehlern.
        assertEquals(1, veraltet.size)
        assertEquals(1, vm.coverVersion.value)
        assertEquals(false, vm.laedtHoch.value)

        // Scheitert schon das Vorbereiten, geht nichts an den Server.
        vm.meldungGezeigt()
        vm.coverHochladen { throw CoverFehler("Cover zu gross (höchstens 10 MB)") }.join()
        assertEquals("Cover zu gross (höchstens 10 MB)", vm.meldung.value)
        assertEquals(6, uploads.size)
        sammler.cancel()
    }

    @Test
    fun loeschDialogFlussOhneAnfrageNurLoeschen() = runBlocking<Unit> {
        val vm = neu(loeschApi(epub), ablage, weg, "b1")
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        vm.falschFragen() // nicht über Liber angefordert: keine Rückfrage
        assertNull(vm.frage.value)
        vm.loeschenFragen()
        assertEquals(LoeschFrage.LOESCHEN, vm.frage.value)
        vm.frageAbbrechen()
        assertNull(vm.frage.value)
        // Ohne offene Frage löscht «Bestätigen» nichts.
        vm.bestaetigen().join()
        assertEquals(emptyList(), ereignisse.toList())
        assertEquals(false, vm.geloescht.value)
    }

    @Test
    fun loeschenStopptWiedergabeLoeschtDownloadUndBehaeltStand() = runBlocking<Unit> {
        db.downloads().speichern(zeile(epub, DownloadZustand.FERTIG))
        val stand = app.liber.app.daten.lokal.LokalerStand("K1", "b1", "{}", 1, false, false, null)
        db.staende().speichern(stand)
        val vm = neu(loeschApi(epub), ablage, weg, "b1")
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        withTimeout(5000) { vm.download.first { it != null } }
        vm.loeschenFragen()
        vm.bestaetigen(vorher = { ereignisse += "STOPP" }).join()
        // Wiedergabe endet vor dem Löschen am Server.
        assertEquals(listOf("STOPP", "DELETE /api/buch/b1"), ereignisse.toList())
        assertNull(db.downloads().holen("b1"))
        assertEquals(stand, db.staende().holen("K1", "b1"))
        assertEquals(true, vm.geloescht.value)
        assertNull(vm.anforderer.blatt.value)
        assertNull(vm.frage.value)
    }

    @Test
    fun loeschenOhneRechtMeldetUndBehaeltDownload() = runBlocking<Unit> {
        db.downloads().speichern(zeile(epub, DownloadZustand.FERTIG))
        val vm = neu(loeschApi(epub, HttpStatusCode.Forbidden), ablage, weg, "b1")
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        vm.loeschenFragen()
        vm.bestaetigen().join()
        assertEquals("Keine Berechtigung zum Löschen", vm.meldung.value)
        assertEquals(false, vm.geloescht.value)
        assertEquals(false, vm.loescht.value)
        assertNotNull(db.downloads().holen("b1"))
    }

    @Test
    fun falschesBuchLoeschtUndOeffnetAngeboteDerQuelle() = runBlocking<Unit> {
        db.downloads().speichern(zeile(angefordertesEpub, DownloadZustand.FERTIG))
        val vm = neu(loeschApi(angefordertesEpub), ablage, weg, "b1")
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        vm.falschFragen()
        assertEquals(LoeschFrage.FALSCH, vm.frage.value)
        vm.bestaetigen(vorher = { ereignisse += "STOPP" }).join()
        val blatt = withTimeout(5000) { vm.anforderer.blatt.first { it?.angebote is Laden.Fertig } }!!
        assertEquals("hardcover:1001", blatt.fund.quelleId)
        // Das gesuchte Buch aus der Anfrage, nicht der ABS-Titel des falschen Buchs.
        assertEquals("Gesuchter Titel", blatt.fund.titel)
        assertEquals(listOf("Gesuchte Autorin"), blatt.fund.autoren)
        assertEquals(Art.HOERBUCH, blatt.art)
        assertEquals(listOf("STOPP", "POST /api/buch/b1/falsch", "ANGEBOTE hardcover:1001 HOERBUCH"), ereignisse.toList())
        assertNull(db.downloads().holen("b1"))
        assertEquals(true, vm.geloescht.value)
    }

    @Test
    fun falschesBuchVonAltemServerNimmtDenAbsTitel() = runBlocking<Unit> {
        // Ältere Server liefern keinen Titel: dann wie bisher der Titel aus ABS.
        val vm = neu(loeschApi(angefordertesEpub, falsch = FalscheVersion("hardcover:1001", Art.BUCH)), ablage, weg, "b1")
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        vm.falschFragen()
        vm.bestaetigen().join()
        val blatt = withTimeout(5000) { vm.anforderer.blatt.first { it != null } }!!
        assertEquals("Titel", blatt.fund.titel)
    }

    /** Ablage, deren lokales Aufräumen scheitert (z. B. Datenbank kaputt). */
    private fun kaputteAblage(): DownloadAblage {
        val echt = db.downloads()
        val dao = object : app.liber.app.daten.lokal.DownloadDao by echt {
            override suspend fun loeschen(buchId: String) = throw IllegalStateException("lokal kaputt")
        }
        return DownloadAblage(kontext, dao)
    }

    @Test
    fun loeschenGiltAuchWennLokalesAufraeumenScheitert() = runBlocking<Unit> {
        // Der Server hat schon gelöscht: kein Absturz, das Buch gilt als gelöscht.
        db.downloads().speichern(zeile(epub, DownloadZustand.FERTIG))
        val vm = neu(loeschApi(epub), kaputteAblage(), weg, "b1")
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        vm.loeschenFragen()
        vm.bestaetigen().join()
        assertEquals(listOf("DELETE /api/buch/b1"), ereignisse.toList())
        assertEquals(true, vm.geloescht.value)
        assertEquals(false, vm.loescht.value)
    }

    @Test
    fun falschesBuchOeffnetBlattAuchWennLokalesAufraeumenScheitert() = runBlocking<Unit> {
        db.downloads().speichern(zeile(angefordertesEpub, DownloadZustand.FERTIG))
        val vm = neu(loeschApi(angefordertesEpub), kaputteAblage(), weg, "b1")
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        vm.falschFragen()
        vm.bestaetigen().join()
        val blatt = withTimeout(5000) { vm.anforderer.blatt.first { it != null } }!!
        assertEquals("hardcover:1001", blatt.fund.quelleId)
        assertEquals(true, vm.geloescht.value)
    }
}
