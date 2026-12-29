package app.liber.server.konten

import app.liber.server.aufrufer
import app.liber.server.herkunft
import app.liber.server.nichtAngemeldet
import app.liber.server.verwaltung.jsonLesen
import app.liber.shared.Fehler
import app.liber.shared.PasswortAendern
import app.liber.server.web.WebSitzungen
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val NUR_EIGENE_KONTEN = "Nur mit eigenen Konten verfügbar"

/** Höchstgrösse des Bodys von `PUT /konto/passwort` (zwei Passwörter zu je höchstens 256 Zeichen passen gut). */
private const val MAX_PASSWORT_BODY = 4L * 1024

/**
 * Das eigene Konto (`/konto`, Entscheid 18 `konto`): Geräte ansehen und abmelden, überall abmelden, Passwort ändern.
 * Ohne eigene Konten ([konten] null, also `abs` oder `nativ`+`abs`) antwortet jeder Pfad 503 [NUR_EIGENE_KONTEN].
 * Fehler (401, 403, 404, 422, 429) setzt StatusPages aus den Ausnahmen von [EigeneKonten]. Vor der Geräteliste
 * räumt [webSitzungen] abgelaufene Web-Sitzungen weg.
 */
fun Route.kontoRouten(konten: EigeneKonten?, webSitzungen: WebSitzungen? = null) {
    route("/konto") {
        if (konten == null) {
            route("{...}") {
                handle { call.respond(HttpStatusCode.ServiceUnavailable, Fehler(NUR_EIGENE_KONTEN)) }
            }
            return@route
        }
        get("/geraete") {
            val a = call.aufrufer(konten) ?: return@get call.nichtAngemeldet()
            // Abgelaufene Web-Sitzungen samt Token zuerst weg: sonst stünden sie als «Web – …» in der Liste.
            webSitzungen?.let { s -> withContext(Dispatchers.IO) { s.aufraeumen() } }
            call.respond(konten.geraete(a))
        }
        delete("/geraete/{id}") {
            val a = call.aufrufer(konten) ?: return@delete call.nichtAngemeldet()
            konten.geraetAbmelden(a, call.parameters["id"].orEmpty())
            call.respond(HttpStatusCode.NoContent)
        }
        post("/ueberall-abmelden") {
            val a = call.aufrufer(konten) ?: return@post call.nichtAngemeldet()
            konten.ueberallAbmelden(a)
            call.respond(HttpStatusCode.NoContent)
        }
        put("/passwort") {
            val a = call.aufrufer(konten) ?: return@put call.nichtAngemeldet()
            val p = call.jsonLesen(PasswortAendern.serializer(), MAX_PASSWORT_BODY) ?: return@put
            konten.passwortAendern(a, p.alt, p.neu, call.herkunft())
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
