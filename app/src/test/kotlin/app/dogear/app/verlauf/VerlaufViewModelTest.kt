package app.dogear.app.verlauf

import app.dogear.app.testApi
import app.dogear.app.testBuch
import app.dogear.app.ui.Laden
import app.dogear.shared.BuchFormat
import app.dogear.shared.DogearJson
import app.dogear.shared.VerlaufEintrag
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.IOException
import java.time.ZoneId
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
import kotlin.test.assertIs

@OptIn(ExperimentalCoroutinesApi::class)
class VerlaufViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val zurich = ZoneId.of("Europe/Zurich")

    @BeforeTest fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun ende() = Dispatchers.resetMain()

    private fun eintrag(nr: Int, fertigAm: Long? = null, anteil: Double? = null, format: BuchFormat = BuchFormat.EPUB, dauer: Double? = null) =
        VerlaufEintrag(testBuch(nr, format).copy(fortschritt = anteil, dauerSekunden = dauer), zuletzt = 1766707200000, fertigAm = fertigAm)

    private fun antwort(l: List<VerlaufEintrag>) = DogearJson.encodeToString(ListSerializer(VerlaufEintrag.serializer()), l)

    private suspend fun VerlaufViewModel.fertig(): Laden<VerlaufDaten> =
        withTimeout(5000) { zustand.first { it !is Laden.Laeuft } }

    @Test
    fun `trenntZuletztUndAbgeschlossen`() = runBlocking {
        val api = testApi { respond(antwort(listOf(eintrag(1, anteil = 0.4), eintrag(2, fertigAm = 5), eintrag(3, anteil = 0.1))), HttpStatusCode.OK, json) }
        val d = (VerlaufViewModel(api).fertig() as Laden.Fertig).wert

        assertEquals(listOf("b1", "b3"), d.zuletzt.map { it.buch.id })
        assertEquals(listOf("b2"), d.abgeschlossen.map { it.buch.id })
    }

    @Test
    fun `abgeschlosseneNachDatum`() = runBlocking {
        val api = testApi { respond(antwort(listOf(eintrag(1, fertigAm = 100), eintrag(2, fertigAm = 300), eintrag(3, fertigAm = 200))), HttpStatusCode.OK, json) }
        val d = (VerlaufViewModel(api).fertig() as Laden.Fertig).wert

        assertEquals(listOf("b2", "b3", "b1"), d.abgeschlossen.map { it.buch.id })
    }

    @Test
    fun `fehlerZeigtNochmals`() = runBlocking {
        var offline = true
        val api = testApi {
            if (offline) throw IOException("weg")
            respond(antwort(listOf(eintrag(1, anteil = 0.5))), HttpStatusCode.OK, json)
        }
        val vm = VerlaufViewModel(api)
        assertEquals(Laden.Fehler("Server nicht erreichbar"), vm.fertig())

        offline = false
        vm.nochmals()
        assertIs<Laden.Fertig<VerlaufDaten>>(vm.fertig())
        Unit
    }

    @Test
    fun `aktualisierenBehaeltStandBeiFehler`() = runBlocking {
        var offline = false
        val api = testApi {
            if (offline) throw IOException("weg")
            respond(antwort(listOf(eintrag(1, anteil = 0.5))), HttpStatusCode.OK, json)
        }
        val vm = VerlaufViewModel(api)
        vm.fertig()
        offline = true
        vm.aktualisieren()

        assertIs<Laden.Fertig<VerlaufDaten>>(vm.zustand.value)
        Unit
    }

    @Test
    fun `datumFormat`() {
        assertEquals("26.12.2025", datumText(1766707200000, zurich))
    }

    @Test
    fun `standZeilen`() {
        assertEquals("37 % · zuletzt 26.12.2025", standZeile(eintrag(1, anteil = 0.37), zurich))
        assertEquals(
            "2:14 h übrig · zuletzt 26.12.2025",
            standZeile(eintrag(2, anteil = 0.5, format = BuchFormat.HOERBUCH, dauer = 16080.0), zurich),
        )
        assertEquals("Abgeschlossen am 26.12.2025", standZeile(eintrag(3, fertigAm = 1766707200000), zurich))
        assertEquals("zuletzt 26.12.2025", standZeile(eintrag(4), zurich))
    }
}
