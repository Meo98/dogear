package app.dogear.server.quelle

import app.dogear.shared.Angebot
import app.dogear.shared.Art
import app.dogear.shared.DogearJson
import app.dogear.shared.Fund
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.appendPathSegments
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.http.takeFrom
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Shelfmark nicht erreichbar oder Fehlerantwort; `status` ist der HTTP-Status (null = keine Antwort). */
class ShelfmarkFehler(val status: Int?, meldung: String, ursache: Throwable? = null) : Exception(meldung, ursache)

/** Erlaubte `quelleId`: `<provider>:<book_id>`. */
private val QUELLE_ID = Regex("([A-Za-z0-9_-]+):([^\\s]+)")

fun gueltigeQuelleId(quelleId: String): Boolean = QUELLE_ID.matches(quelleId)

/** Shelfmark meldet so, dass dasselbe Release schon in der Warteschlange steht (queue_release). */
private const val SCHON_IN_WARTESCHLANGE = "already in the download queue"

/** Formate, die wir aus Release-Titeln wie «Autor.Titel.2022.Retail.EPUB» lesen. */
private val FORMAT_IM_TITEL = Regex("(?i)(?<![a-z0-9])(epub|pdf|cbz|cbr|mobi|azw3|fb2|m4b|mp3)(?![a-z0-9])")

/**
 * Formatregel beim Anfordern: Buch → EPUB, sonst PDF, sonst CBZ/CBR, sonst erstes Buch-Angebot;
 * Hörbuch → erstes von Shelfmark als Hörbuch markiertes Angebot.
 */
fun bestesAngebot(angebote: List<Angebot>, art: Art): Angebot? {
    val passend = angebote.filter { it.art == art }
    if (art == Art.HOERBUCH) return passend.firstOrNull()
    for (gewuenscht in listOf(setOf("epub"), setOf("pdf"), setOf("cbz", "cbr"))) {
        passend.firstOrNull { it.format in gewuenscht }?.let { return it }
    }
    return passend.firstOrNull()
}

/** Spricht mit Shelfmark (auf meo ohne Anmeldung, nur lokal). Wählt nie Quellen und ändert keine Einstellungen. */
class ShelfmarkClient(basisUrl: String, private val http: HttpClient) {

    companion object {
        /** Release-Suchen dauern teils lange (Indexer); Verbindungsaufbau dagegen kurz. */
        fun standardEngine(): HttpClientEngine = CIO.create {
            requestTimeout = 120_000
            endpoint.connectTimeout = 3_000
        }

        fun httpClient(engine: HttpClientEngine = standardEngine()): HttpClient =
            HttpClient(engine) {
                install(ContentNegotiation) { json(DogearJson) }
            }
    }

    private val basis = basisUrl.trimEnd('/')

    /** Cover-Pfade aus der Suche; nach aussen gehen nur IDs (siehe [CoverRegister]). */
    private val cover = CoverRegister()

    suspend fun suche(text: String): List<Fund> = shelfmark {
        http.get("$basis/api/metadata/search") {
            parameter("query", text)
            parameter("limit", 20)
        }.geprueft().body<SmSuche>().books.map { b ->
            Fund(
                quelleId = "${b.provider}:${b.provider_id}",
                titel = b.title,
                autoren = b.authors,
                coverUrl = b.cover_url?.let(cover::merken)?.let { "/api/quelle/cover/$it" },
                jahr = b.publish_year,
                beschreibung = b.description,
            )
        }
    }

    suspend fun angebote(quelleId: String, art: Art): List<Angebot> =
        releases(quelleId, art).second.map { it.first }

    /**
     * Löst den Download des gewünschten (oder nach [bestesAngebot] gewählten) Angebots aus.
     * null = kein passendes Angebot. Shelfmark vergibt `source_id` als Aufgaben-ID.
     */
    suspend fun herunterladen(quelleId: String, art: Art, angebotId: String?): Bestellung? {
        val (buch, liste) = releases(quelleId, art)
        val gewaehlt = if (angebotId != null) {
            liste.firstOrNull { it.first.angebotId == angebotId }
        } else {
            bestesAngebot(liste.map { it.first }, art)?.let { b -> liste.first { it.first === b } }
        } ?: return null
        val (angebot, roh) = gewaehlt
        val autoren = buch?.authors.orEmpty()
        val titel = buch?.title ?: angebot.titel
        // Wie buildReleaseDownloadPayload im Shelfmark-Frontend: Release unverändert, dazu die Buchdaten.
        val nutzlast = buildJsonObject {
            for ((k, v) in roh) put(k, v)
            put("title", JsonPrimitive(titel))
            put("author", JsonPrimitive(autoren.joinToString(", ")))
            put("content_type", JsonPrimitive(art.inhaltstyp()))
            put("year", buch?.publish_year?.let { JsonPrimitive(it) } ?: JsonNull)
            put("preview", buch?.cover_url?.let { JsonPrimitive(it) } ?: JsonNull)
            put("series_name", buch?.series_name?.let { JsonPrimitive(it) } ?: JsonNull)
            put("series_position", buch?.series_position?.let { JsonPrimitive(it) } ?: JsonNull)
            put("subtitle", buch?.subtitle?.let { JsonPrimitive(it) } ?: JsonNull)
        }
        try {
            shelfmark {
                http.post("$basis/api/releases/download") {
                    contentType(ContentType.Application.Json)
                    setBody(nutzlast)
                }.geprueft()
            }
        } catch (e: ShelfmarkFehler) {
            // Ein anderes Konto hat dasselbe Release schon angefordert: dieselbe Aufgabe mitverfolgen.
            if (e.message?.contains(SCHON_IN_WARTESCHLANGE) != true) throw e
        }
        return Bestellung(aufgabeId = angebot.angebotId, titel = titel, autoren = autoren)
    }

    /** Alle Aufgaben aus Warteschlange und Download-Historie. */
    suspend fun aktivitaet(): List<ShelfmarkAufgabe> = shelfmark {
        http.get("$basis/api/activity/snapshot").geprueft().body<SmSnapshot>().status
            .flatMap { (eimer, aufgaben) ->
                aufgaben.map { (id, a) -> ShelfmarkAufgabe(a.id ?: id, eimer, a.progress, a.status_message) }
            }
    }

    /** `POST /api/download/<id>/retry`; die ID enthält oft «/» und bleibt ein einziges Pfadsegment. */
    suspend fun nochmals(aufgabeId: String) {
        shelfmark {
            http.post {
                url {
                    takeFrom(basis)
                    appendPathSegments(listOf("api", "download", aufgabeId, "retry"), encodeSlash = true)
                }
            }.geprueft()
        }
    }

    /** Gemerkter Shelfmark-Pfad zu einer Cover-ID; null = unbekannt (nie aus der Suche). */
    fun coverPfad(coverId: String): String? = cover.pfad(coverId)

    /** Streamt das Cover zu [coverId]; unbekannte IDs → [ShelfmarkFehler] 404 ohne Shelfmark-Aufruf. */
    suspend fun <T> cover(coverId: String, block: suspend (HttpResponse) -> T): T {
        val pfad = cover.pfad(coverId) ?: throw ShelfmarkFehler(404, "Unbekanntes Cover")
        return shelfmark {
            http.prepareGet("$basis$pfad").execute { antwort -> block(antwort.geprueft()) }
        }
    }

    /** Releases samt Buchdaten; jedes Angebot mit seinem rohen JSON für den Download. */
    private suspend fun releases(quelleId: String, art: Art): Pair<SmBuch?, List<Pair<Angebot, JsonObject>>> {
        val treffer = requireNotNull(QUELLE_ID.matchEntire(quelleId)) { "Ungültige quelleId" }
        val (provider, buchId) = treffer.destructured
        val antwort = shelfmark {
            http.get("$basis/api/releases") {
                parameter("provider", provider)
                parameter("book_id", buchId)
                parameter("content_type", art.inhaltstyp())
            }.geprueft().body<SmReleases>()
        }
        val liste = antwort.releases.map { roh ->
            val r = DogearJson.decodeFromJsonElement(SmRelease.serializer(), roh)
            Angebot(
                angebotId = r.source_id,
                format = formatVon(r),
                groesse = r.size_bytes,
                quelle = r.source,
                art = if (r.content_type?.lowercase() == "audiobook") Art.HOERBUCH else Art.BUCH,
                titel = r.title,
            ) to roh
        }
        return antwort.book to liste
    }

    /** `format`, sonst `extra.formats`, sonst aus dem Titel; klein geschrieben. */
    private fun formatVon(r: SmRelease): String? =
        (r.format?.takeIf { it.isNotBlank() }
            ?: r.extra.formats?.firstOrNull { it.isNotBlank() }
            ?: FORMAT_IM_TITEL.find(r.title)?.value)?.lowercase()

    private fun Art.inhaltstyp(): String = if (this == Art.HOERBUCH) "audiobook" else "ebook"

    private suspend fun HttpResponse.geprueft(): HttpResponse {
        if (!status.isSuccess()) {
            throw ShelfmarkFehler(status.value, "Shelfmark antwortete ${status.value}: ${bodyAsText().take(200)}")
        }
        return this
    }

    /** Alles ausser Abbruch wird zu [ShelfmarkFehler], damit es nicht als ABS-Fehler erscheint. */
    private suspend fun <T> shelfmark(block: suspend () -> T): T =
        try {
            block()
        } catch (e: ShelfmarkFehler) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ShelfmarkFehler(null, "Shelfmark nicht erreichbar: ${e.message}", e)
        }
}
