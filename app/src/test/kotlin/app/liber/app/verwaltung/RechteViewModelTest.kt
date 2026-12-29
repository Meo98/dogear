package app.liber.app.verwaltung

import app.liber.app.beendenUndMainZuruecksetzen
import app.liber.app.testApi
import app.liber.shared.Faehigkeit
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
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class RechteViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private val viewModels = mutableListOf<RechteViewModel>()

    @BeforeTest fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun ende() = beendenUndMainZuruecksetzen(viewModels)

    @Test
    fun `fehlerHeisstKeine`() = runBlocking {
        // Erst echte Rechte, dann ein Fehler: das Ergebnis muss KEINE sein, nicht der alte Stand.
        var kaputt = false
        val api = testApi {
            if (kaputt) {
                respond("""{"meldung":"ABS antwortet nicht"}""", HttpStatusCode.BadGateway, json)
            } else {
                respond(
                    """{"admin":true,"aendern":true,"loeschen":true,"hochladen":true,"coverImBuchordner":false,"absWebUrl":null}""",
                    HttpStatusCode.OK, json,
                )
            }
        }
        val vm = RechteViewModel(api).also { viewModels += it }
        // Der MockEngine-Aufruf läuft auf einem IO-Thread; darum auf den Zustand warten statt advanceUntilIdle.
        withTimeout(5000) { vm.rechte.first { it.admin } }

        kaputt = true
        vm.laden()
        assertEquals(VerwaltungsRechte.KEINE, withTimeout(5000) { vm.rechte.first { it == VerwaltungsRechte.KEINE } })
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
        val vm = RechteViewModel(api).also { viewModels += it }
        val erwartet = VerwaltungsRechte(true, true, false, true, false, "https://abs.test")
        assertEquals(erwartet, withTimeout(5000) { vm.rechte.first { it != VerwaltungsRechte.KEINE } })

        // Nochmals laden (z. B. nach 403): neue Rechte ersetzen die alten.
        admin = false
        vm.laden()
        assertEquals(erwartet.copy(admin = false), withTimeout(5000) { vm.rechte.first { !it.admin } })
    }

    private fun rechteAntwort(admin: Boolean) =
        """{"admin":$admin,"aendern":false,"loeschen":false,"hochladen":false,"coverImBuchordner":false,"absWebUrl":null}"""

    @Test
    fun `standDaNachAntwort`() = runBlocking {
        val api = testApi { respond(rechteAntwort(false), HttpStatusCode.OK, json) }
        val vm = RechteViewModel(api).also { viewModels += it }
        // Eine echte Antwort ohne Rechte: erst jetzt darf «Keine Berechtigung» erscheinen.
        withTimeout(5000) { vm.stand.first { it == RechteStand.DA } }
        assertEquals(VerwaltungsRechte.KEINE, vm.rechte.value)
        Unit
    }

    @Test
    fun `verweigertIstKeinLadefehler`() = runBlocking {
        val api = testApi { respond("""{"meldung":"Keine Berechtigung"}""", HttpStatusCode.Forbidden, json) }
        val vm = RechteViewModel(api).also { viewModels += it }
        withTimeout(5000) { vm.stand.first { it != RechteStand.LAEDT } }
        assertEquals(RechteStand.DA, vm.stand.value)
        assertEquals(VerwaltungsRechte.KEINE, vm.rechte.value)
    }

    @Test
    fun `ladefehlerUndNochmals`() = runBlocking {
        var kaputt = true
        val api = testApi {
            if (kaputt) respond("""{"meldung":"ABS antwortet nicht"}""", HttpStatusCode.BadGateway, json)
            else respond(rechteAntwort(true), HttpStatusCode.OK, json)
        }
        val vm = RechteViewModel(api).also { viewModels += it }
        // 5xx: Rechte unbekannt, nicht verweigert («Nochmals» statt «Keine Berechtigung»).
        withTimeout(5000) { vm.stand.first { it == RechteStand.FEHLER } }
        assertEquals(VerwaltungsRechte.KEINE, vm.rechte.value)

        kaputt = false
        vm.oeffnen()
        withTimeout(5000) { vm.stand.first { it == RechteStand.DA } }
        assertEquals(true, vm.rechte.value.admin)
    }

    @Test
    fun `oeffnenSetztLaedt`() = runBlocking {
        val tor = kotlinx.coroutines.CompletableDeferred<Unit>()
        var erster = true
        val api = testApi {
            if (!erster) tor.await()
            erster = false
            respond(rechteAntwort(true), HttpStatusCode.OK, json)
        }
        val vm = RechteViewModel(api).also { viewModels += it }
        withTimeout(5000) { vm.stand.first { it == RechteStand.DA } }
        // Beim Öffnen der Verwaltung zählt der alte Stand nicht: bis zur neuen Antwort «lädt».
        vm.oeffnen()
        assertEquals(RechteStand.LAEDT, vm.stand.value)
        tor.complete(Unit)
        assertEquals(RechteStand.DA, withTimeout(5000) { vm.stand.first { it == RechteStand.DA } })
    }

    @Test
    fun `ohneFaehigkeitenNichts`() = runBlocking {
        // Alter Server bzw. ABS-Betrieb: kein Feld `faehigkeiten`, also weder Konto noch Konten noch Ignorierliste.
        var mitFeld = false
        val api = testApi {
            val zusatz = if (mitFeld) ""","faehigkeiten":["konto","ignorierliste"]""" else ""
            respond(rechteAntwort(true).dropLast(1) + zusatz + "}", HttpStatusCode.OK, json)
        }
        val vm = RechteViewModel(api).also { viewModels += it }
        withTimeout(5000) { vm.stand.first { it == RechteStand.DA } }
        assertEquals(true, vm.rechte.value.admin)
        assertEquals(emptyList(), vm.faehigkeiten)
        assertEquals(false, vm.kann(Faehigkeit.KONTO))
        assertEquals(false, vm.rechte.value.zeigtKonten())
        assertEquals(false, vm.rechte.value.zeigtIgnoriert())

        mitFeld = true
        vm.laden()
        withTimeout(5000) { vm.rechte.first { it.faehigkeiten.isNotEmpty() } }
        assertEquals(true, vm.kann(Faehigkeit.KONTO))
        assertEquals(false, vm.kann(Faehigkeit.KONTEN))
        assertEquals(true, vm.rechte.value.zeigtIgnoriert())
    }
}
