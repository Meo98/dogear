package app.liber.server

import app.liber.server.abs.AbsClient
import app.liber.server.abs.AbsFehler
import app.liber.server.anfrage.Abgleich
import app.liber.server.backend.AnmeldungAbgelehnt
import app.liber.server.backend.Backend
import app.liber.server.backend.KeinZugriff
import app.liber.server.backend.Herkunft
import app.liber.server.backend.Konten
import app.liber.server.backend.Konflikt
import app.liber.server.backend.NichtAngemeldet
import app.liber.server.backend.ZU_VIELE_VERSUCHE
import app.liber.server.backend.ZuVieleVersuche
import app.liber.server.backend.NichtGefunden
import app.liber.server.backend.UngueltigeEingabe
import app.liber.server.backend.NichtVerfuegbar
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.zuKurz
import app.liber.server.konten.Anmeldebremse
import app.liber.server.konten.EigeneKonten
import app.liber.server.konten.clientIp
import app.liber.server.konten.geraetName
import app.liber.server.konten.kontoRouten
import app.liber.server.konten.sha256Hex
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.anfrage.FALSCHE_VERSION_MELDUNG
import app.liber.server.anfrage.GELOESCHT_MELDUNG
import app.liber.server.anfrage.schonVorhanden
import app.liber.server.quelle.COVER_ID
import app.liber.server.quelle.GesperrtesAngebot
import app.liber.server.quelle.KeinPassendesAngebot
import app.liber.server.quelle.ShelfmarkClient
import app.liber.server.quelle.ShelfmarkFehler
import app.liber.server.quelle.gueltigeQuelleId
import app.liber.server.vorschlag.GENRES
import app.liber.server.vorschlag.VorschlagDienst
import app.liber.server.vorschlag.verlauf
import app.liber.server.verwaltung.AbsVerwaltung
import app.liber.server.verwaltung.CoverUploads
import app.liber.server.verwaltung.CoverVorschau
import app.liber.server.verwaltung.KEINE_BERECHTIGUNG
import app.liber.server.verwaltung.NUR_LESEN
import app.liber.server.verwaltung.RechteCache
import app.liber.server.verwaltung.AbsTreffer
import app.liber.server.verwaltung.TrefferRegister
import app.liber.server.verwaltung.beschreibungGekappt
import app.liber.server.verwaltung.VERWALTUNG_WEG
import app.liber.server.verwaltung.eigen.EigeneVerwaltung
import app.liber.server.verwaltung.eigen.eigeneVerwaltungRouten
import app.liber.server.verwaltung.verwaltungRouten
import app.liber.server.bibliothek.SchattenVergleich
import app.liber.server.web.CsrfAbgelehnt
import app.liber.server.web.CsrfSchutz
import app.liber.server.web.WEB_SITZUNGEN
import app.liber.server.web.WebSitzungen
import app.liber.server.web.bearerToken
import app.liber.server.web.sicherheitsHeader
import app.liber.server.web.webAuslieferung
import app.liber.server.web.sitzungsAufrufer
import app.liber.server.web.webRouten
import app.liber.server.web.webToken
import app.liber.shared.GenreAuswahl
import app.liber.shared.AnfordernAnfrage
import app.liber.shared.AnfrageStand
import app.liber.shared.Art
import app.liber.shared.Suchergebnis
import app.liber.shared.AnmeldeAnfrage
import app.liber.shared.BuchDetail
import app.liber.shared.BuchFormat
import app.liber.shared.BuchKurz
import app.liber.shared.LiberJson
import app.liber.server.comic.ComicDienst
import app.liber.server.comic.Groesse
import app.liber.server.comic.SeiteNichtGefunden
import app.liber.server.lesen.EPUB_WEG
import app.liber.server.lesen.PUB_CSP
import app.liber.server.lesen.PfadVerboten
import app.liber.server.lesen.PubProxy
import app.liber.server.lesen.UngueltigerPubPfad
import app.liber.server.lesen.pubSegmente
import app.liber.server.comic.UngueltigesArchiv
import app.liber.shared.FalscheVersion
import app.liber.shared.Fehler
import app.liber.shared.FortschrittSetzen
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
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.util.AttributeKey
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.nio.file.Files

/** Erlaubte Buch-IDs (ABS vergibt UUIDs bzw. li_…); alles andere geht nicht an ABS weiter. */
private val BUCH_ID = Regex("[A-Za-z0-9_-]+")

private class UngueltigeBuchId : Exception("Ungültige Buch-ID")

/** Prüft `{id}` am Eingang jeder Buch-Route, noch vor der Anmeldung und vor ABS. */
internal val BuchIdPruefen = createRouteScopedPlugin("BuchIdPruefen") {
    onCall { call ->
        val id = call.parameters["id"]
        if (id == null || !BUCH_ID.matches(id)) throw UngueltigeBuchId()
    }
}

/**
 * Die [Anmeldebremse] der Anwendung (dieselbe Instanz wie in `EigeneKonten`). Nur gesetzt unter `nativ`+`eigen`;
 * fehlt sie (`abs`, Hybrid), verhalten sich Anmeldung und Tokens wie 0.9.0.
 */
internal val ANMELDEBREMSE = AttributeKey<Anmeldebremse>("Anmeldebremse")

/** Version aus dem Gradle-Projekt (Ressource aus `versionsRessource` in server/build.gradle.kts). */
internal val SERVER_VERSION: String =
    Einstellungen::class.java.getResource("version.txt")?.readText()?.trim() ?: "unbekannt"

private const val QUELLEN_WEG = "Quellen gerade nicht erreichbar"

/** 502 bei einem Ein-/Ausgabefehler unter eigenen Konten (dort gibt es kein Audiobookshelf). */
private const val SERVER_WEG = "Server gerade nicht erreichbar"
private const val ANFRAGEN_WEG = "Anfragen gerade nicht verfügbar"
private const val GENRES_WEG = "Genres gerade nicht verfügbar"
private const val MAX_LIEBLINGSGENRES = 8

/** Wie bis 0.8.0: alles über Audiobookshelf (Tests und Aufrufer mit nur einem [AbsClient]). */
internal fun Application.liber(
    abs: AbsClient,
    einst: Einstellungen,
    shelfmark: ShelfmarkClient,
    anfragenDb: AnfrageDb?,
    abgleich: Abgleich?,
    vorschlaege: VorschlagDienst? = null,
    webSitzungen: WebSitzungen? = null,
    pubProxy: PubProxy? = null,
    verwaltung: AbsVerwaltung? = null,
    rechte: RechteCache? = null,
    coverVorschau: CoverVorschau? = null,
    coverUploads: CoverUploads = CoverUploads(),
    schatten: SchattenVergleich? = null,
) = liber(
    Backend.abs(abs, einst), einst, shelfmark, anfragenDb, abgleich, vorschlaege, webSitzungen, pubProxy,
    verwaltung, rechte, coverVorschau, coverUploads, abs = abs, schatten = schatten,
)

/** Hängt alle API-Routen an; Bibliothek, Fortschritt und Anmeldung kommen nur über [backend]. */
fun Application.liber(
    backend: Backend,
    einst: Einstellungen,
    shelfmark: ShelfmarkClient,
    /** null = Datenbank liess sich nicht öffnen: Lesen und Hören laufen, Anfragen antworten 503. */
    anfragenDb: AnfrageDb?,
    abgleich: Abgleich?,
    /** null = keine Vorschläge (nur Tests ohne Dienst): `/api/vorschlaege` antwortet 503. */
    vorschlaege: VorschlagDienst? = null,
    /** null = keine Datenbank: nur Bearer, `/api/web/anmelden` antwortet 503. */
    webSitzungen: WebSitzungen? = null,
    /** null = kein `readium` (READIUM nicht gesetzt): `/api/buch/{id}/pub/…` antwortet 503. */
    pubProxy: PubProxy? = null,
    /** null (eines von beiden) = keine Verwaltung: `/api/verwaltung/…` antwortet 503. */
    verwaltung: AbsVerwaltung? = null,
    rechte: RechteCache? = null,
    /** null = keine Cover-Vorschau der Treffer: `/api/verwaltung/treffer/{id}/cover` antwortet 404. */
    coverVorschau: CoverVorschau? = null,
    /** Grenzen der Cover-Uploads (gleichzeitig, Lesezeit); nur Tests ändern sie. */
    coverUploads: CoverUploads = CoverUploads(),
    /** Nur für die Verwaltung (ABS-Metadaten); null = keine Verwaltung. */
    abs: AbsClient? = null,
    /** Schattenbericht (`/api/verwaltung/schatten`); null = Schattenbetrieb aus (503). */
    schatten: SchattenVergleich? = null,
    /** Eigene Konten (`nativ`+`eigen`) für `/api/konto/…`; null = `/api/konto/…` antwortet 503. */
    eigeneKonten: EigeneKonten? = null,
    /** Eigene Verwaltung (`nativ`+`eigen`); gesetzt ersetzt sie die ABS-Verwaltung bzw. deren 503-Stummel. */
    eigeneVerwaltung: EigeneVerwaltung? = null,
) {
    val comics = ComicDienst(einst.cacheDir)
    val bib = backend.bibliothek
    val fortschritte = backend.fortschritte
    /** Metadaten-Treffer der Verwaltung (Ruling 7): einmal je Server, nur im Speicher. */
    val trefferRegister = TrefferRegister<AbsTreffer>(kappen = { it.beschreibungGekappt() })
    webSitzungen?.let { attributes.put(WEB_SITZUNGEN, it) }
    // Eigene Konten (Ruling P7): Tokens, die mit einer Web-Sitzung enden, gehen durch den Widerruf (Konto-Cache,
    // PubProxy); ein Widerruf von anderswo (Gerät abmelden, Sperren) vergisst die gemerkte Sitzung sofort.
    (backend.konten as? EigeneKonten)?.let { konten ->
        webSitzungen?.let { s ->
            s.beimTokenEnde(konten::widerrufen)
            konten.beimWiderruf(s::tokenWiderrufen)
        }
    }
    sicherheitsHeader()
    install(ContentNegotiation) { json(LiberJson) }
    install(StatusPages) {
        exception<AbsFehler> { call, e ->
            when (e.status) {
                401 -> call.respond(HttpStatusCode.Unauthorized, Fehler("Anmeldung abgelaufen"))
                // ABS verweigert dem Konto die Aktion (Recht entzogen, Bibliothek nicht freigegeben): kein Ausfall.
                403 -> call.respond(HttpStatusCode.Forbidden, Fehler(KEINE_BERECHTIGUNG))
                404 -> call.respond(HttpStatusCode.NotFound, Fehler("Nicht gefunden"))
                else -> call.respond(HttpStatusCode.BadGateway, Fehler("Audiobookshelf antwortet nicht"))
            }
        }
        exception<NichtGefunden> { call, e ->
            call.respond(HttpStatusCode.NotFound, Fehler(e.message ?: "Nicht gefunden"))
        }
        exception<KeinZugriff> { call, e ->
            call.respond(HttpStatusCode.Forbidden, Fehler(e.message ?: KEINE_BERECHTIGUNG))
        }
        exception<Konflikt> { call, e ->
            call.respond(HttpStatusCode.Conflict, Fehler(e.message.orEmpty()))
        }
        exception<UngueltigeEingabe> { call, e ->
            call.respond(HttpStatusCode.UnprocessableEntity, Fehler(e.message.orEmpty()))
        }
        exception<NichtVerfuegbar> { call, e ->
            call.respond(HttpStatusCode.ServiceUnavailable, Fehler(e.message.orEmpty()))
        }
        // Eigene Konten: Token unbekannt, widerrufen oder Konto gesperrt. Mit Bremse zählt der Bearer als unbekannt.
        exception<NichtAngemeldet> { call, _ ->
            val bremse = call.application.attributes.getOrNull(ANMELDEBREMSE)
            val bearer = call.request.bearerToken()
            if (bremse != null && bearer != null) {
                val ip = call.clientIp()
                // Wege, die das Konto ohne `a.ich()` prüfen (KontoZugang, eigene Verwaltung), bremsen hier wie
                // [aufrufer]: Hat die IP schon zu viele fremde Tokens geschickt, heisst es 429 (nicht gezählt).
                val bis = bremse.tokenGesperrtBis(ip)
                if (bis != null) return@exception call.zuVieleVersuche(bis)
                bremse.tokenUnbekannt(ip, sha256Hex(bearer))
            }
            call.respond(HttpStatusCode.Unauthorized, Fehler("Anmeldung abgelaufen"))
        }
        exception<ZuVieleVersuche> { call, e -> call.zuVieleVersuche(e.bisMs) }
        // Beim Login heisst das falsche Zugangsdaten, nicht «Anmeldung abgelaufen».
        exception<AnmeldungAbgelehnt> { call, _ ->
            call.respond(HttpStatusCode.Unauthorized, Fehler("Benutzername oder Passwort falsch"))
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
        exception<ShelfmarkFehler> { call, e ->
            if (e.status == 404) call.respond(HttpStatusCode.NotFound, Fehler("Nicht gefunden"))
            else call.respond(HttpStatusCode.BadGateway, Fehler(QUELLEN_WEG))
        }
        exception<CsrfAbgelehnt> { call, _ ->
            call.respond(HttpStatusCode.Forbidden, Fehler("Anfrage abgelehnt"))
        }
        exception<UngueltigerPubPfad> { call, _ ->
            call.respond(HttpStatusCode.BadRequest, Fehler("Ungültiger Pfad"))
        }
        exception<PfadVerboten> { call, _ ->
            call.respond(HttpStatusCode.Forbidden, Fehler("Zugriff verweigert"))
        }
        // Verbindungsfehler zu ABS u. ä.: nicht als 500 mit Stacktrace nach aussen.
        exception<java.io.IOException> { call, _ ->
            // Unter eigenen Konten gibt es kein Audiobookshelf: neutraler Text, gleicher Code.
            val text = if (eigeneKonten != null) SERVER_WEG else "Audiobookshelf antwortet nicht"
            call.respond(HttpStatusCode.BadGateway, Fehler(text))
        }
    }

    routing {
        route("/api") {
            install(CsrfSchutz) { erlaubteOrigins = einst.webOrigins }
            webRouten(backend.konten, webSitzungen)
            get("/status") {
                call.respond(mapOf("app" to "liber", "version" to SERVER_VERSION))
            }
            post("/anmelden") {
                val a = call.receive<AnmeldeAnfrage>()
                // Falsche Zugangsdaten: AnmeldungAbgelehnt, 401 über StatusPages; Bremse: ZuVieleVersuche, 429.
                call.respond(backend.konten.anmelden(a.benutzer, a.passwort, call.herkunft()))
            }
            post("/abmelden") {
                // Bearer oder Web-Sitzung; unter ABS ohne Wirkung. Ohne Anmeldung ebenfalls 204.
                call.aufrufer(backend.konten)?.let { backend.konten.abmelden(it) }
                call.respond(HttpStatusCode.NoContent)
            }
            get("/bibliothek") {
                val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                val alle = backend.mitAnteilen(a, bib.buecher(a))
                val gefiltert = when (call.request.queryParameters["typ"]) {
                    "buecher" -> alle.filter { it.format != BuchFormat.HOERBUCH }
                    "hoerbuecher" -> alle.filter { it.format == BuchFormat.HOERBUCH }
                    else -> alle
                }
                call.respond(gefiltert)
            }
            get("/weiter") {
                val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                // Ein `alle` je Anfrage für die Anteile, wie bisher ein `/api/me`.
                val anteile = fortschritte.alle(a).associate { it.buchId to it.anteil }
                call.respond(fortschritte.weiter(a).map { it.zuKurz(anteile[it.id]) })
            }
            get("/verlauf") {
                val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                // Nur im Namen des Aufrufers: das Backend liefert genau den Fortschritt dieses Benutzers.
                call.respond(verlauf(bib.buecher(a), fortschritte.alle(a)))
            }
            get("/vorschlaege") {
                val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                val dienst = vorschlaege
                    ?: return@get call.respond(HttpStatusCode.ServiceUnavailable, Fehler(QUELLEN_WEG))
                val ich = a.ich()
                call.respond(dienst.fuer(ich.id, a))
            }
            route("/genres") {
                get {
                    val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                    if (anfragenDb == null) return@get call.genresWeg()
                    val ich = a.ich()
                    val wahl = vorschlaege?.genreWahl(ich.id, a) ?: return@get call.genresWeg()
                    call.respond(wahl)
                }
                put {
                    val a = call.aufrufer(backend.konten) ?: return@put call.nichtAngemeldet()
                    if (anfragenDb == null) return@put call.genresWeg()
                    val auswahl = call.receive<GenreAuswahl>()
                    val bekannt = GENRES.map { it.schluessel }.toSet()
                    if (auswahl.schluessel.size > MAX_LIEBLINGSGENRES || auswahl.schluessel.any { it !in bekannt }) {
                        return@put call.respond(HttpStatusCode.BadRequest, Fehler("Unbekanntes Genre oder mehr als $MAX_LIEBLINGSGENRES"))
                    }
                    val ich = a.ich()
                    if (vorschlaege?.genresSetzen(ich.id, a, auswahl.schluessel) != true) return@put call.genresWeg()
                    call.respond(HttpStatusCode.NoContent)
                }
            }
            get("/suche") {
                val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                val q = call.request.queryParameters["q"]?.trim().orEmpty()
                if (q.isEmpty()) return@get call.respond(HttpStatusCode.BadRequest, Fehler("Suchtext fehlt"))
                // Token zuerst bei ABS prüfen: sonst löste jeder beliebige Bearer-Wert eine Shelfmark-Suche aus.
                a.ich()
                val ergebnis = coroutineScope {
                    // Shelfmark parallel; fällt es aus, gibt es trotzdem die Bibliothekstreffer.
                    val quellen = async {
                        try {
                            shelfmark.suche(q)
                        } catch (e: ShelfmarkFehler) {
                            null
                        }
                    }
                    // Jedes Wort muss vorkommen, Reihenfolge egal (filtert das Backend).
                    val bibliothek = backend.mitAnteilen(a, bib.suchen(a, q))
                    val funde = quellen.await()
                    Suchergebnis(bibliothek, funde.orEmpty(), if (funde == null) QUELLEN_WEG else null)
                }
                call.respond(ergebnis)
            }
            get("/quelle/angebote") {
                val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                val quelleId = call.request.queryParameters["quelleId"]?.takeIf(::gueltigeQuelleId)
                    ?: return@get call.respond(HttpStatusCode.BadRequest, Fehler("Ungültige quelleId"))
                val art = artAus(call.request.queryParameters["art"])
                    ?: return@get call.respond(HttpStatusCode.BadRequest, Fehler("Unbekannte Art"))
                val ich = a.ich() // nur angemeldete ABS-Konten
                // «Falsches Buch»: gesperrte Releases sieht dieser Benutzer nicht mehr.
                val gesperrt = anfragenDb?.let { db -> withContext(Dispatchers.IO) { db.gesperrte(ich.id, quelleId) } }.orEmpty()
                call.respond(shelfmark.angebote(quelleId, art, gesperrt))
            }
            get("/quelle/cover/{coverId}") {
                val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                // Nur IDs aus der Suche; Pfade oder URLs nimmt Liber vom Client nie an.
                val coverId = call.parameters["coverId"]?.takeIf { COVER_ID.matches(it) }
                    ?: return@get call.respond(HttpStatusCode.BadRequest, Fehler("Ungültige Cover-ID"))
                if (shelfmark.coverPfad(coverId) == null) {
                    return@get call.respond(HttpStatusCode.NotFound, Fehler("Nicht gefunden"))
                }
                a.ich()
                shelfmark.cover(coverId) { antwort ->
                    call.response.header(HttpHeaders.CacheControl, "max-age=86400")
                    call.durchreichen(antwort, Durchreiche.BILD)
                }
            }
            route("/anfragen") {
                post {
                    val a = call.aufrufer(backend.konten) ?: return@post call.nichtAngemeldet()
                    val anfragen = anfragenDb ?: return@post call.anfragenWeg()
                    val anf = call.receive<AnfordernAnfrage>()
                    if (!gueltigeQuelleId(anf.quelleId)) {
                        return@post call.respond(HttpStatusCode.BadRequest, Fehler("Ungültige quelleId"))
                    }
                    val ich = a.ich()
                    val gesperrt = withContext(Dispatchers.IO) { anfragen.gesperrte(ich.id, anf.quelleId) }
                    val auswahl = try {
                        shelfmark.waehlen(anf.quelleId, anf.art, anf.angebotId, gesperrt)
                    } catch (e: KeinPassendesAngebot) {
                        // Nur Releases anderer Bücher (gleiche Wörter im Titel): der Nutzer wählt selbst.
                        return@post call.respond(HttpStatusCode.Conflict, Fehler(KEINE_PASSENDE_VERSION))
                    } catch (e: GesperrtesAngebot) {
                        // Veraltete Angebotsliste von vor «Falsches Buch».
                        return@post call.respond(HttpStatusCode.Conflict, Fehler(GESPERRTE_VERSION))
                    } ?: return@post call.respond(HttpStatusCode.NotFound, Fehler("Kein passendes Angebot gefunden"))
                    // Schon offen angefordert (Doppeltipp, Wiederholung nach Zeitüberschreitung): dieselbe Anfrage.
                    withContext(Dispatchers.IO) { anfragen.offeneMitAufgabe(ich.id, auswahl.aufgabeId) }
                        ?.let { return@post call.respond(it) }
                    if (anf.warnungOk && !anf.trotzdem) {
                        // Schon in der eigenen ABS-Bibliothek? Dann nur bestellen, wenn der Client es ausdrücklich will.
                        val titel = auswahl.buch?.title ?: auswahl.angebot.titel
                        val vorhanden = try {
                            schonVorhanden(titel, auswahl.buch?.authors.orEmpty(), backend.mitAnteilen(a, bib.buecher(a)))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null // ABS-Ausfall darf das Anfordern nicht blockieren
                        }
                        if (vorhanden != null) {
                            return@post call.respond(HttpStatusCode.Conflict, Fehler("Schon in deiner Bibliothek", vorhanden.id))
                        }
                    }
                    val b = shelfmark.bestellen(auswahl)
                    val anfrage = withContext(Dispatchers.IO) {
                        anfragen.anlegenFallsNeu(ich.id, anf.quelleId, b.titel, b.autoren, anf.art, b.aufgabeId)
                    }
                    call.respond(anfrage)
                }
                get {
                    val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                    val anfragen = anfragenDb ?: return@get call.anfragenWeg()
                    val ich = a.ich()
                    abgleich?.zuordnenFuer(ich.id, a)
                    call.respond(withContext(Dispatchers.IO) { anfragen.fuerBenutzer(ich.id) })
                }
                post("/{id}/nochmals") {
                    val a = call.aufrufer(backend.konten) ?: return@post call.nichtAngemeldet()
                    val anfragen = anfragenDb ?: return@post call.anfragenWeg()
                    val id = call.parameters["id"]?.toLongOrNull()
                        ?: return@post call.respond(HttpStatusCode.BadRequest, Fehler("Ungültige Anfrage-ID"))
                    val ich = a.ich()
                    // Nur eigene Anfragen; fremde sehen aus wie nicht vorhandene.
                    val zeile = withContext(Dispatchers.IO) { anfragen.eigeneZeile(ich.id, id) }
                        ?: return@post call.respond(HttpStatusCode.NotFound, Fehler("Nicht gefunden"))
                    val aufgabe = zeile.shelfmarkId
                    if (!zeile.anfrage.nochmalsMoeglich || aufgabe == null) {
                        return@post call.respond(HttpStatusCode.Conflict, Fehler(NICHT_WIEDERHOLBAR))
                    }
                    try {
                        shelfmark.nochmals(aufgabe)
                    } catch (e: ShelfmarkFehler) {
                        // Shelfmark lehnt ab (nicht wiederholbar, nicht mehr vorhanden): kein Ausfall, sondern ein Zustand.
                        if (e.status !in setOf(403, 404, 409)) throw e
                        return@post call.respond(HttpStatusCode.Conflict, Fehler(NICHT_WIEDERHOLBAR))
                    }
                    val neu = withContext(Dispatchers.IO) {
                        anfragen.aktualisieren(id, AnfrageStand.WARTET, null, null, null)
                        anfragen.eigene(ich.id, id)
                    } ?: return@post call.respond(HttpStatusCode.NotFound, Fehler("Nicht gefunden"))
                    call.respond(neu)
                }
            }
            route("/buch/{id}") {
                install(BuchIdPruefen)
                get {
                    val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                    val id = call.parameters["id"]!!
                    val buch = bib.buch(a, id)
                    val anteil = fortschritte.anteilFuerDetail(a, id)
                    call.respond(
                        BuchDetail(
                            kurz = buch.zuKurz(anteil),
                            beschreibung = buch.beschreibung,
                            seiten = null,
                            // Anders als in der Kurzform für alle Formate.
                            dauerSekunden = buch.dauer?.takeIf { it > 0 },
                            dateiGroesse = buch.groesse,
                            ausAnfrage = ausAnfrage(a, anfragenDb, id),
                        ),
                    )
                }
                // Prüfmodus: auch das endgültige Löschen (samt Dateien) sperren, vor jedem ABS-Aufruf.
                delete {
                    if (einst.verwaltungNurLesen) return@delete call.respond(HttpStatusCode.ServiceUnavailable, Fehler(NUR_LESEN))
                    val a = call.aufrufer(backend.konten) ?: return@delete call.nichtAngemeldet()
                    val id = call.parameters["id"]!!
                    val ich = a.ich()
                    if (!bib.loeschen(a, id)) return@delete call.keinLoeschrecht()
                    nachAbsLoeschung("Löschen", inAbs = !backend.konten.eigeneTokens) {
                        withContext(Dispatchers.IO) { anfragenDb?.buchGeloescht(ich.id, id, GELOESCHT_MELDUNG) }
                        vorschlaege?.veraltet(ich.id)
                    }
                    call.respond(HttpStatusCode.NoContent)
                }
                post("/falsch") {
                    if (einst.verwaltungNurLesen) return@post call.respond(HttpStatusCode.ServiceUnavailable, Fehler(NUR_LESEN))
                    val a = call.aufrufer(backend.konten) ?: return@post call.nichtAngemeldet()
                    val anfragen = anfragenDb ?: return@post call.anfragenWeg()
                    val id = call.parameters["id"]!!
                    val ich = a.ich()
                    // Nur eigene Anfragen: ohne sie gibt es kein geladenes Release, das sich sperren liesse.
                    val zeile = withContext(Dispatchers.IO) { anfragen.mitBuch(ich.id, id) }
                        ?: return@post call.respond(HttpStatusCode.NotFound, Fehler(NICHT_UEBER_LIBER))
                    if (!bib.loeschen(a, id)) return@post call.keinLoeschrecht()
                    val quelleId = zeile.anfrage.quelleId
                    nachAbsLoeschung("Falsches Buch", inAbs = !backend.konten.eigeneTokens) {
                        withContext(Dispatchers.IO) {
                            zeile.shelfmarkId?.let { anfragen.sperren(ich.id, quelleId, it) }
                            anfragen.buchGeloescht(ich.id, id, FALSCHE_VERSION_MELDUNG)
                        }
                        vorschlaege?.veraltet(ich.id)
                    }
                    call.respond(FalscheVersion(quelleId, zeile.anfrage.art, zeile.anfrage.titel, zeile.anfrage.autoren))
                }
                get("/cover") {
                    val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                    bib.coverAusliefern(a, call.parameters["id"]!!, call)
                }
                get("/datei") {
                    val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                    bib.dateiAusliefern(a, call.parameters["id"]!!, call)
                }
                get("/pub/{pfad...}") {
                    // Zweite, strengere CSP für alles aus Büchern, auch für Fehlerantworten.
                    call.response.header("Content-Security-Policy", PUB_CSP)
                    val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                    val id = call.parameters["id"]!!
                    val segmente = pubSegmente(call.request.path(), id)
                    val proxy = pubProxy ?: return@get call.respond(HttpStatusCode.ServiceUnavailable, Fehler(EPUB_WEG))
                    // Nur EPUB; PDF und Comics haben im Web eigene Wege.
                    val pfad = proxy.pubPfad(a.schluessel, id, einst.medienDir) { bib.dateipfad(a, id) }
                        ?: return@get call.respond(HttpStatusCode.NotFound, Fehler("Nicht gefunden"))
                    proxy.ausliefern(call, pfad, segmente)
                }
                get("/comic") {
                    val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                    val id = call.parameters["id"]!!
                    call.respond(comics.inhalt(id, bib.dateipfad(a, id)))
                }
                get("/comic/seite/{n}") {
                    val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                    val id = call.parameters["id"]!!
                    val groesse = when (call.request.queryParameters["groesse"]) {
                        null, "gross" -> Groesse.GROSS
                        "klein" -> Groesse.KLEIN
                        else -> return@get call.respond(HttpStatusCode.BadRequest, Fehler("Unbekannte Grösse"))
                    }
                    val n = call.parameters["n"]!!.toIntOrNull() ?: throw SeiteNichtGefunden(-1)
                    val datei = comics.seite(id, bib.dateipfad(a, id), n, groesse)
                    val bytes = withContext(Dispatchers.IO) { Files.readAllBytes(datei) }
                    call.response.header(HttpHeaders.CacheControl, "max-age=31536000, immutable")
                    call.respondBytes(bytes, ContentType.Image.JPEG)
                }
                get("/hoerbuch") {
                    val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                    call.respond(bib.hoerbuch(a, call.parameters["id"]!!))
                }
                get("/spur/{index}") {
                    val index = call.parameters["index"]?.toIntOrNull()?.takeIf { it >= 0 }
                        ?: return@get call.respond(HttpStatusCode.BadRequest, Fehler("Ungültiger Spur-Index"))
                    val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                    bib.spurAusliefern(a, call.parameters["id"]!!, index, call)
                }
                get("/fortschritt") {
                    val a = call.aufrufer(backend.konten) ?: return@get call.nichtAngemeldet()
                    val f = fortschritte.von(a, call.parameters["id"]!!)
                    if (f == null) call.respond(HttpStatusCode.NoContent) else call.respond(f)
                }
                put("/fortschritt") {
                    val a = call.aufrufer(backend.konten) ?: return@put call.nichtAngemeldet()
                    val f = call.receive<FortschrittSetzen>()
                    fortschritte.setzen(a, call.parameters["id"]!!, f)
                    call.respond(HttpStatusCode.NoContent)
                }
            }
            kontoRouten(eigeneKonten, webSitzungen)
            if (eigeneVerwaltung != null) {
                eigeneVerwaltungRouten(eigeneVerwaltung, einst, anfragenDb, vorschlaege)
            } else if (abs != null && verwaltung != null && rechte != null) {
                verwaltungRouten(bib, backend.konten, verwaltung, rechte, einst, anfragenDb, vorschlaege, trefferRegister, coverVorschau, coverUploads, schatten)
            } else {
                route("/verwaltung/{...}") {
                    handle { call.respond(HttpStatusCode.ServiceUnavailable, Fehler(VERWALTUNG_WEG)) }
                }
            }
            // Letzte Route: Unbekanntes unter /api bleibt JSON-404 und fällt nie auf die Web-Oberfläche (index.html).
            route("{...}") {
                handle { call.respond(HttpStatusCode.NotFound, Fehler("Nicht gefunden")) }
            }
        }
        einst.webDir?.let { webAuslieferung(it) }
    }
}

private val log = LoggerFactory.getLogger("app.liber.server.Routen")

/**
 * Liber-Teil nach einer schon erfolgten Löschung: Das Buch ist dann weg, also darf ein Fehler hier
 * (z. B. SQLite) die Antwort nicht kippen – sonst hielte die App das Löschen für gescheitert. Nur loggen.
 * [inAbs] false (eigene Bibliothek unter `nativ`+`eigen`): neutraler Logtext ohne ABS.
 */
internal suspend fun nachAbsLoeschung(was: String, inAbs: Boolean = true, block: suspend () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (inAbs) {
            log.warn("{}: Buch in ABS gelöscht, Liber-Daten nicht nachgeführt: {}", was, e.toString())
        } else {
            log.warn("{}: Buch entfernt, Liber-Daten nicht nachgeführt: {}", was, e.toString())
        }
    }
}

/** Kurzformen mit dem Anteil je Buch; ein `fortschritte.alle` (bei ABS ein `/api/me`), nichts bei leerer Liste. */
private suspend fun Backend.mitAnteilen(a: Aufrufer, buecher: List<Buch>): List<BuchKurz> {
    if (buecher.isEmpty()) return emptyList()
    val anteile = fortschritte.alle(a).associate { it.buchId to it.anteil }
    return buecher.map { it.zuKurz(anteile[it.id]) }
}

/**
 * true, wenn eine Anfrage des Kontos auf [id] zeigt; Ausfälle (DB, `/api/me`) kosten nur den Menüpunkt.
 * Anmeldefehler eigener Konten (401, 429) gehen weiter; unter ABS wirft `ich()` sie nie.
 */
internal suspend fun ausAnfrage(a: Aufrufer, anfragenDb: AnfrageDb?, id: String): Boolean {
    val db = anfragenDb ?: return false
    return try {
        val ich = a.ich()
        withContext(Dispatchers.IO) { db.mitBuch(ich.id, id) } != null
    } catch (e: CancellationException) {
        throw e
    } catch (e: NichtAngemeldet) {
        throw e
    } catch (e: ZuVieleVersuche) {
        throw e
    } catch (e: Exception) {
        false
    }
}

private fun artAus(text: String?): Art? = Art.entries.firstOrNull { it.name.equals(text, ignoreCase = true) }

/** ABS-Token: zuerst `Authorization: Bearer` (App), sonst die Web-Sitzung im Cookie (nie bei Token-Verweis). */
internal suspend fun ApplicationCall.token(): String? =
    request.bearerToken() ?: webToken()

/**
 * Aufrufer zum Token der Anfrage; `ich()` lädt [konten] erst bei Bedarf. null = nicht angemeldet.
 * Ein Bearer geht vor; sonst gilt die Web-Sitzung im Cookie ([sitzungsAufrufer]: Verweis oder ABS-Token).
 *
 * Mit [ANMELDEBREMSE] (nur `nativ`+`eigen`) wird ein Bearer zuerst nachgeschlagen; erst wenn er unbekannt ist und
 * die IP schon zu viele fremde Tokens geschickt hat, heisst es [ZuVieleVersuche] statt [NichtAngemeldet]. Ein
 * gültiger Token wird so nie gebremst. Gezählt wird der unbekannte Token in StatusPages.
 */
internal suspend fun ApplicationCall.aufrufer(konten: Konten): Aufrufer? {
    val bremse = application.attributes.getOrNull(ANMELDEBREMSE)
    val bearer = request.bearerToken()
    if (bearer == null) return sitzungsAufrufer(konten)
    if (bremse == null) return Aufrufer(bearer, konten::ich)
    val ip = clientIp()
    return Aufrufer(bearer) { t ->
        try {
            konten.ich(t)
        } catch (e: NichtAngemeldet) {
            throw bremse.tokenGesperrtBis(ip)?.let(::ZuVieleVersuche) ?: e
        }
    }
}

/** Herkunft einer Anmeldung: IP für die Bremse und Gerätename aus dem `User-Agent` (Entscheid 4). */
internal fun ApplicationCall.herkunft(): Herkunft =
    Herkunft(clientIp(), geraetName(request.headers[HttpHeaders.UserAgent]))

private const val NICHT_UEBER_LIBER = "Nicht über Liber angefordert"
private const val NICHT_WIEDERHOLBAR = "Dieser Download lässt sich nicht wiederholen"
private const val GESPERRTE_VERSION = "Diese Version hast du als falsch markiert"

private const val KEINE_PASSENDE_VERSION = "Keine passende Version gefunden – bitte «Andere Version» wählen"

private suspend fun ApplicationCall.anfragenWeg() =
    respond(HttpStatusCode.ServiceUnavailable, Fehler(ANFRAGEN_WEG))

private suspend fun ApplicationCall.keinLoeschrecht() =
    respond(HttpStatusCode.Forbidden, Fehler("Keine Berechtigung zum Löschen"))

private suspend fun ApplicationCall.genresWeg() =
    respond(HttpStatusCode.ServiceUnavailable, Fehler(GENRES_WEG))

/** 429 mit `Retry-After`: Sekunden bis [bisMs], aufgerundet, nach derselben Uhr wie die Bremse. */
private suspend fun ApplicationCall.zuVieleVersuche(bisMs: Long) {
    val jetzt = application.attributes.getOrNull(ANMELDEBREMSE)?.jetzt() ?: System.currentTimeMillis()
    val sekunden = maxOf(1L, (bisMs - jetzt + 999) / 1000)
    response.header(HttpHeaders.RetryAfter, sekunden.toString())
    respond(HttpStatusCode.TooManyRequests, Fehler(ZU_VIELE_VERSUCHE))
}

internal suspend fun ApplicationCall.nichtAngemeldet() =
    respond(HttpStatusCode.Unauthorized, Fehler("Anmeldung fehlt"))
