package app.dogear.app.bibliothek

import app.dogear.app.testApi
import app.dogear.app.testBuch
import app.dogear.app.ui.Laden
import app.dogear.shared.BuchFormat
import app.dogear.shared.BuchKurz
import app.dogear.shared.DogearJson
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
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class BibliothekViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    @BeforeTest fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun ende() = Dispatchers.resetMain()

    @Test
    fun `filterWechselLaedtTyp`() = runBlocking {
        val typen = mutableListOf<String?>()
        val api = testApi { req ->
            typen += req.url.parameters["typ"]
            val buecher: List<BuchKurz> =
                if (req.url.parameters["typ"] == "hoerbuecher") listOf(testBuch(7, BuchFormat.HOERBUCH)) else listOf(testBuch(1), testBuch(2))
            respond(DogearJson.encodeToString(ListSerializer(BuchKurz.serializer()), buecher), HttpStatusCode.OK, json)
        }
        val vm = BibliothekViewModel(api)
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        assertEquals(listOf<String?>(null), typen)

        vm.filter(BibliothekFilter.HOERBUECHER)
        val z = withTimeout(5000) { vm.zustand.first { it is Laden.Fertig && it.wert.size == 1 } }

        assertEquals(listOf<String?>(null, "hoerbuecher"), typen)
        assertEquals(BibliothekFilter.HOERBUECHER, vm.filter.value)
        assertEquals("b7", (z as Laden.Fertig).wert.single().id)
    }

    @Test
    fun `aktualisierenLaedtDenAktuellenFilterNeu`() = runBlocking {
        val typen = mutableListOf<String?>()
        var fortschritt: Double? = null
        val api = testApi { req ->
            typen += req.url.parameters["typ"]
            val b = testBuch(1).copy(fortschritt = fortschritt)
            respond(DogearJson.encodeToString(ListSerializer(BuchKurz.serializer()), listOf(b)), HttpStatusCode.OK, json)
        }
        val vm = BibliothekViewModel(api)
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }
        vm.filter(BibliothekFilter.BUECHER)
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig } }

        fortschritt = 0.4
        vm.aktualisieren()
        assertEquals(true, vm.zustand.value is Laden.Fertig) // alte Liste bleibt sichtbar
        withTimeout(5000) { vm.zustand.first { it is Laden.Fertig && it.wert.single().fortschritt == 0.4 } }

        assertEquals(listOf<String?>(null, "buecher", "buecher"), typen)
    }
}
