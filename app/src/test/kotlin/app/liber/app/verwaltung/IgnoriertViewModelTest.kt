package app.liber.app.verwaltung

import app.liber.app.beendenUndMainZuruecksetzen
import app.liber.app.testApi
import app.liber.app.ui.Laden
import app.liber.shared.Faehigkeit
import app.liber.shared.IgnoriertInfo
import app.liber.shared.LiberJson
import app.liber.shared.VerwaltungsRechte
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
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
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class IgnoriertViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val viewModels = mutableListOf<IgnoriertViewModel>()

    @BeforeTest fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun ende() = beendenUndMainZuruecksetzen(viewModels)

    private val loeschen = VerwaltungsRechte(false, false, true, false, false, null, listOf(Faehigkeit.IGNORIERLISTE))

    private fun eintrag(id: Long, titel: String?) = IgnoriertInfo(id, "Autor/Buch $id.epub", "buecher", titel, "fehlt", 1_000)

    private fun liste(e: List<IgnoriertInfo>) = LiberJson.encodeToString(ListSerializer(IgnoriertInfo.serializer()), e)

    private suspend fun <T> warte(flow: StateFlow<T>, bis: (T) -> Boolean) = withTimeout(5000) { flow.first(bis) }

    @Test
    fun laedtUndNimmtZurueck() = runBlocking<Unit> {
        val anfragen: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val server = Collections.synchronizedList(mutableListOf(eintrag(1, "Buch 1"), eintrag(2, null)))
        val api = testApi { req ->
            anfragen += "${req.method.value} ${req.url.encodedPath}"
            if (req.method == HttpMethod.Delete) {
                server.removeIf { it.id == 1L }
                respond("", HttpStatusCode.NoContent)
            } else {
                respond(liste(server.toList()), HttpStatusCode.OK, json)
            }
        }
        val vm = IgnoriertViewModel(api).also { viewModels += it }
        // Ohne Fähigkeit bzw. ohne Lösch- oder Admin-Recht: kein Aufruf.
        vm.starten(loeschen.copy(faehigkeiten = emptyList()))
        vm.starten(loeschen.copy(loeschen = false))
        // Ein Aufruf liefe auf einem IO-Thread: kurz warten, damit er hier sicher auffiele.
        kotlinx.coroutines.delay(300)
        assertTrue(anfragen.isEmpty())

        vm.starten(loeschen)
        val l = (warte(vm.liste) { it is Laden.Fertig } as Laden.Fertig).wert
        assertEquals(listOf(1L, 2L), l.map { it.id })

        vm.zuruecknehmen(l[0])
        warte(vm.liste) { (it as? Laden.Fertig)?.wert?.map { e -> e.id } == listOf(2L) }
        assertEquals("Zurückgenommen – das Buch erscheint nach dem Scan wieder", warte(vm.meldung) { it != null })
        assertEquals(listOf("GET /api/verwaltung/ignoriert", "DELETE /api/verwaltung/ignoriert/1"), anfragen.toList())

        // Nach einem Entfernen in der Verwaltung lädt die Liste neu.
        vm.neuLaden()
        withTimeout(5000) { while (anfragen.size < 3) kotlinx.coroutines.delay(10) }
        assertEquals("GET /api/verwaltung/ignoriert", anfragen[2])
    }
}
