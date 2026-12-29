package app.liber.server.web

import app.liber.server.backend.AnmeldungAbgelehnt
import app.liber.server.backend.Konten
import app.liber.server.backend.NichtAngemeldet
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.herkunft
import app.liber.server.konten.TOKEN_VERWEIS
import app.liber.server.konten.sha256Hex
import app.liber.shared.AnmeldeAnfrage
import app.liber.shared.Fehler
import app.liber.shared.WebIch
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.request.ApplicationRequest
import io.ktor.server.request.header
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.util.AttributeKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI

/** Header, den nur das eigene Web-Frontend setzt; fremde Seiten können ihn ohne CORS nicht mitschicken. */
const val WEB_HEADER = "X-Liber-Web"

/** Cookie-Laufzeit in Sekunden (30 Tage, wie [GUELTIG_MS]). */
private const val COOKIE_MAX_AGE = GUELTIG_MS / 1000

/** Die Web-Sitzungen der Anwendung, für `ApplicationCall.token()`; fehlt der Schlüssel, gibt es nur Bearer. */
internal val WEB_SITZUNGEN = AttributeKey<WebSitzungen>("WebSitzungen")

/** CSRF-Verdacht: wird in `liber()` zu 403 «Anfrage abgelehnt». */
class CsrfAbgelehnt : Exception("Anfrage abgelehnt")

/**
 * Token aus `Authorization: Bearer …`; null, wenn der Header fehlt, leer ist, kein Bearer ist oder mit
 * [TOKEN_VERWEIS] beginnt (ein Verweis einer Web-Sitzung ist nie ein Bearer, Entscheid 3).
 */
internal fun ApplicationRequest.bearerToken(): String? =
    header(HttpHeaders.Authorization)
        ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
        ?.substring(7)?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith(TOKEN_VERWEIS, ignoreCase = true) }

/** Rohe Sitzungs-ID aus dem Cookie (ungeprüft). */
internal fun ApplicationRequest.sitzungsId(): String? = cookies.rawCookies[SITZUNG_COOKIE]

/** Die Web-Sitzung im Cookie; null ohne Cookie, ohne Sitzungen oder bei ungültiger Sitzung. */
internal suspend fun ApplicationCall.webSitzung(): WebSitzung? {
    val id = request.sitzungsId() ?: return null
    val sitzungen = application.attributes.getOrNull(WEB_SITZUNGEN) ?: return null
    return withContext(Dispatchers.IO) { sitzungen.aufloesen(id) }
}

/**
 * Das ABS-Token der Web-Sitzung im Cookie; null ohne Cookie, ohne Sitzungen, bei ungültiger Sitzung und für
 * Sitzungen mit Token-Verweis (eigene Konten: dort gibt es kein ABS-Token, nur ABS-Pfade fragen danach).
 */
internal suspend fun ApplicationCall.webToken(): String? =
    webSitzung()?.takeIf { it.tokenHash == null }?.absToken

/**
 * Aufrufer der Web-Sitzung im Cookie (ohne Bearer); null ohne gültige Sitzung. Eine Sitzung mit Token-Verweis
 * wird zu [Aufrufer.webVerweis]. Unter eigenen Konten gilt eine alte ABS-Sitzung nicht mehr (Entscheid 3).
 */
internal suspend fun ApplicationCall.sitzungsAufrufer(konten: Konten): Aufrufer? {
    val s = webSitzung() ?: return null
    s.tokenHash?.let { return Aufrufer.webVerweis(it, konten::ichAusVerweis) }
    if (konten.eigeneTokens) return null
    return Aufrufer(s.absToken, konten::ich)
}

/** Einstellungen für [CsrfSchutz]. */
class CsrfKonfig {
    /** Exakte Origins, die zusätzlich zum eigenen Host gelten (LIBER_ORIGIN). */
    var erlaubteOrigins: Set<String> = emptySet()
}

/**
 * CSRF-Schutz für alles unter `/api`:
 * - Ein `Origin`-Header muss denselben Host (samt Port) haben wie der `Host`-Header oder exakt in
 *   [CsrfKonfig.erlaubteOrigins] stehen. `X-Forwarded-Host` zählt bewusst nicht (vom Client fälschbar).
 * - Ohne Bearer, aber mit Sitzungs-Cookie brauchen alle Methoden ausser GET/HEAD `X-Liber-Web: 1`.
 * Die App schickt Bearer und keinen Origin, für sie ändert sich nichts.
 */
val CsrfSchutz = createRouteScopedPlugin("CsrfSchutz", ::CsrfKonfig) {
    val erlaubt = pluginConfig.erlaubteOrigins
    onCall { call ->
        val req = call.request
        req.header(HttpHeaders.Origin)?.let { origin ->
            if (origin !in erlaubt && !gleicherHost(origin, req.header(HttpHeaders.Host))) throw CsrfAbgelehnt()
        }
        val lesend = req.httpMethod == HttpMethod.Get || req.httpMethod == HttpMethod.Head
        if (!lesend && req.bearerToken() == null && req.sitzungsId() != null && req.header(WEB_HEADER) != "1") {
            throw CsrfAbgelehnt()
        }
    }
}

/** true, wenn [origin] (`scheme://host[:port]`) genau auf [host] (`host[:port]`) zeigt. */
private fun gleicherHost(origin: String, host: String?): Boolean {
    if (host.isNullOrBlank()) return false
    val uri = runCatching { URI(origin) }.getOrNull() ?: return false
    if (uri.scheme?.lowercase() !in setOf("http", "https")) return false
    val name = uri.host ?: return false
    val autoritaet = if (uri.port == -1) name else "$name:${uri.port}"
    return autoritaet.equals(host.trim(), ignoreCase = true)
}

private fun sitzungsCookie(wert: String, maxAge: Long): String =
    "$SITZUNG_COOKIE=$wert; Max-Age=$maxAge; Path=/; Secure; HttpOnly; SameSite=Strict"

/** Web-Anmeldung unter `/web` (innerhalb von `/api`, also hinter [CsrfSchutz]). [sitzungen] null = keine Datenbank. */
fun Route.webRouten(konten: Konten, sitzungen: WebSitzungen?) {
    route("/web") {
        post("/anmelden") {
            // Auch ohne Cookie: sonst könnte eine fremde Seite den Browser in ein fremdes Konto anmelden.
            if (call.request.header(WEB_HEADER) != "1") throw CsrfAbgelehnt()
            val s = sitzungen
                ?: return@post call.respond(HttpStatusCode.ServiceUnavailable, Fehler("Web-Anmeldung gerade nicht verfügbar"))
            val a = call.receive<AnmeldeAnfrage>()
            // Unter eigenen Konten heisst der Token in der Geräteliste «Web – <User-Agent>»; ABS übergeht die Herkunft.
            val herkunft = call.herkunft().let { it.copy(geraet = "Web – " + it.geraet) }
            val antwort = try {
                konten.anmelden(a.benutzer, a.passwort, herkunft)
            } catch (e: AnmeldungAbgelehnt) {
                return@post call.respond(HttpStatusCode.Unauthorized, Fehler("Benutzername oder Passwort falsch"))
            }
            // Eigene Konten: die Sitzung bekommt nur den Hash, der rohe Token wird hier verworfen.
            val tokenHash = if (konten.eigeneTokens) sha256Hex(antwort.token) else null
            val alt = call.request.sitzungsId()
            val id = try {
                withContext(Dispatchers.IO) {
                    // Eine schon vorhandene Sitzung dieses Browsers endet samt ihrem Token: das alte Cookie wird
                    // sonst nie mehr abgemeldet.
                    alt?.let(s::beenden)
                    s.anlegen(antwort.token, antwort.benutzer, tokenHash)
                }
            } catch (e: Exception) {
                // Ohne Sitzung kennt niemand den Token: nicht als Leiche in der Geräteliste stehen lassen.
                if (tokenHash != null) konten.abmelden(Aufrufer.webVerweis(tokenHash, konten::ichAusVerweis))
                throw e
            }
            call.response.header(HttpHeaders.SetCookie, sitzungsCookie(id, COOKIE_MAX_AGE))
            call.response.header(HttpHeaders.CacheControl, "no-store")
            // Der Token (ABS oder eigener) bleibt im Server.
            call.respond(WebIch(antwort.benutzer))
        }
        post("/abmelden") {
            val id = call.request.sitzungsId()
            if (id != null && sitzungen != null) {
                // Zuerst den Token widerrufen (eigene Konten; leert Konto-Cache und PubProxy-Zuordnung), dann die Sitzung.
                call.sitzungsAufrufer(konten)?.let { konten.abmelden(it) }
                withContext(Dispatchers.IO) { sitzungen.beenden(id) }
            }
            call.response.header(HttpHeaders.SetCookie, sitzungsCookie("", 0))
            call.respond(HttpStatusCode.NoContent)
        }
        get("/ich") {
            val id = call.request.sitzungsId()
            val sitzung = (if (id == null || sitzungen == null) null else withContext(Dispatchers.IO) { sitzungen.aufloesen(id) })
                ?: return@get call.respond(HttpStatusCode.Unauthorized, Fehler("Anmeldung fehlt"))
            // Eigene Konten: der Token entscheidet (widerrufen oder gesperrt heisst abgemeldet), nicht die Sitzungszeile.
            val name = if (!konten.eigeneTokens) {
                sitzung.benutzer
            } else {
                val hash = sitzung.tokenHash ?: return@get call.respond(HttpStatusCode.Unauthorized, Fehler("Anmeldung fehlt"))
                try {
                    konten.ichAusVerweis(hash).name
                } catch (e: NichtAngemeldet) {
                    return@get call.respond(HttpStatusCode.Unauthorized, Fehler("Anmeldung fehlt"))
                }
            }
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(WebIch(name))
        }
    }
}
