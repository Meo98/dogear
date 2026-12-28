package app.liber.app.verwaltung

import app.liber.app.beendenUndMainZuruecksetzen
import app.liber.app.daten.ServerApi
import app.liber.app.testApi
import app.liber.app.testBuch
import app.liber.app.ui.Laden
import app.liber.shared.EntfernGrund
import app.liber.shared.LiberJson
import app.liber.shared.VerwaltungUebersicht
import app.liber.shared.VerwaltungsEintrag
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class VerwaltungViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val viewModels = mutableListOf<VerwaltungViewModel>()

    @BeforeTest fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun ende() = beendenUndMainZuruecksetzen(viewModels)

    private fun neu(api: ServerApi) = VerwaltungViewModel(api).also { viewModels += it }

    private fun eintrag(nr: Int, fehlt: Boolean = false) = VerwaltungsEintrag(testBuch(nr), "Ordner/Buch $nr", fehlt, false)

    private fun uebersicht(vararg fehlend: VerwaltungsEintrag) =
        VerwaltungUebersicht(fehlend.toList(), listOf(listOf(eintrag(2), eintrag(3))), listOf(eintrag(4)))

    private fun text(u: VerwaltungUebersicht) = LiberJson.encodeToString(VerwaltungUebersicht.serializer(), u)

    /** Aufzeichnung «METHODE pfad?query» aller Anfragen. */
    private val anfragen: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private suspend fun fertig(vm: VerwaltungViewModel) =
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } as Laden.Fertig<VerwaltungUebersicht> }.wert

    @Test
    fun `laedtUebersicht`() = runBlocking {
        val u = uebersicht(eintrag(1, fehlt = true))
        val api = testApi { req ->
            anfragen += "${req.method.value} ${req.url.encodedPath}"
            respond(text(u), HttpStatusCode.OK, json)
        }
        val vm = neu(api)
        assertEquals(u, fertig(vm))
        assertEquals(listOf("GET /api/verwaltung/uebersicht"), anfragen.toList())
        assertNull(vm.meldung.value)
        assertNull(vm.frage.value)
    }

    @Test
    fun `fehlerUndNochmals`() = runBlocking {
        var kaputt = true
        val u = uebersicht()
        val api = testApi {
            if (kaputt) respond("""{"meldung":"ABS antwortet nicht"}""", HttpStatusCode.BadGateway, json)
            else respond(text(u), HttpStatusCode.OK, json)
        }
        val vm = neu(api)
        assertEquals(Laden.Fehler("ABS antwortet nicht"), withTimeout(5000) { vm.zustand.first { it is Laden.Fehler } })
        kaputt = false
        vm.nochmals()
        assertEquals(u, fertig(vm))
    }

    @Test
    fun `entfernenNurNachBestaetigung`() = runBlocking {
        val e = eintrag(1, fehlt = true)
        val api = testApi { req ->
            anfragen += "${req.method.value} ${req.url.encodedPath}"
            respond(text(uebersicht(e)), HttpStatusCode.OK, json)
        }
        val vm = neu(api)
        fertig(vm)
        vm.entfernenFragen(e, EntfernGrund.FEHLT)
        assertEquals(e to EntfernGrund.FEHLT, vm.frage.value)
        // Abbrechen schickt nichts.
        vm.abbrechen()
        assertNull(vm.frage.value)
        delay(100)
        assertTrue(anfragen.none { it.startsWith("DELETE") }, "$anfragen")
        // Ohne offene Frage tut Bestätigen nichts.
        vm.bestaetigen()
        delay(100)
        assertTrue(anfragen.none { it.startsWith("DELETE") }, "$anfragen")
    }

    @Test
    fun `entfernenLaedtNeu`() = runBlocking {
        val e = eintrag(1, fehlt = true)
        var entfernt = false
        val api = testApi { req ->
            anfragen += "${req.method.value} ${req.url.encodedPath}?${req.url.encodedQuery}"
            if (req.method == HttpMethod.Delete) {
                entfernt = true
                respond("", HttpStatusCode.NoContent)
            } else {
                respond(text(if (entfernt) uebersicht() else uebersicht(e)), HttpStatusCode.OK, json)
            }
        }
        val vm = neu(api)
        assertEquals(listOf(e), fertig(vm).fehlend)
        vm.entfernenFragen(e, EntfernGrund.DOPPELT)
        vm.bestaetigen()
        assertEquals("Eintrag entfernt", withTimeout(5000) { vm.meldung.first { it != null } })
        assertNull(vm.frage.value)
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig && it.wert.fehlend.isEmpty() } }
        assertEquals(
            listOf("GET /api/verwaltung/uebersicht?", "DELETE /api/verwaltung/eintrag/b1?grund=doppelt", "GET /api/verwaltung/uebersicht?"),
            anfragen.toList(),
        )
        vm.meldungGezeigt()
        assertNull(vm.meldung.value)
    }

    @Test
    fun `konflikt409MeldungUndNeuLaden`() = runBlocking {
        for ((status, text) in listOf(
            HttpStatusCode.Conflict to "Eintrag hat sich geändert – Liste neu geladen",
            HttpStatusCode.NotFound to "Eintrag nicht gefunden",
        )) {
            anfragen.clear()
            val e = eintrag(1, fehlt = true)
            val api = testApi { req ->
                anfragen += "${req.method.value} ${req.url.encodedPath}"
                if (req.method == HttpMethod.Delete) respond("""{"meldung":"$text"}""", status, json)
                else respond(text(uebersicht(e)), HttpStatusCode.OK, json)
            }
            val vm = neu(api)
            fertig(vm)
            vm.entfernenFragen(e, EntfernGrund.FEHLT)
            vm.bestaetigen()
            assertEquals(text, withTimeout(5000) { vm.meldung.first { it != null } })
            assertNull(vm.frage.value)
            withTimeout(5000) { while (anfragen.count { it.startsWith("GET") } < 2) delay(10) }
        }
    }

    @Test
    fun `andererFehlerLaedtNichtNeu`() = runBlocking {
        val e = eintrag(1, fehlt = true)
        val api = testApi { req ->
            anfragen += "${req.method.value} ${req.url.encodedPath}"
            if (req.method == HttpMethod.Delete) respond("""{"meldung":"Prüfmodus"}""", HttpStatusCode.ServiceUnavailable, json)
            else respond(text(uebersicht(e)), HttpStatusCode.OK, json)
        }
        val vm = neu(api)
        fertig(vm)
        vm.entfernenFragen(e, EntfernGrund.FEHLT)
        vm.bestaetigen()
        assertEquals("Prüfmodus", withTimeout(5000) { vm.meldung.first { it != null } })
        delay(100)
        assertEquals(1, anfragen.count { it.startsWith("GET") })
    }

    @Test
    fun `scanMeldung`() = runBlocking {
        var scanStatus = HttpStatusCode.Accepted
        val api = testApi { req ->
            anfragen += "${req.method.value} ${req.url.encodedPath}"
            if (req.method == HttpMethod.Post) {
                if (scanStatus == HttpStatusCode.Accepted) respond("", scanStatus)
                else respond("""{"meldung":"ABS antwortet nicht"}""", scanStatus, json)
            } else {
                respond(text(uebersicht()), HttpStatusCode.OK, json)
            }
        }
        val vm = neu(api)
        fertig(vm)
        vm.scannen()
        assertEquals(SCAN_GESTARTET, withTimeout(5000) { vm.meldung.first { it != null } })
        assertEquals("Scan gestartet – neue und fehlende Bücher erscheinen nach einigen Minuten.", SCAN_GESTARTET)
        withTimeout(5000) { vm.scannt.first { !it } }
        assertTrue("POST /api/verwaltung/scan" in anfragen)

        vm.meldungGezeigt()
        scanStatus = HttpStatusCode.BadGateway
        vm.scannen()
        assertEquals("ABS antwortet nicht", withTimeout(5000) { vm.meldung.first { it != null } })
    }

    @Test
    fun `nach403RechteVeraltet`() = runBlocking {
        val e = eintrag(1, fehlt = true)
        val api = testApi { req ->
            when (req.method) {
                HttpMethod.Get -> respond(text(uebersicht(e)), HttpStatusCode.OK, json)
                HttpMethod.Post -> respond("", HttpStatusCode.Forbidden)
                else -> respond("""{"meldung":"Keine Berechtigung"}""", HttpStatusCode.Forbidden, json)
            }
        }
        val vm = neu(api)
        fertig(vm)

        val ersterHinweis = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5000) { vm.rechteVeraltet.first() } }
        vm.entfernenFragen(e, EntfernGrund.FEHLT)
        vm.bestaetigen()
        ersterHinweis.await()
        assertEquals("Keine Berechtigung", withTimeout(5000) { vm.meldung.first { it != null } })

        vm.meldungGezeigt()
        val zweiterHinweis = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5000) { vm.rechteVeraltet.first() } }
        vm.scannen()
        zweiterHinweis.await()
        assertEquals("Keine Berechtigung", withTimeout(5000) { vm.meldung.first { it != null } })
    }
}
