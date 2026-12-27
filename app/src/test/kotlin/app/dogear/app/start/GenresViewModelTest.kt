package app.dogear.app.start

import app.dogear.app.testApi
import app.dogear.app.ui.Laden
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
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

@OptIn(ExperimentalCoroutinesApi::class)
class GenresViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    @BeforeTest fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun ende() = Dispatchers.resetMain()

    private fun genres(n: Int, gewaehlt: Set<Int> = emptySet()) = (1..n).joinToString(",", "[", "]") {
        """{"schluessel":"g$it","name":"Genre $it","gewaehlt":${it in gewaehlt},"ausLesen":false}"""
    }

    private fun koerper(r: HttpRequestData) = (r.body as TextContent).text

    @Test
    fun `umschaltenUndSpeichern`() = runBlocking {
        var put: String? = null
        val api = testApi { req ->
            if (req.method == HttpMethod.Put) {
                put = koerper(req)
                respond("", HttpStatusCode.NoContent)
            } else respond(
                """[{"schluessel":"fantasy","name":"Fantasy","gewaehlt":false,"ausLesen":true},""" +
                    """{"schluessel":"krimi","name":"Krimi","gewaehlt":false,"ausLesen":false}]""",
                HttpStatusCode.OK, json,
            )
        }
        val vm = GenresViewModel(api)
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }

        vm.umschalten("fantasy")
        vm.umschalten("krimi")
        vm.umschalten("krimi")
        vm.umschalten("krimi")
        vm.speichern()
        withTimeout(5000) { vm.gespeichert.first { it } }

        assertEquals("""{"schluessel":["fantasy","krimi"]}""", put)
        val wahl = (vm.zustand.value as Laden.Fertig).wert
        assertEquals(listOf(true, true), wahl.map { it.gewaehlt })
    }

    @Test
    fun `hoechstensAcht`() = runBlocking {
        val api = testApi { respond(genres(10), HttpStatusCode.OK, json) }
        val vm = GenresViewModel(api)
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }

        (1..10).forEach { vm.umschalten("g$it") }

        val gewaehlt = (vm.zustand.value as Laden.Fertig).wert.filter { it.gewaehlt }.map { it.schluessel }
        assertEquals((1..8).map { "g$it" }, gewaehlt)
        vm.umschalten("g1") // abwählen geht immer
        assertEquals(7, (vm.zustand.value as Laden.Fertig).wert.count { it.gewaehlt })
    }
}
