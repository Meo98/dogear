package app.liber.app.konto

import app.liber.app.beendenUndMainZuruecksetzen
import app.liber.app.testApi
import app.liber.app.testSitzung
import app.liber.app.ui.Laden
import app.liber.shared.Geraet
import app.liber.shared.LiberJson
import app.liber.shared.PasswortAendern
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class KontoViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val viewModels = mutableListOf<KontoViewModel>()

    @BeforeTest fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun ende() = beendenUndMainZuruecksetzen(viewModels)

    private suspend fun <T> warte(flow: StateFlow<T>, bis: (T) -> Boolean) = withTimeout(5000) { flow.first(bis) }

    private fun geraet(id: String, dieses: Boolean = false) = Geraet(id, "Gerät $id", 1_000, null, dieses)

    private fun liste(vararg g: Geraet) = LiberJson.encodeToString(ListSerializer(Geraet.serializer()), g.toList())

    /** Gesendete Anfragen als «METHODE pfad». */
    private val anfragen: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @Test
    fun passwortAendernErfolg() = runBlocking<Unit> {
        var body: PasswortAendern? = null
        val api = testApi { req ->
            anfragen += "${req.method.value} ${req.url.encodedPath}"
            if (req.url.encodedPath == "/api/konto/passwort") {
                body = LiberJson.decodeFromString(PasswortAendern.serializer(), (req.body as TextContent).text)
                respond("", HttpStatusCode.NoContent)
            } else {
                respond(liste(geraet("a", dieses = true)), HttpStatusCode.OK, json)
            }
        }
        val vm = KontoViewModel(api, testSitzung(), abmelden = {}).also { viewModels += it }

        // Die Wiederholung passt nicht: kein Aufruf, Meldung wie im Web.
        vm.alt("geheim-leser1"); vm.neu("neu-geheim-1"); vm.wiederholung("neu-geheim-2")
        vm.passwortAendern()
        assertEquals("Die Wiederholung passt nicht zum neuen Passwort", vm.passwort.value.fehler)
        assertTrue(anfragen.none { it.endsWith("/passwort") })

        vm.wiederholung("neu-geheim-1")
        vm.passwortAendern()
        warte(vm.meldung) { it != null }
        assertEquals("Passwort geändert", vm.meldung.value)
        assertEquals(PasswortAendern("geheim-leser1", "neu-geheim-1"), body)
        assertTrue("PUT /api/konto/passwort" in anfragen)
        // Felder geleert, kein Fehler.
        assertEquals(PasswortFormular(), vm.passwort.value)
    }

    @Test
    fun altesPasswortFalschZeigtMeldung() = runBlocking<Unit> {
        val api = testApi { req ->
            if (req.url.encodedPath == "/api/konto/passwort") {
                respond("""{"meldung":"Altes Passwort falsch"}""", HttpStatusCode.Forbidden, json)
            } else {
                respond(liste(), HttpStatusCode.OK, json)
            }
        }
        val vm = KontoViewModel(api, testSitzung(), abmelden = {}).also { viewModels += it }
        vm.alt("falsch-geheim"); vm.neu("neu-geheim-1"); vm.wiederholung("neu-geheim-1")
        vm.passwortAendern()
        // Die Meldung des Servers wörtlich, nicht «Keine Berechtigung»; die Eingaben bleiben stehen.
        val z = warte(vm.passwort) { it.fehler != null && !it.laeuft }
        assertEquals("Altes Passwort falsch", z.fehler)
        assertEquals("neu-geheim-1", z.neu)
        assertNull(vm.meldung.value)
    }

    @Test
    fun geraetAbmeldenLaedtNeu() = runBlocking<Unit> {
        var weg = false
        val api = testApi { req ->
            anfragen += "${req.method.value} ${req.url.encodedPath}"
            when {
                req.method == HttpMethod.Delete && req.url.encodedPath == "/api/konto/geraete/b" -> {
                    weg = true
                    respond("", HttpStatusCode.NoContent)
                }
                req.url.encodedPath == "/api/konto/geraete" ->
                    respond(if (weg) liste(geraet("a", true)) else liste(geraet("a", true), geraet("b")), HttpStatusCode.OK, json)
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        var abgemeldet = 0
        val vm = KontoViewModel(api, testSitzung(), abmelden = { abgemeldet++ }).also { viewModels += it }
        // Ohne starten() kein Aufruf (die Seite startet erst mit der Fähigkeit `konto`).
        assertTrue(anfragen.isEmpty())
        vm.starten()
        val vorher = (warte(vm.geraete) { it is Laden.Fertig } as Laden.Fertig).wert
        assertEquals(listOf("a", "b"), vorher.map { it.id })

        vm.geraetAbmelden(vorher[1])
        warte(vm.geraete) { (it as? Laden.Fertig)?.wert?.size == 1 }
        assertEquals("Gerät abgemeldet", warte(vm.meldung) { it != null })
        // Neu vom Server geladen, nicht nur lokal herausgenommen.
        assertEquals(listOf("GET /api/konto/geraete", "DELETE /api/konto/geraete/b", "GET /api/konto/geraete"), anfragen.toList())
        assertEquals(0, abgemeldet)

        // Dieses Gerät: wie «Abmelden» im Menü, ohne DELETE.
        vm.geraetAbmelden(vorher[0])
        assertEquals(1, abgemeldet)
        assertEquals(3, anfragen.size)
    }

    @Test
    fun ueberallAbmeldenMeldetAb() = runBlocking<Unit> {
        var kaputt = true
        val sitzung = testSitzung()
        val api = testApi(sitzung) { req ->
            anfragen += "${req.method.value} ${req.url.encodedPath}"
            when {
                req.url.encodedPath == "/api/konto/ueberall-abmelden" ->
                    if (kaputt) respond("""{"meldung":"Datenbank klemmt"}""", HttpStatusCode.InternalServerError, json)
                    else respond("", HttpStatusCode.NoContent)
                else -> respond(liste(), HttpStatusCode.OK, json)
            }
        }
        val vm = KontoViewModel(api, sitzung, abmelden = {}).also { viewModels += it }
        vm.ueberallFragen()
        assertTrue(vm.ueberallFrage.value)

        // Scheitert der Widerruf, bleibt die Sitzung und der Fehler erscheint.
        vm.ueberallAbmelden()
        assertEquals("Datenbank klemmt", warte(vm.meldung) { it != null })
        assertEquals("leser", sitzung.zustand.first()?.benutzer)
        vm.meldungGezeigt()

        kaputt = false
        vm.ueberallFragen()
        vm.ueberallAbmelden()
        withTimeout(5000) { sitzung.zustand.first { it == null } }
        assertEquals(2, anfragen.count { it == "POST /api/konto/ueberall-abmelden" })
    }
}
