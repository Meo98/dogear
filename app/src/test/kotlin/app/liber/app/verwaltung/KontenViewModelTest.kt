package app.liber.app.verwaltung

import app.liber.app.beendenUndMainZuruecksetzen
import app.liber.app.testApi
import app.liber.app.ui.Laden
import app.liber.shared.Faehigkeit
import app.liber.shared.KontoAendern
import app.liber.shared.KontoAnlegen
import app.liber.shared.KontoInfo
import app.liber.shared.LiberJson
import app.liber.shared.VerwaltungsRechte
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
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
class KontenViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val viewModels = mutableListOf<KontenViewModel>()

    @BeforeTest fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun ende() = beendenUndMainZuruecksetzen(viewModels)

    private val admin = VerwaltungsRechte(true, true, true, true, false, null, listOf(Faehigkeit.KONTEN, Faehigkeit.KONTO))

    private fun konto(id: String, name: String, admin: Boolean = false, aktiv: Boolean = true) =
        KontoInfo(id, name, admin, admin, admin, admin, aktiv, 1_000, null)

    private fun info(k: KontoInfo) = LiberJson.encodeToString(KontoInfo.serializer(), k)
    private fun liste(vararg k: KontoInfo) = LiberJson.encodeToString(ListSerializer(KontoInfo.serializer()), k.toList())

    private val anfragen: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private suspend fun <T> warte(flow: StateFlow<T>, bis: (T) -> Boolean) = withTimeout(5000) { flow.first(bis) }

    private suspend fun fertig(vm: KontenViewModel) = (warte(vm.konten) { it is Laden.Fertig } as Laden.Fertig).wert

    @Test
    fun anlegen() = runBlocking<Unit> {
        var gesendet: KontoAnlegen? = null
        val api = testApi { req ->
            anfragen += "${req.method.value} ${req.url.encodedPath}"
            if (req.method == HttpMethod.Post) {
                val k = LiberJson.decodeFromString(KontoAnlegen.serializer(), (req.body as TextContent).text)
                gesendet = k
                respond(info(konto("k2", k.name).copy(aendern = k.aendern)), HttpStatusCode.Created, json)
            } else {
                respond(liste(konto("k1", "admin1", admin = true)), HttpStatusCode.OK, json)
            }
        }
        val vm = KontenViewModel(api, ich = "admin1").also { viewModels += it }
        vm.starten(admin)
        assertEquals(listOf("admin1"), fertig(vm).map { it.name })

        vm.neu(NeuesKonto(name = "  leser1 ", passwort = "geheim-leser1", aendern = true))
        vm.anlegen()
        warte(vm.konten) { (it as? Laden.Fertig)?.wert?.size == 2 }
        // Name ohne Leerraum, Rechte wie gewählt; danach ist das Formular leer.
        assertEquals(KontoAnlegen("leser1", "geheim-leser1", admin = false, aendern = true, loeschen = false, hochladen = false), gesendet)
        assertEquals("Konto «leser1» angelegt", warte(vm.meldung) { it != null })
        assertEquals(NeuesKonto(), vm.neu.value)
        assertNull(vm.fehler.value)
        assertEquals(listOf("GET /api/verwaltung/konten", "POST /api/verwaltung/konten"), anfragen.toList())
    }

    @Test
    fun letzterAdminMeldung() = runBlocking<Unit> {
        var gesendet: KontoAendern? = null
        val ich = konto("k1", "admin1", admin = true)
        val api = testApi { req ->
            if (req.method == HttpMethod.Put) {
                gesendet = LiberJson.decodeFromString(KontoAendern.serializer(), (req.body as TextContent).text)
                respond("""{"meldung":"Das letzte aktive Admin-Konto muss bleiben"}""", HttpStatusCode.Conflict, json)
            } else {
                respond(liste(ich, konto("k2", "leser1")), HttpStatusCode.OK, json)
            }
        }
        val vm = KontenViewModel(api, ich = "admin1").also { viewModels += it }
        vm.starten(admin)
        fertig(vm)
        assertTrue(vm.istIch(ich))

        // Eigene Admin-Rechte abgeben: erst nach Rückfrage.
        vm.umschalten(ich, KontoFeld.ADMIN, false)
        assertEquals(ich, vm.abgeben.value)
        assertNull(gesendet)
        vm.abgebenBestaetigt()

        // Der Server lehnt ab (409): Meldung wörtlich, die Liste zeigt weiter den Serverstand.
        assertEquals("Das letzte aktive Admin-Konto muss bleiben", warte(vm.fehler) { it != null })
        assertEquals(KontoAendern(admin = false, aendern = true, loeschen = true, hochladen = true, aktiv = true), gesendet)
        assertEquals(true, (vm.konten.value as Laden.Fertig).wert.first().admin)
        assertNull(vm.abgeben.value)
    }

    @Test
    fun eigeneRechteGeaendertLaedtRechte() = runBlocking<Unit> {
        val ich = konto("k1", "admin1", admin = true)
        val api = testApi { req ->
            if (req.method == HttpMethod.Put) {
                val k = LiberJson.decodeFromString(KontoAendern.serializer(), (req.body as TextContent).text)
                respond(info(ich.copy(hochladen = k.hochladen)), HttpStatusCode.OK, json)
            } else {
                respond(liste(ich), HttpStatusCode.OK, json)
            }
        }
        val vm = KontenViewModel(api, ich = "admin1").also { viewModels += it }
        val neuLaden = async { withTimeout(5000) { vm.rechteVeraltet.first() } }
        vm.starten(admin)
        fertig(vm)
        // Ein eigenes Recht (nicht Admin) ändern: ohne Rückfrage, danach die eigenen Rechte neu laden.
        vm.umschalten(ich, KontoFeld.HOCHLADEN, false)
        assertNull(vm.abgeben.value)
        neuLaden.await()
        assertEquals(false, (vm.konten.value as Laden.Fertig).wert.first().hochladen)
    }

    @Test
    fun nurMitFaehigkeit() = runBlocking<Unit> {
        val api = testApi { req ->
            anfragen += "${req.method.value} ${req.url.encodedPath}"
            respond(liste(konto("k1", "admin1", admin = true)), HttpStatusCode.OK, json)
        }
        val vm = KontenViewModel(api, ich = "admin1").also { viewModels += it }
        // Admin ohne `konten` (ABS-Betrieb) und `konten` ohne Admin: kein Aufruf (kein 503 im Alltag).
        vm.starten(admin.copy(faehigkeiten = emptyList()))
        vm.starten(admin.copy(admin = false))
        // Ein Aufruf liefe auf einem IO-Thread: kurz warten, damit er hier sicher auffiele.
        kotlinx.coroutines.delay(300)
        assertTrue(anfragen.isEmpty())
        assertEquals(false, admin.copy(faehigkeiten = emptyList()).zeigtKonten())
        assertEquals(false, admin.copy(admin = false).zeigtKonten())

        vm.starten(admin)
        fertig(vm)
        assertEquals(listOf("GET /api/verwaltung/konten"), anfragen.toList())
    }
}
