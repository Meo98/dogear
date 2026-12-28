package app.liber.server.verwaltung

import app.liber.server.Einstellungen
import app.liber.server.abs.AbsClient
import app.liber.server.abs.AbsFehler
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.nichtAngemeldet
import app.liber.server.token
import app.liber.server.vorschlag.VorschlagDienst
import app.liber.shared.Fehler
import app.liber.shared.VerwaltungsRechte
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.hooks.CallFailed
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.util.AttributeKey

/** 403-Text, wenn Liber oder ABS eine Verwaltungsaktion verweigert. */
internal const val KEINE_BERECHTIGUNG = "Keine Berechtigung"

internal const val NUR_LESEN = "Prüfmodus: nur lesen"

/** Antwort, wenn der Server ohne Verwaltung läuft (nur Tests bzw. alter Aufruf von `liber(…)`). */
internal const val VERWALTUNG_WEG = "Verwaltung gerade nicht verfügbar"

private val RECHTE_CACHE = AttributeKey<RechteCache>("RechteCache")

class VerwaltungKontextKonfiguration {
    lateinit var rechte: RechteCache
}

/**
 * Für alle Verwaltungsrouten: legt den [RechteCache] in den Call (für [mitRecht]) und vergisst die
 * gecachten Rechte des Aufrufers, sobald ABS einen Aufruf mit 403 verweigert. Die Antwort (403
 * [KEINE_BERECHTIGUNG]) macht danach StatusPages.
 */
internal val VerwaltungKontext = createRouteScopedPlugin("VerwaltungKontext", ::VerwaltungKontextKonfiguration) {
    val rechte = pluginConfig.rechte
    onCall { call -> call.attributes.put(RECHTE_CACHE, rechte) }
    on(CallFailed) { call, ursache ->
        if (ursache is AbsFehler && ursache.status == 403) call.token()?.let { rechte.vergessen(it) }
    }
}

/**
 * Hängt `/verwaltung/…` an (innerhalb von `route("/api")`). Jede Aktion läuft mit dem Token des Aufrufers.
 * [abs], [verwaltung], [anfragenDb] und [vorschlaege] brauchen erst die Routen der folgenden Tasks.
 */
@Suppress("UNUSED_PARAMETER")
fun Route.verwaltungRouten(
    abs: AbsClient,
    verwaltung: AbsVerwaltung,
    rechte: RechteCache,
    einst: Einstellungen,
    anfragenDb: AnfrageDb?,
    vorschlaege: VorschlagDienst?,
) {
    route("/verwaltung") {
        install(VerwaltungKontext) { this.rechte = rechte }
        get("/rechte") {
            val token = call.token() ?: return@get call.nichtAngemeldet()
            val r = rechte.von(token)
            call.respond(VerwaltungsRechte(r.admin, r.aendern, r.loeschen, r.hochladen, r.coverImBuchordner, einst.absWebUrl))
        }
    }
}

/**
 * Token und Rechte des Aufrufers, wenn [pruefen] sie erlaubt. Sonst antwortet die Funktion selbst
 * (401 ohne Anmeldung, 403 [KEINE_BERECHTIGUNG]) und gibt null; ABS bekommt dann keinen Aufruf am Buch.
 * Nur in Routen mit [VerwaltungKontext].
 */
suspend fun ApplicationCall.mitRecht(pruefen: (AbsRechte) -> Boolean): Pair<String, AbsRechte>? {
    val token = token() ?: run {
        nichtAngemeldet()
        return null
    }
    val rechte = attributes[RECHTE_CACHE].von(token)
    if (!pruefen(rechte)) {
        respond(HttpStatusCode.Forbidden, Fehler(KEINE_BERECHTIGUNG))
        return null
    }
    return token to rechte
}

/** Prüfmodus (`VERWALTUNG_NUR_LESEN=1`): antwortet 503 [NUR_LESEN] und gibt true; ABS wird nicht gefragt. */
suspend fun ApplicationCall.nurLesenGesperrt(einst: Einstellungen): Boolean {
    if (!einst.verwaltungNurLesen) return false
    respond(HttpStatusCode.ServiceUnavailable, Fehler(NUR_LESEN))
    return true
}
