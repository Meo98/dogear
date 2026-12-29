package app.liber.app.verwaltung

import app.liber.app.beendenUndMainZuruecksetzen
import app.liber.app.daten.ServerApi
import app.liber.app.testApi
import app.liber.app.testBuch
import app.liber.app.ui.Laden
import app.liber.shared.BuchFormat
import app.liber.shared.Faehigkeit
import app.liber.shared.LiberJson
import app.liber.shared.MetadatenStand
import app.liber.shared.Treffer
import app.liber.shared.TrefferFeld
import app.liber.shared.TrefferUebernehmen
import app.liber.shared.VerwaltungsRechte
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AbgleichViewModelTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val viewModels = mutableListOf<AbgleichViewModel>()

    @BeforeTest fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun ende() = beendenUndMainZuruecksetzen(viewModels)

    /** Darf Cover hochladen, ABS legt sie nicht im Buchordner ab. */
    private val mitCover = VerwaltungsRechte(false, true, false, true, false, null)
    private val ohneCover = VerwaltungsRechte(false, true, false, false, false, null)

    private fun neu(api: ServerApi, format: BuchFormat = BuchFormat.EPUB, rechte: VerwaltungsRechte = mitCover, stand: Long = 7) =
        AbgleichViewModel(api, testBuch(1, format).copy(autor = "Anna A"), stand, rechte).also { viewModels += it }

    private fun treffer(id: String, hatCover: Boolean = true) =
        Treffer(id, "google", "Titel $id", null, "Anna A", "2001", null, null, "Text", hatCover)

    private fun liste(vararg t: Treffer) = LiberJson.encodeToString(ListSerializer(Treffer.serializer()), t.toList())

    private val stand = MetadatenStand("b1", "Buch 1", listOf("Anna A"), null, null, null, 9)

    /** Gesendete Such-Anfragen (Parameter `anbieter`) und POST-Bodies. */
    private val suchen: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val gesendet: MutableList<TrefferUebernehmen> = Collections.synchronizedList(mutableListOf())

    private suspend fun <T> warte(flow: StateFlow<T>, bis: (T) -> Boolean) = withTimeout(5000) { flow.first(bis) }

    private suspend fun fertigeTreffer(vm: AbgleichViewModel) =
        (warte(vm.treffer) { it is Laden.Fertig } as Laden.Fertig<List<Treffer>>).wert

    /** GET treffer → [suche]; POST abgleich → [post]; GET metadaten → [stand]. */
    private fun api(
        suche: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { respond(liste(treffer("t1")), HttpStatusCode.OK, json) },
        post: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = {
            respond(LiberJson.encodeToString(MetadatenStand.serializer(), stand), HttpStatusCode.OK, json)
        },
    ) = testApi { req ->
        val pfad = req.url.encodedPath
        when {
            req.method == HttpMethod.Post && pfad.endsWith("/abgleich") -> {
                gesendet += LiberJson.decodeFromString(TrefferUebernehmen.serializer(), (req.body as TextContent).text)
                post(req)
            }
            pfad.endsWith("/treffer") -> {
                suchen += req.url.parameters["anbieter"].orEmpty()
                suche(req)
            }
            pfad.endsWith("/metadaten") -> respond(LiberJson.encodeToString(MetadatenStand.serializer(), stand), HttpStatusCode.OK, json)
            else -> respond("", HttpStatusCode.NotFound)
        }
    }

    @Test
    fun hoerbuchStartetMitAudible() = runBlocking<Unit> {
        val vm = neu(api(), BuchFormat.HOERBUCH)
        assertEquals("audible.de", vm.anbieter.value)
        fertigeTreffer(vm)
        // Gleich beim Öffnen gesucht, mit Titel und Autor des Buchs.
        assertEquals(listOf("audible.de"), suchen.toList())
        assertEquals("Buch 1", vm.titel.value)
        assertEquals("Anna A", vm.autor.value)

        // Bücher und Comics: Open Library (Google Books liefert ohne API-Schlüssel oft nichts).
        val buch = neu(api(), BuchFormat.EPUB)
        assertEquals("openlibrary", buch.anbieter.value)
    }

    @Test
    fun neueSucheBrichtAlteAb() = runBlocking<Unit> {
        val ersteLaeuft = CompletableDeferred<Unit>()
        val ersteAbgebrochen = CompletableDeferred<Unit>()
        val vm = neu(api(suche = { req ->
            if (req.url.parameters["anbieter"] == "openlibrary") {
                ersteLaeuft.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    ersteAbgebrochen.complete(Unit)
                }
            }
            respond(liste(treffer("t2")), HttpStatusCode.OK, json)
        }))
        assertEquals(Laden.Laeuft, vm.treffer.value)
        // Erst wechseln, wenn die erste Anfrage wirklich beim Server liegt.
        withTimeout(5000) { ersteLaeuft.await() }
        vm.anbieterWaehlen("google")
        // Die erste Anfrage ist wirklich abgebrochen (Job.cancel), nicht nur ignoriert.
        withTimeout(5000) { ersteAbgebrochen.await() }
        assertEquals(listOf("t2"), fertigeTreffer(vm).map { it.trefferId })
        assertEquals(listOf("openlibrary", "google"), suchen.toList())
        // Derselbe Anbieter nochmals: keine neue Suche.
        vm.anbieterWaehlen("google")
        assertEquals(2, suchen.size)
    }

    @Test
    fun uebernehmenSchicktStandUndFelder() = runBlocking<Unit> {
        val vm = neu(api(), stand = 42)
        val t = fertigeTreffer(vm).single()
        // Ohne Felder geschieht nichts.
        vm.uebernehmen(t.trefferId, emptyList())
        assertTrue(gesendet.isEmpty())
        // Reihenfolge wie die Feldliste, egal in welcher Reihenfolge gewählt.
        vm.uebernehmen(t.trefferId, listOf(TrefferFeld.COVER, TrefferFeld.TITEL))
        warte(vm.fertig) { it }
        assertEquals(listOf(TrefferUebernehmen("t1", listOf(TrefferFeld.TITEL, TrefferFeld.COVER), 42)), gesendet.toList())
        assertEquals(listOf(TrefferFeld.TITEL, TrefferFeld.COVER), vm.uebernommen)
    }

    @Test
    fun abgelaufenSuchtNeu() = runBlocking<Unit> {
        val vm = neu(api(post = { respond("""{"meldung":"Treffer unbekannt"}""", HttpStatusCode.NotFound, json) }))
        fertigeTreffer(vm)
        assertEquals(1, suchen.size)
        vm.uebernehmen("t1", listOf(TrefferFeld.TITEL))
        warte(vm.fehler) { it == TREFFER_ABGELAUFEN }
        // Gleich neu gesucht; die Meldung bleibt stehen, das Blatt bleibt offen.
        fertigeTreffer(vm)
        assertEquals(2, suchen.size)
        assertEquals(TREFFER_ABGELAUFEN, vm.fehler.value)
        assertFalse(vm.fertig.value)
        assertFalse(vm.uebernimmt.value)
    }

    @Test
    fun konfliktLaedtStandNeu() = runBlocking<Unit> {
        var status = HttpStatusCode.Conflict
        val vm = neu(api(post = {
            if (status == HttpStatusCode.Conflict) {
                respond("""{"meldung":"Inzwischen geändert"}""", status, json)
            } else {
                respond(LiberJson.encodeToString(MetadatenStand.serializer(), stand), status, json)
            }
        }), stand = 7)
        fertigeTreffer(vm)
        vm.uebernehmen("t1", listOf(TrefferFeld.TITEL))
        warte(vm.veraltet) { it }
        assertEquals("Inzwischen geändert", vm.fehler.value)
        vm.neuLaden()
        warte(vm.veraltet) { !it }
        status = HttpStatusCode.OK
        vm.uebernehmen("t1", listOf(TrefferFeld.TITEL))
        warte(vm.fertig) { it }
        // Erst mit dem alten, dann mit dem frisch geholten Stand.
        assertEquals(listOf(7L, 9L), gesendet.map { it.stand })
    }

    @Test
    fun coverHaekchenNurMitRecht() = runBlocking<Unit> {
        val mit = treffer("a", hatCover = true)
        val ohneBild = treffer("b", hatCover = false)
        val vm = neu(api(suche = { respond(liste(mit, ohneBild), HttpStatusCode.OK, json) }), rechte = ohneCover)
        fertigeTreffer(vm)
        // Ohne Hochladerecht: kein Häkchen «Cover», auch nicht als Vorgabe.
        assertFalse(vm.coverSichtbar.value)
        assertEquals(listOf(TrefferFeld.TITEL, TrefferFeld.AUTOREN, TrefferFeld.REIHE, TrefferFeld.BESCHREIBUNG), vm.gewaehlt(mit))
        // Auch ein von aussen untergeschobenes COVER geht nicht an den Server.
        vm.uebernehmen("a", listOf(TrefferFeld.TITEL, TrefferFeld.COVER))
        warte(vm.fertig) { it }
        assertEquals(listOf(TrefferFeld.TITEL), gesendet.single().felder)

        val vm2 = neu(api(suche = { respond(liste(mit, ohneBild), HttpStatusCode.OK, json) }), rechte = mitCover)
        fertigeTreffer(vm2)
        assertTrue(vm2.coverSichtbar.value)
        assertTrue(TrefferFeld.COVER in vm2.gewaehlt(mit))
        // Ohne Bild beim Treffer kein Cover, auch mit Recht.
        assertFalse(vm2.erlaubt(ohneBild, TrefferFeld.COVER))
        assertFalse(TrefferFeld.COVER in vm2.gewaehlt(ohneBild))
        // Häkchen weg und wieder an.
        vm2.umschalten(mit, TrefferFeld.TITEL, false)
        assertFalse(TrefferFeld.TITEL in vm2.gewaehlt(mit))
        vm2.umschalten(mit, TrefferFeld.TITEL, true)
        assertEquals(TrefferFeld.entries.toList(), vm2.gewaehlt(mit))
        // Cover im Buchordner (frische Rechte): Häkchen verschwindet.
        vm2.rechteSetzen(mitCover.copy(coverImBuchordner = true))
        assertFalse(vm2.coverSichtbar.value)
        assertFalse(TrefferFeld.COVER in vm2.gewaehlt(mit))
    }

    @Test
    fun `keineTrefferGoogleZeigtHinweis`() = runBlocking<Unit> {
        val vm = neu(api(suche = { respond(liste(), HttpStatusCode.OK, json) }))
        fertigeTreffer(vm)
        assertEquals("Keine Treffer", vm.keineTrefferText())
        vm.anbieterWaehlen("google")
        fertigeTreffer(vm)
        assertEquals(
            "Keine Treffer. Google Books begrenzt Anfragen ohne API-Schlüssel – anderen Anbieter versuchen.",
            vm.keineTrefferText(),
        )
    }

    @Test
    fun itunesCoverNurVorschau() = runBlocking<Unit> {
        val itunes = treffer("t1").copy(anbieter = "itunes")
        val eigen = mitCover.copy(faehigkeiten = listOf(Faehigkeit.EIGENE_ANBIETER))
        // Libers eigene Anbieter: das iTunes-Cover ist nicht wählbar, die anderen Felder schon.
        val vm = neu(api(), rechte = eigen)
        assertTrue(vm.nurVorschau(itunes))
        assertFalse(vm.erlaubt(itunes, TrefferFeld.COVER))
        assertTrue(vm.erlaubt(itunes, TrefferFeld.TITEL))
        assertFalse(TrefferFeld.COVER in vm.gewaehlt(itunes))
        // Andere Anbieter behalten das Cover.
        assertFalse(vm.nurVorschau(treffer("t2")))
        assertTrue(vm.erlaubt(treffer("t2"), TrefferFeld.COVER))
        // Unter ABS übernimmt ABS das iTunes-Cover wie bisher.
        val abs = neu(api(), rechte = mitCover)
        assertFalse(abs.nurVorschau(itunes))
        assertTrue(abs.erlaubt(itunes, TrefferFeld.COVER))
    }
}
