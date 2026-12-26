package ch.buecherei.app.daten

import ch.buecherei.shared.AnmeldeAnfrage
import ch.buecherei.shared.AnmeldeAntwort
import ch.buecherei.shared.BuchDetail
import ch.buecherei.shared.BuchKurz
import ch.buecherei.shared.BuecherJson
import ch.buecherei.shared.ComicInhalt
import ch.buecherei.shared.Fehler
import ch.buecherei.shared.Fortschritt
import ch.buecherei.shared.FortschrittSetzen
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.flow.first
import java.io.IOException

sealed class ApiFehler(meldung: String) : Exception(meldung) {
    object AnmeldungAbgelaufen : ApiFehler("Anmeldung abgelaufen")
    object NichtErreichbar : ApiFehler("Server nicht erreichbar")
    data class Server(val meldung: String) : ApiFehler(meldung)
}

fun neuerHttpClient(engine: HttpClientEngine? = null): HttpClient {
    val konfig: io.ktor.client.HttpClientConfig<*>.() -> Unit = {
        install(ContentNegotiation) { json(BuecherJson) }
        expectSuccess = false
    }
    return if (engine == null) HttpClient(OkHttp, konfig) else HttpClient(engine, konfig)
}

/** Dünner Client für die Bücherei-API. Bei 401 wird die Sitzung beendet. */
class ServerApi(private val http: HttpClient, private val sitzung: Sitzung) {

    /** Anmeldung vor bestehender Sitzung: URL kommt aus der Maske, 401 heisst falsche Zugangsdaten. */
    suspend fun anmelden(serverUrl: String, benutzer: String, passwort: String): AnmeldeAntwort {
        val antwort = aufruf {
            http.post(basis(serverUrl) + "/api/anmelden") {
                contentType(ContentType.Application.Json)
                setBody(AnmeldeAnfrage(benutzer, passwort))
            }
        }
        if (antwort.status == HttpStatusCode.Unauthorized) {
            throw ApiFehler.Server(meldung(antwort) ?: "Benutzername oder Passwort falsch")
        }
        return pruefen(antwort).body()
    }

    suspend fun bibliothek(typ: String? = null): List<BuchKurz> =
        angemeldet("/api/bibliothek" + if (typ != null) "?typ=$typ" else "").body()

    suspend fun weiter(): List<BuchKurz> = angemeldet("/api/weiter").body()

    suspend fun buch(id: String): BuchDetail = angemeldet("/api/buch/$id").body()

    suspend fun fortschritt(id: String): Fortschritt? {
        val antwort = angemeldet("/api/buch/$id/fortschritt")
        return if (antwort.status == HttpStatusCode.NoContent) null else antwort.body()
    }

    suspend fun fortschrittSetzen(id: String, f: FortschrittSetzen) {
        angemeldet("/api/buch/$id/fortschritt", methode = "PUT") {
            contentType(ContentType.Application.Json)
            setBody(f)
        }
    }

    suspend fun comicInhalt(id: String): ComicInhalt = angemeldet("/api/buch/$id/comic").body()

    suspend fun seitenUrl(id: String, index: Int, groesse: String = "gross"): String =
        "${serverUrl()}/api/buch/$id/comic/seite/$index?groesse=$groesse"

    suspend fun dateiUrl(id: String): String = "${serverUrl()}/api/buch/$id/datei"

    suspend fun coverUrl(id: String): String = "${serverUrl()}/api/buch/$id/cover"

    /** Header für Bild- und Datei-Ladevorgänge ausserhalb dieses Clients. */
    suspend fun authHeader(): Pair<String, String> = HttpHeaders.Authorization to "Bearer ${zustand().token}"

    private suspend fun zustand(): SitzungZustand =
        sitzung.zustand.first() ?: throw ApiFehler.AnmeldungAbgelaufen

    private suspend fun serverUrl(): String = basis(zustand().serverUrl)

    private fun basis(url: String) = url.trim().trimEnd('/')

    private suspend fun angemeldet(
        pfad: String,
        methode: String = "GET",
        block: HttpRequestBuilder.() -> Unit = {},
    ): HttpResponse {
        val z = zustand()
        val url = basis(z.serverUrl) + pfad
        val antwort = aufruf {
            val b: HttpRequestBuilder.() -> Unit = {
                header(HttpHeaders.Authorization, "Bearer ${z.token}")
                block()
            }
            if (methode == "PUT") http.put(url, b) else http.get(url, b)
        }
        if (antwort.status == HttpStatusCode.Unauthorized) {
            sitzung.abmelden()
            throw ApiFehler.AnmeldungAbgelaufen
        }
        return pruefen(antwort)
    }

    private suspend fun aufruf(block: suspend () -> HttpResponse): HttpResponse =
        try {
            block()
        } catch (e: IOException) {
            throw ApiFehler.NichtErreichbar
        }

    private suspend fun pruefen(antwort: HttpResponse): HttpResponse {
        if (antwort.status.value in 200..299) return antwort
        throw ApiFehler.Server(meldung(antwort) ?: "Fehler ${antwort.status.value}")
    }

    private suspend fun meldung(antwort: HttpResponse): String? =
        try {
            antwort.body<Fehler>().meldung
        } catch (e: Exception) {
            null
        }
}
