package app.liber.app.verwaltung

import app.liber.app.testApi
import app.liber.shared.VerwaltungsRechte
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

@OptIn(ExperimentalCoroutinesApi::class)
class RechteViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    @BeforeTest fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun ende() = Dispatchers.resetMain()

    @Test
    fun `fehlerHeisstKeine`() = runBlocking {
        var aufrufe = 0
        val api = testApi { aufrufe++; respond("""{"meldung":"ABS antwortet nicht"}""", HttpStatusCode.BadGateway, json) }
        val vm = RechteViewModel(api)

        withTimeout(5000) { while (aufrufe == 0) kotlinx.coroutines.delay(10) }
        kotlinx.coroutines.delay(50)
        assertEquals(VerwaltungsRechte.KEINE, vm.rechte.value)
    }

    @Test
    fun `ladenSetztRechte`() = runBlocking {
        var admin = true
        val api = testApi { req ->
            assertEquals("/api/verwaltung/rechte", req.url.encodedPath)
            respond(
                """{"admin":$admin,"aendern":true,"loeschen":false,"hochladen":true,"coverImBuchordner":false,""" +
                    """"absWebUrl":"https://abs.test"}""",
                HttpStatusCode.OK, json,
            )
        }
        val vm = RechteViewModel(api)
        val erwartet = VerwaltungsRechte(true, true, false, true, false, "https://abs.test")
        assertEquals(erwartet, withTimeout(5000) { vm.rechte.first { it != VerwaltungsRechte.KEINE } })

        // Nochmals laden (z. B. nach 403): neue Rechte ersetzen die alten.
        admin = false
        vm.laden()
        assertEquals(erwartet.copy(admin = false), withTimeout(5000) { vm.rechte.first { !it.admin } })
    }
}
