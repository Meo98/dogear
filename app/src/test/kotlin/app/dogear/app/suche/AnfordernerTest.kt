package app.dogear.app.suche

import app.dogear.app.testApi
import app.dogear.shared.Art
import app.dogear.shared.Fund
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class AnfordernerTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val fund = Fund("hardcover:1", "Dune", listOf("Frank Herbert"), "/api/quelle/cover/abc", 1965, null)
    private val konflikt = """{"meldung":"Schon in deiner Bibliothek","buchId":"li_7"}"""
    private fun ok(art: String) =
        """{"id":1,"quelleId":"hardcover:1","titel":"Dune","autoren":[],"art":"$art","stand":"WARTET","fortschritt":null,"meldung":null,"buchId":null,"erstellt":1}"""

    private fun scope() = CoroutineScope(Job() + UnconfinedTestDispatcher())

    @Test
    fun `anfordernZeigtBestaetigung`() = runBlocking {
        var gesendet: String? = null
        val api = testApi { req ->
            gesendet = (req.body as io.ktor.http.content.TextContent).text
            respond(ok("HOERBUCH"), HttpStatusCode.OK, json)
        }
        val a = Anforderer(api, scope())

        a.anfordern(fund, Art.HOERBUCH)
        val m = withTimeout(5000) { a.meldung.first { it != null } }

        assertEquals("Angefordert – du findest es unter Meine Anfragen", m)
        assertEquals(true, gesendet!!.contains("HOERBUCH") && gesendet!!.contains("hardcover:1"))
        a.meldungGezeigt()
        assertNull(a.meldung.value)
    }

    @Test
    fun `anfordernFehlerWirdMeldung`() = runBlocking {
        val api = testApi { respond("""{"meldung":"Kein passendes Angebot gefunden"}""", HttpStatusCode.NotFound, json) }
        val a = Anforderer(api, scope())

        a.anfordern(fund, Art.BUCH)

        assertEquals("Kein passendes Angebot gefunden", withTimeout(5000) { a.meldung.first { it != null } })
        assertEquals(emptySet(), a.angefordert.value)
    }

    @Test
    fun `konfliktOeffnetVorhandenDialog`() = runBlocking {
        val api = testApi { respond(konflikt, HttpStatusCode.Conflict, json) }
        val a = Anforderer(api, scope())

        a.anfordern(fund, Art.BUCH, "ang1")
        val d = withTimeout(5000) { a.schonVorhanden.first { it != null } }!!

        assertEquals("li_7", d.buchId)
        assertEquals(fund, d.fund)
        assertNull(a.meldung.value)
        assertEquals(emptySet(), a.anfordernd.value)
        a.vorhandenSchliessen()
        assertNull(a.schonVorhanden.value)
    }

    @Test
    fun `trotzdemSchicktTrotzdem`() = runBlocking {
        val bodies = mutableListOf<String>()
        val api = testApi { req ->
            bodies += (req.body as io.ktor.http.content.TextContent).text
            if (bodies.size == 1) respond(konflikt, HttpStatusCode.Conflict, json)
            else respond(ok("BUCH"), HttpStatusCode.OK, json)
        }
        val a = Anforderer(api, scope())
        a.anfordern(fund, Art.BUCH, "ang1")
        withTimeout(5000) { a.schonVorhanden.first { it != null } }

        a.trotzdemAnfordern()
        withTimeout(5000) { a.meldung.first { it != null } }

        assertNull(a.schonVorhanden.value)
        assertEquals(true, bodies[0].contains(""""trotzdem":false""") && bodies[0].contains(""""warnungOk":true"""))
        assertEquals(true, bodies[1].contains(""""trotzdem":true""") && bodies[1].contains("ang1"))
    }

    @Test
    fun `doppeltippNurEinmal`() = runBlocking {
        var anzahl = 0
        val gate = CompletableDeferred<Unit>()
        val api = testApi {
            anzahl++
            gate.await()
            respond(ok("BUCH"), HttpStatusCode.OK, json)
        }
        val a = Anforderer(api, scope())

        a.anfordern(fund, Art.BUCH)
        a.anfordern(fund, Art.BUCH)
        assertEquals(setOf("hardcover:1|BUCH"), a.anfordernd.value)
        gate.complete(Unit)
        withTimeout(5000) { a.meldung.first { it != null } }

        assertEquals(1, anzahl)
        assertEquals(emptySet(), a.anfordernd.value)
    }

    @Test
    fun `angefordertMerktSchluessel`() = runBlocking {
        val api = testApi { respond(ok("HOERBUCH"), HttpStatusCode.OK, json) }
        val a = Anforderer(api, scope())
        assertEquals(emptySet(), a.angefordert.value)

        a.anfordern(fund, Art.HOERBUCH)
        withTimeout(5000) { a.meldung.first { it != null } }

        assertEquals(setOf("hardcover:1|HOERBUCH"), a.angefordert.value)
    }
}
