package app.dogear.server

import app.dogear.server.abs.AbsClient
import app.dogear.server.abs.AbsFehler
import app.dogear.shared.AnmeldeAnfrage
import app.dogear.shared.BuchFormat
import app.dogear.shared.DogearJson
import app.dogear.server.comic.ComicDienst
import app.dogear.server.comic.Groesse
import app.dogear.server.comic.SeiteNichtGefunden
import app.dogear.server.comic.UngueltigesArchiv
import app.dogear.shared.Fehler
import app.dogear.shared.FortschrittSetzen
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.utils.io.copyTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths

/** Erlaubte Buch-IDs (ABS vergibt UUIDs bzw. li_…); alles andere geht nicht an ABS weiter. */
private val BUCH_ID = Regex("[A-Za-z0-9_-]+")

private class UngueltigeBuchId : Exception("Ungültige Buch-ID")

/** Prüft `{id}` am Eingang jeder Buch-Route, noch vor der Anmeldung und vor ABS. */
private val BuchIdPruefen = createRouteScopedPlugin("BuchIdPruefen") {
    onCall { call ->
        val id = call.parameters["id"]
        if (id == null || !BUCH_ID.matches(id)) throw UngueltigeBuchId()
    }
}

/** Hängt alle API-Routen an; ABS bleibt Quelle der Wahrheit. */
fun Application.dogear(abs: AbsClient, einst: Einstellungen) {
    val comics = ComicDienst(einst.cacheDir)
    install(ContentNegotiation) { json(DogearJson) }
    install(StatusPages) {
        exception<AbsFehler> { call, e ->
            when (e.status) {
                401 -> call.respond(HttpStatusCode.Unauthorized, Fehler("Anmeldung abgelaufen"))
                404 -> call.respond(HttpStatusCode.NotFound, Fehler("Nicht gefunden"))
                else -> call.respond(HttpStatusCode.BadGateway, Fehler("Audiobookshelf antwortet nicht"))
            }
        }
        exception<UngueltigesArchiv> { call, _ ->
            call.respond(HttpStatusCode.UnprocessableEntity, Fehler("Comic lässt sich nicht öffnen"))
        }
        exception<SeiteNichtGefunden> { call, _ ->
            call.respond(HttpStatusCode.NotFound, Fehler("Seite nicht gefunden"))
        }
        exception<UngueltigeBuchId> { call, _ ->
            call.respond(HttpStatusCode.BadRequest, Fehler("Ungültige Buch-ID"))
        }
        exception<PfadVerboten> { call, _ ->
            call.respond(HttpStatusCode.Forbidden, Fehler("Zugriff verweigert"))
        }
        // Verbindungsfehler zu ABS u. ä.: nicht als 500 mit Stacktrace nach aussen.
        exception<java.io.IOException> { call, _ ->
            call.respond(HttpStatusCode.BadGateway, Fehler("Audiobookshelf antwortet nicht"))
        }
    }

    routing {
        route("/api") {
            get("/status") {
                call.respond(mapOf("app" to "dogear", "version" to "0.1.0"))
            }
            post("/anmelden") {
                val a = call.receive<AnmeldeAnfrage>()
                try {
                    call.respond(abs.anmelden(a.benutzer, a.passwort))
                } catch (e: AbsFehler) {
                    // 401 beim Login heisst falsche Zugangsdaten, nicht «Anmeldung abgelaufen».
                    if (e.status != 401) throw e
                    call.respond(HttpStatusCode.Unauthorized, Fehler("Benutzername oder Passwort falsch"))
                }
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
                install(BuchIdPruefen)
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
                get("/comic") {
                    val token = call.token() ?: return@get call.nichtAngemeldet()
                    val id = call.parameters["id"]!!
                    call.respond(comics.inhalt(id, comicPfad(abs, einst, token, id)))
                }
                get("/comic/seite/{n}") {
                    val token = call.token() ?: return@get call.nichtAngemeldet()
                    val id = call.parameters["id"]!!
                    val groesse = when (call.request.queryParameters["groesse"]) {
                        null, "gross" -> Groesse.GROSS
                        "klein" -> Groesse.KLEIN
                        else -> return@get call.respond(HttpStatusCode.BadRequest, Fehler("Unbekannte Grösse"))
                    }
                    val n = call.parameters["n"]!!.toIntOrNull() ?: throw SeiteNichtGefunden(-1)
                    val datei = comics.seite(id, comicPfad(abs, einst, token, id), n, groesse)
                    val bytes = withContext(Dispatchers.IO) { Files.readAllBytes(datei) }
                    call.response.header(HttpHeaders.CacheControl, "max-age=31536000, immutable")
                    call.respondBytes(bytes, ContentType.Image.JPEG)
                }
                get("/hoerbuch") {
                    val token = call.token() ?: return@get call.nichtAngemeldet()
                    call.respond(abs.hoerbuch(token, call.parameters["id"]!!))
                }
                get("/spur/{index}") {
                    val index = call.parameters["index"]?.toIntOrNull()?.takeIf { it >= 0 }
                        ?: return@get call.respond(HttpStatusCode.BadRequest, Fehler("Ungültiger Spur-Index"))
                    val token = call.token() ?: return@get call.nichtAngemeldet()
                    val range = call.request.header(HttpHeaders.Range)
                    abs.spur(token, call.parameters["id"]!!, index, range) { antwort ->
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

/** Pfad ausserhalb von `medienDir` (nach Auflösen von `..` und Symlinks). */
private class PfadVerboten : Exception("Pfad ausserhalb von medienDir")

/** Archivpfad aus ABS; muss real unter `medienDir` liegen. */
private suspend fun comicPfad(abs: AbsClient, einst: Einstellungen, token: String, id: String): Path {
    val roh = Paths.get(abs.dateipfad(token, id))
    return withContext(Dispatchers.IO) {
        try {
            val real = roh.toRealPath()
            if (!real.startsWith(einst.medienDir.toRealPath())) throw PfadVerboten()
            real
        } catch (e: NoSuchFileException) {
            throw AbsFehler(404, "Datei fehlt: $roh")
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
