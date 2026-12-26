package ch.buecherei.server

import ch.buecherei.server.abs.AbsClient
import ch.buecherei.server.abs.AbsFehler
import ch.buecherei.shared.AnmeldeAnfrage
import ch.buecherei.shared.BuchFormat
import ch.buecherei.shared.BuecherJson
import ch.buecherei.shared.Fehler
import ch.buecherei.shared.FortschrittSetzen
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.utils.io.copyTo

/** Hängt alle API-Routen an; ABS bleibt Quelle der Wahrheit. */
fun Application.buecherei(abs: AbsClient, einst: Einstellungen) {
    install(ContentNegotiation) { json(BuecherJson) }
    install(StatusPages) {
        exception<AbsFehler> { call, e ->
            when (e.status) {
                401 -> call.respond(HttpStatusCode.Unauthorized, Fehler("Anmeldung abgelaufen"))
                404 -> call.respond(HttpStatusCode.NotFound, Fehler("Nicht gefunden"))
                else -> call.respond(HttpStatusCode.BadGateway, Fehler("Audiobookshelf antwortet nicht"))
            }
        }
        // Verbindungsfehler zu ABS u. ä.: nicht als 500 mit Stacktrace nach aussen.
        exception<java.io.IOException> { call, _ ->
            call.respond(HttpStatusCode.BadGateway, Fehler("Audiobookshelf antwortet nicht"))
        }
    }

    routing {
        route("/api") {
            get("/status") {
                call.respond(mapOf("app" to "buecherei", "version" to "0.1.0"))
            }
            post("/anmelden") {
                val a = call.receive<AnmeldeAnfrage>()
                call.respond(abs.anmelden(a.benutzer, a.passwort))
            }
            get("/bibliothek") {
                val token = call.token() ?: return@get call.nichtAngemeldet()
                val alle = abs.buecher(token)
                val gefiltert = when (call.request.queryParameters["typ"]) {
                    "buecher" -> alle.filter { it.format != BuchFormat.HOERBUCH }
                    "hoerbuecher" -> alle.filter { it.format == BuchFormat.HOERBUCH }
                    else -> alle
                }
                call.respond(gefiltert)
            }
            get("/weiter") {
                val token = call.token() ?: return@get call.nichtAngemeldet()
                call.respond(abs.inArbeit(token))
            }
            route("/buch/{id}") {
                get {
                    val token = call.token() ?: return@get call.nichtAngemeldet()
                    call.respond(abs.buch(token, call.parameters["id"]!!))
                }
                get("/cover") {
                    val token = call.token() ?: return@get call.nichtAngemeldet()
                    abs.cover(token, call.parameters["id"]!!) { antwort ->
                        call.response.header(HttpHeaders.CacheControl, "max-age=86400")
                        call.durchreichen(antwort)
                    }
                }
                get("/datei") {
                    val token = call.token() ?: return@get call.nichtAngemeldet()
                    val range = call.request.header(HttpHeaders.Range)
                    abs.ebook(token, call.parameters["id"]!!, range) { antwort ->
                        call.durchreichen(antwort)
                    }
                }
                get("/fortschritt") {
                    val token = call.token() ?: return@get call.nichtAngemeldet()
                    val f = abs.fortschritt(token, call.parameters["id"]!!)
                    if (f == null) call.respond(HttpStatusCode.NoContent) else call.respond(f)
                }
                put("/fortschritt") {
                    val token = call.token() ?: return@put call.nichtAngemeldet()
                    val f = call.receive<FortschrittSetzen>()
                    abs.fortschrittSetzen(token, call.parameters["id"]!!, f)
                    call.respond(HttpStatusCode.NoContent)
                }
            }
        }
    }
}

private fun ApplicationCall.token(): String? =
    request.header(HttpHeaders.Authorization)
        ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
        ?.substring(7)?.trim()?.takeIf { it.isNotEmpty() }

private suspend fun ApplicationCall.nichtAngemeldet() =
    respond(HttpStatusCode.Unauthorized, Fehler("Anmeldung fehlt"))

/** Streamt den ABS-Body samt Status und Datei-Headern weiter, ohne ihn im Speicher zu halten. */
private suspend fun ApplicationCall.durchreichen(antwort: HttpResponse) {
    for (name in listOf(HttpHeaders.ContentRange, HttpHeaders.AcceptRanges)) {
        antwort.headers[name]?.let { response.header(name, it) }
    }
    val typ = antwort.headers[HttpHeaders.ContentType]?.let { ContentType.parse(it) }
    val laenge = antwort.headers[HttpHeaders.ContentLength]?.toLongOrNull()
    respondBytesWriter(contentType = typ, status = antwort.status, contentLength = laenge) {
        antwort.bodyAsChannel().copyTo(this)
    }
}
