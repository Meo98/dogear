package app.liber.server.vorschlag

import app.liber.server.SERVER_VERSION
import app.liber.server.anfrage.normalisiert
import app.liber.shared.LiberJson
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable
private data class OlSuche(val docs: List<OlDoc> = emptyList())

@Serializable
private data class OlDoc(
    val title: String? = null,
    val author_name: List<String> = emptyList(),
    val first_publish_year: Int? = null,
)

/**
 * Open Library (Metadaten CC0, ohne Schlüssel): `search.json` nach Thema, sortiert nach «trending».
 * Je Thema zuerst ein Lauf mit Sprachfilter, dann (falls zu wenig) einer ohne. Höchstens eine Anfrage je [takt] ms
 * (Open Library bittet um Mässigung); jede Anfrage hat ein Zeitlimit von 15 s.
 */
class OpenLibraryQuelle(
    basisUrl: String,
    private val http: HttpClient,
    private val takt: Long = 1_000,
    private val uhr: () -> Long = System::currentTimeMillis,
) : VorschlagQuelle {
    override val name = "openlibrary"

    companion object {
        /** Name und Version, ohne Kontaktangabe (selbst betrieben, keine zentrale Adresse). */
        val USER_AGENT = "Liber/$SERVER_VERSION (self-hosted)"
        private const val ZEITLIMIT_MS = 15_000L

        fun httpClient(engine: HttpClientEngine = CIO.create { endpoint.connectTimeout = 5_000 }): HttpClient =
            HttpClient(engine) {
                install(ContentNegotiation) { json(LiberJson) }
                install(HttpTimeout) { requestTimeoutMillis = ZEITLIMIT_MS }
            }
    }

    private val basis = basisUrl.trimEnd('/')
    private val taktSperre = Mutex()
    private var letzte: Long? = null

    override suspend fun beliebtIn(genre: Genre, sprache: String?, limit: Int): List<Kandidat> {
        var erfolge = 0
        var letzterFehler: QuellenFehler? = null

        suspend fun lauf(sprachfilter: String?): List<List<Kandidat>> =
            genre.olThemen.mapNotNull { thema ->
                try {
                    suchen(thema, sprachfilter, limit).also { erfolge++ }
                } catch (e: QuellenFehler) {
                    letzterFehler = e
                    null
                }
            }

        val ergebnis = LinkedHashMap<String, Kandidat>()
        fun aufnehmen(listen: List<List<Kandidat>>) {
            for (k in reihum(listen)) ergebnis.putIfAbsent(schluessel(k), k)
        }
        if (sprache != null) aufnehmen(lauf(sprache))
        if (ergebnis.size < limit) aufnehmen(lauf(null))

        if (erfolge == 0) throw letzterFehler ?: QuellenFehler("Open Library: keine Anfrage möglich")
        return ergebnis.values.take(limit)
    }

    private fun schluessel(k: Kandidat) = normalisiert(k.titel) + "|" + normalisiert(k.autoren.firstOrNull().orEmpty())

    /** Erst je Liste der erste Eintrag, dann je der zweite usw. */
    private fun reihum(listen: List<List<Kandidat>>): List<Kandidat> =
        (0 until (listen.maxOfOrNull { it.size } ?: 0)).flatMap { i -> listen.mapNotNull { it.getOrNull(i) } }

    private suspend fun suchen(thema: String, sprache: String?, limit: Int): List<Kandidat> {
        warten()
        try {
            val antwort = http.get("$basis/search.json") {
                header(HttpHeaders.UserAgent, USER_AGENT)
                parameter("subject", thema)
                if (sprache != null) parameter("language", sprache)
                parameter("sort", "trending")
                parameter("limit", limit)
                parameter("fields", "key,title,author_name,first_publish_year")
            }
            if (!antwort.status.isSuccess()) {
                throw QuellenFehler("Open Library antwortete ${antwort.status.value}: ${antwort.bodyAsText().take(200)}")
            }
            return antwort.body<OlSuche>().docs.mapNotNull { d ->
                d.title?.takeIf { it.isNotBlank() }?.let { Kandidat(it, d.author_name, d.first_publish_year, name) }
            }
        } catch (e: QuellenFehler) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw QuellenFehler("Open Library nicht erreichbar: ${e.message}", e)
        }
    }

    /** Eigener Takt: höchstens eine Anfrage je [takt] ms, auch bei mehreren Aufrufern. */
    private suspend fun warten() {
        if (takt <= 0) return
        taktSperre.withLock {
            val rest = letzte?.let { it + takt - uhr() } ?: 0
            if (rest > 0) delay(rest)
            letzte = uhr()
        }
    }
}
