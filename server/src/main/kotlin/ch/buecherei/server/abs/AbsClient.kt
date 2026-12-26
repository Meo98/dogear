package ch.buecherei.server.abs

import ch.buecherei.shared.AnmeldeAntwort
import ch.buecherei.shared.BuchDetail
import ch.buecherei.shared.BuchFormat
import ch.buecherei.shared.BuchKurz
import ch.buecherei.shared.BuecherJson
import ch.buecherei.shared.Fortschritt
import ch.buecherei.shared.FortschrittSetzen
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Fehler von Audiobookshelf; `status` ist der HTTP-Status von ABS. */
class AbsFehler(val status: Int, meldung: String) : Exception(meldung)

class AbsClient(private val basisUrl: String, private val http: HttpClient) {

    companion object {
        /** HTTP-Client mit dem gemeinsamen JSON-Format. Fehlerstatus prüft [AbsClient] selbst. */
        fun httpClient(engine: HttpClientEngine = CIO.create()): HttpClient =
            HttpClient(engine) {
                install(ContentNegotiation) { json(BuecherJson) }
            }
    }

    private val basis = basisUrl.trimEnd('/')

    suspend fun anmelden(benutzer: String, passwort: String): AnmeldeAntwort {
        val antwort = http.post("$basis/login") {
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject {
                put("username", JsonPrimitive(benutzer))
                put("password", JsonPrimitive(passwort))
            })
        }.geprueft()
        val user = antwort.body<AbsLoginAntwort>().user
        // Legacy-Token läuft nicht ab; der JWT (accessToken) nur nach 1 h.
        val token = user.token?.takeIf { it.isNotBlank() } ?: user.accessToken
            ?: throw AbsFehler(502, "ABS lieferte keinen Token")
        return AnmeldeAntwort(token = token, benutzer = user.username)
    }

    suspend fun buecher(token: String): List<BuchKurz> {
        val bibliotheken = api(token, "/api/libraries").body<AbsBibliotheken>().libraries
        return bibliotheken.filter { it.mediaType == "book" }.flatMap { bib ->
            api(token, "/api/libraries/${bib.id}/items?sort=addedAt&desc=1&limit=0")
                .body<AbsItemListe>().results.map { it.zuKurz() }
        }
    }

    suspend fun inArbeit(token: String): List<BuchKurz> =
        api(token, "/api/me/items-in-progress").body<AbsInArbeit>().libraryItems.map { it.zuKurz() }

    suspend fun buch(token: String, id: String): BuchDetail {
        val item = api(token, "/api/items/$id?expanded=1").body<AbsItem>()
        val meta = item.media.metadata
        return BuchDetail(
            kurz = item.zuKurz(),
            beschreibung = meta.descriptionPlain ?: meta.description,
            seiten = null,
            dauerSekunden = item.media.duration?.takeIf { it > 0 },
            dateiGroesse = item.media.ebookFile?.metadata?.size ?: item.media.size ?: item.size,
        )
    }

    suspend fun dateipfad(token: String, id: String): String {
        val item = api(token, "/api/items/$id?expanded=1").body<AbsItem>()
        return item.media.ebookFile?.metadata?.path
            ?: throw AbsFehler(404, "Keine E-Book-Datei für $id")
    }

    suspend fun fortschritt(token: String, id: String): Fortschritt? {
        val antwort = http.get("$basis/api/me/progress/$id") { bearerAuth(token) }
        if (antwort.status == HttpStatusCode.NotFound) return null
        val f = antwort.geprueft().body<AbsFortschritt>()
        return Fortschritt(
            buchId = f.libraryItemId ?: id,
            anteil = f.ebookProgress ?: f.progress,
            locator = f.ebookLocation,
            fertig = f.isFinished,
            aktualisiert = f.lastUpdate,
        )
    }

    suspend fun fortschrittSetzen(token: String, id: String, f: FortschrittSetzen) {
        http.patch("$basis/api/me/progress/$id") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject {
                put("ebookProgress", JsonPrimitive(f.anteil))
                put("ebookLocation", f.locator?.let { JsonPrimitive(it) } ?: JsonNull)
                put("isFinished", JsonPrimitive(f.fertig))
            })
        }.geprueft()
    }

    suspend fun cover(token: String, id: String): HttpResponse = api(token, "/api/items/$id/cover")

    suspend fun ebook(token: String, id: String, range: String?): HttpResponse =
        api(token, "/api/items/$id/ebook") { if (range != null) header(HttpHeaders.Range, range) }

    private suspend fun api(
        token: String,
        pfad: String,
        extra: HttpRequestBuilder.() -> Unit = {},
    ): HttpResponse =
        http.get("$basis$pfad") {
            bearerAuth(token)
            extra()
        }.geprueft()

    private suspend fun HttpResponse.geprueft(): HttpResponse {
        if (!status.isSuccess()) throw AbsFehler(status.value, "ABS antwortete ${status.value}: ${bodyAsText().take(200)}")
        return this
    }

    private fun AbsItem.zuKurz(): BuchKurz {
        val m = media
        val format = when {
            m.ebookFormat != null -> BuchFormat.ausEndung(m.ebookFormat)
            m.numAudioFiles > 0 || m.numTracks > 0 -> BuchFormat.HOERBUCH
            else -> BuchFormat.ANDERES
        }
        return BuchKurz(
            id = id,
            titel = m.metadata.title,
            autor = m.metadata.authorName?.takeIf { it.isNotBlank() },
            reihe = m.metadata.seriesName?.takeIf { it.isNotBlank() },
            format = format,
            hinzugefuegt = addedAt,
            fortschritt = null,
        )
    }
}
