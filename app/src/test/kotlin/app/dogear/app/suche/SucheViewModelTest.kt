package app.dogear.app.suche

import app.dogear.app.testApi
import app.dogear.app.ui.Laden
import app.dogear.shared.Art
import app.dogear.shared.DogearJson
import app.dogear.shared.Fund
import app.dogear.shared.Suchergebnis
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class SucheViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val dispatcher = UnconfinedTestDispatcher()
    private val fund = Fund("hardcover:1", "Dune", listOf("Frank Herbert"), "/api/quelle/cover/abc", 1965, null)

    @BeforeTest fun start() = Dispatchers.setMain(dispatcher)
    @AfterTest fun ende() = Dispatchers.resetMain()

    private fun antwort(hinweis: String? = null) =
        DogearJson.encodeToString(Suchergebnis.serializer(), Suchergebnis(emptyList(), listOf(fund), hinweis))

    @Test
    fun `entprellt400ms`() = runBlocking {
        val anfragen = mutableListOf<String?>()
        val api = testApi { req ->
            anfragen += req.url.parameters["q"]
            respond(antwort(), HttpStatusCode.OK, json)
        }
        val vm = SucheViewModel(api)

        vm.textAendern("du")
        dispatcher.scheduler.advanceTimeBy(300)
        vm.textAendern("dune")
        dispatcher.scheduler.advanceTimeBy(399)
        dispatcher.scheduler.runCurrent()
        assertEquals(0, anfragen.size) // 399 ms nach der letzten Eingabe: noch nichts

        dispatcher.scheduler.advanceTimeBy(2)
        dispatcher.scheduler.runCurrent()
        withTimeout(5000) { vm.ergebnis.first { it is Laden.Fertig } }
        assertEquals(listOf<String?>("dune"), anfragen)
    }

    @Test
    fun `quellenHinweisWirdAngezeigt`() = runBlocking {
        val api = testApi { respond(antwort("Quellen gerade nicht erreichbar"), HttpStatusCode.OK, json) }
        val vm = SucheViewModel(api, entprellung = 0)

        vm.textAendern("dune")
        dispatcher.scheduler.runCurrent()
        val e = withTimeout(5000) { vm.ergebnis.first { it is Laden.Fertig } } as Laden.Fertig
        assertEquals("Quellen gerade nicht erreichbar", e.wert.quellenHinweis)
    }

    @Test
    fun `anfordernZeigtBestaetigung`() = runBlocking {
        var gesendet: String? = null
        val api = testApi { req ->
            gesendet = (req.body as io.ktor.http.content.TextContent).text
            respond(
                """{"id":1,"quelleId":"hardcover:1","titel":"Dune","autoren":[],"art":"HOERBUCH","stand":"WARTET","fortschritt":null,"meldung":null,"buchId":null,"erstellt":1}""",
                HttpStatusCode.OK, json,
            )
        }
        val vm = SucheViewModel(api)

        vm.anfordern(fund, Art.HOERBUCH)
        val m = withTimeout(5000) { vm.meldung.first { it != null } }

        assertEquals("Angefordert – du findest es unter Meine Anfragen", m)
        assertEquals(true, gesendet!!.contains("HOERBUCH") && gesendet!!.contains("hardcover:1"))
        vm.meldungGezeigt()
        assertNull(vm.meldung.value)
    }

    @Test
    fun `anfordernFehlerWirdMeldung`() = runBlocking {
        val api = testApi { respond("""{"meldung":"Kein passendes Angebot gefunden"}""", HttpStatusCode.NotFound, json) }
        val vm = SucheViewModel(api)

        vm.anfordern(fund, Art.BUCH)

        assertEquals("Kein passendes Angebot gefunden", withTimeout(5000) { vm.meldung.first { it != null } })
    }
}
