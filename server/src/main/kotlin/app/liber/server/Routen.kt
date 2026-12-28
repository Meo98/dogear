package app.liber.server

import app.liber.server.abs.AbsClient
import app.liber.server.abs.AbsFehler
import app.liber.server.abs.AbsIch
import app.liber.server.anfrage.Abgleich
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.anfrage.FALSCHE_VERSION_MELDUNG
import app.liber.server.anfrage.GELOESCHT_MELDUNG
import app.liber.server.anfrage.normalisiert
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
import app.liber.server.verwaltung.TrefferRegister
import app.liber.server.verwaltung.VERWALTUNG_WEG
import app.liber.server.verwaltung.verwaltungRouten
import app.liber.server.web.CsrfAbgelehnt
import app.liber.server.web.CsrfSchutz
import app.liber.server.web.WEB_SITZUNGEN
import app.liber.server.web.WebSitzungen
import app.liber.server.web.bearerToken
import app.liber.server.web.sicherheitsHeader
import app.liber.server.web.webAuslieferung
import app.liber.server.web.webRouten
import app.liber.server.web.webToken
import app.liber.shared.GenreAuswahl
import app.liber.shared.AnfordernAnfrage
import app.liber.shared.AnfrageStand
import app.liber.shared.Art
import app.liber.shared.Suchergebnis
import app.liber.shared.AnmeldeAnfrage
import app.liber.shared.BuchFormat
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
import app.liber.server.lesen.buchPfad
import app.liber.server.comic.UngueltigesArchiv
import app.liber.shared.FalscheVersion
import app.liber.shared.Fehler
import app.liber.shared.FortschrittSetzen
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
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.utils.io.copyTo
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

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

/** Version aus dem Gradle-Projekt (Ressource aus `versionsRessource` in server/build.gradle.kts). */
internal val SERVER_VERSION: String =
    Einstellungen::class.java.getResource("version.txt")?.readText()?.trim() ?: "unbekannt"

private const val QUELLEN_WEG = "Quellen gerade nicht erreichbar"
private const val ANFRAGEN_WEG = "Anfragen gerade nicht verfügbar"
private const val GENRES_WEG = "Genres gerade nicht verfügbar"
private const val MAX_LIEBLINGSGENRES = 8

/** ABS-Benutzer je Token, kurz gecacht (ein `/api/me` statt eines pro Aufruf). */
private class IchCache(private val abs: AbsClient, private val dauerMs: Long = 5 * 60_000) {
    private val eintraege = ConcurrentHashMap<String, Pair<AbsIch, Long>>()

    suspend fun von(token: String): AbsIch {
        val jetzt = System.currentTimeMillis()
        eintraege[token]?.let { (ich, bis) -> if (bis > jetzt) return ich }
        val ich = abs.ich(token)
        if (eintraege.size > 1000) eintraege.entries.removeIf { it.value.second <= jetzt }
        eintraege[token] = ich to (jetzt + dauerMs)
        return ich
    }
}

/** Hängt alle API-Routen an; ABS bleibt Quelle der Wahrheit. */
fun Application.liber(
    abs: AbsClient,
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
) {
    val comics = ComicDienst(einst.cacheDir)
    val ichCache = IchCache(abs)
    /** Metadaten-Treffer der Verwaltung (Ruling 7): einmal je Server, nur im Speicher. */
    val trefferRegister = TrefferRegister()
    webSitzungen?.let { attributes.put(WEB_SITZUNGEN, it) }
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
            call.respond(HttpStatusCode.BadGateway, Fehler("Audiobookshelf antwortet nicht"))
        }
    }

    routing {
        route("/api") {
            install(CsrfSchutz) { erlaubteOrigins = einst.webOrigins }
            webRouten(abs, webSitzungen)
            get("/status") {
                call.respond(mapOf("app" to "liber", "version" to SERVER_VERSION))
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
            get("/verlauf") {
                val token = call.token() ?: return@get call.nichtAngemeldet()
                // Nur mit dem eigenen Token: ABS liefert genau den Fortschritt dieses Benutzers.
                call.respond(verlauf(abs.itemsRoh(token), abs.meFortschritt(token)))
            }
            get("/vorschlaege") {
                val token = call.token() ?: return@get call.nichtAngemeldet()
                val dienst = vorschlaege
                    ?: return@get call.respond(HttpStatusCode.ServiceUnavailable, Fehler(QUELLEN_WEG))
                val ich = ichCache.von(token)
                call.respond(dienst.fuer(ich.id, token))
            }
            route("/genres") {
                get {
                    val token = call.token() ?: return@get call.nichtAngemeldet()
                    if (anfragenDb == null) return@get call.genresWeg()
                    val ich = ichCache.von(token)
                    val wahl = vorschlaege?.genreWahl(ich.id, token) ?: return@get call.genresWeg()
                    call.respond(wahl)
                }
                put {
                    val token = call.token() ?: return@put call.nichtAngemeldet()
                    if (anfragenDb == null) return@put call.genresWeg()
                    val auswahl = call.receive<GenreAuswahl>()
                    val bekannt = GENRES.map { it.schluessel }.toSet()
                    if (auswahl.schluessel.size > MAX_LIEBLINGSGENRES || auswahl.schluessel.any { it !in bekannt }) {
                        return@put call.respond(HttpStatusCode.BadRequest, Fehler("Unbekanntes Genre oder mehr als $MAX_LIEBLINGSGENRES"))
                    }
                    val ich = ichCache.von(token)
                    if (vorschlaege?.genresSetzen(ich.id, token, auswahl.schluessel) != true) return@put call.genresWeg()
                    call.respond(HttpStatusCode.NoContent)
                }
            }
            get("/suche") {
                val token = call.token() ?: return@get call.nichtAngemeldet()
                val q = call.request.queryParameters["q"]?.trim().orEmpty()
                if (q.isEmpty()) return@get call.respond(HttpStatusCode.BadRequest, Fehler("Suchtext fehlt"))
                // Token zuerst bei ABS prüfen: sonst löste jeder beliebige Bearer-Wert eine Shelfmark-Suche aus.
                ichCache.von(token)
                val ergebnis = coroutineScope {
                    // Shelfmark parallel; fällt es aus, gibt es trotzdem die Bibliothekstreffer.
                    val quellen = async {
                        try {
                            shelfmark.suche(q)
                        } catch (e: ShelfmarkFehler) {
                            null
                        }
                    }
                    // Jedes Wort muss vorkommen, Reihenfolge egal («kafka process» findet «Der Process»).
                    val woerter = normalisiert(q).split(' ').filter { it.isNotEmpty() }
                    val bibliothek = if (woerter.isEmpty()) emptyList() else abs.buecher(token).filter { b ->
                        val text = normalisiert(listOfNotNull(b.titel, b.autor, b.reihe).joinToString(" "))
                        woerter.all { text.contains(it) }
                    }
                    val funde = quellen.await()
                    Suchergebnis(bibliothek, funde.orEmpty(), if (funde == null) QUELLEN_WEG else null)
                }
                call.respond(ergebnis)
            }
            get("/quelle/angebote") {
                val token = call.token() ?: return@get call.nichtAngemeldet()
                val quelleId = call.request.queryParameters["quelleId"]?.takeIf(::gueltigeQuelleId)
                    ?: return@get call.respond(HttpStatusCode.BadRequest, Fehler("Ungültige quelleId"))
                val art = artAus(call.request.queryParameters["art"])
                    ?: return@get call.respond(HttpStatusCode.BadRequest, Fehler("Unbekannte Art"))
                val ich = ichCache.von(token) // nur angemeldete ABS-Konten
                // «Falsches Buch»: gesperrte Releases sieht dieser Benutzer nicht mehr.
                val gesperrt = anfragenDb?.let { db -> withContext(Dispatchers.IO) { db.gesperrte(ich.id, quelleId) } }.orEmpty()
                call.respond(shelfmark.angebote(quelleId, art, gesperrt))
            }
            get("/quelle/cover/{coverId}") {
                val token = call.token() ?: return@get call.nichtAngemeldet()
                // Nur IDs aus der Suche; Pfade oder URLs nimmt Liber vom Client nie an.
                val coverId = call.parameters["coverId"]?.takeIf { COVER_ID.matches(it) }
                    ?: return@get call.respond(HttpStatusCode.BadRequest, Fehler("Ungültige Cover-ID"))
                if (shelfmark.coverPfad(coverId) == null) {
                    return@get call.respond(HttpStatusCode.NotFound, Fehler("Nicht gefunden"))
                }
                ichCache.von(token)
                shelfmark.cover(coverId) { antwort ->
                    call.response.header(HttpHeaders.CacheControl, "max-age=86400")
                    call.durchreichen(antwort, Durchreiche.BILD)
                }
            }
            route("/anfragen") {
                post {
                    val token = call.token() ?: return@post call.nichtAngemeldet()
                    val anfragen = anfragenDb ?: return@post call.anfragenWeg()
                    val a = call.receive<AnfordernAnfrage>()
                    if (!gueltigeQuelleId(a.quelleId)) {
                        return@post call.respond(HttpStatusCode.BadRequest, Fehler("Ungültige quelleId"))
                    }
                    val ich = ichCache.von(token)
                    val gesperrt = withContext(Dispatchers.IO) { anfragen.gesperrte(ich.id, a.quelleId) }
                    val auswahl = try {
                        shelfmark.waehlen(a.quelleId, a.art, a.angebotId, gesperrt)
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
                    if (a.warnungOk && !a.trotzdem) {
                        // Schon in der eigenen ABS-Bibliothek? Dann nur bestellen, wenn der Client es ausdrücklich will.
                        val titel = auswahl.buch?.title ?: auswahl.angebot.titel
                        val vorhanden = try {
                            schonVorhanden(titel, auswahl.buch?.authors.orEmpty(), abs.buecher(token))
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
                        anfragen.anlegenFallsNeu(ich.id, a.quelleId, b.titel, b.autoren, a.art, b.aufgabeId)
                    }
                    call.respond(anfrage)
                }
                get {
                    val token = call.token() ?: return@get call.nichtAngemeldet()
                    val anfragen = anfragenDb ?: return@get call.anfragenWeg()
                    val ich = ichCache.von(token)
                    abgleich?.zuordnenFuer(ich.id, token)
                    call.respond(withContext(Dispatchers.IO) { anfragen.fuerBenutzer(ich.id) })
                }
                post("/{id}/nochmals") {
                    val token = call.token() ?: return@post call.nichtAngemeldet()
                    val anfragen = anfragenDb ?: return@post call.anfragenWeg()
                    val id = call.parameters["id"]?.toLongOrNull()
                        ?: return@post call.respond(HttpStatusCode.BadRequest, Fehler("Ungültige Anfrage-ID"))
                    val ich = ichCache.von(token)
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
                    val token = call.token() ?: return@get call.nichtAngemeldet()
                    val id = call.parameters["id"]!!
                    val buch = abs.buch(token, id)
                    call.respond(buch.copy(ausAnfrage = ausAnfrage(ichCache, anfragenDb, token, id)))
                }
                // Prüfmodus: auch das endgültige Löschen (samt Dateien) sperren, vor jedem ABS-Aufruf.
                delete {
                    if (einst.verwaltungNurLesen) return@delete call.respond(HttpStatusCode.ServiceUnavailable, Fehler(NUR_LESEN))
                    val token = call.token() ?: return@delete call.nichtAngemeldet()
                    val id = call.parameters["id"]!!
                    val ich = ichCache.von(token)
                    if (!inAbsGeloescht(abs, token, id)) return@delete call.keinLoeschrecht()
                    nachAbsLoeschung("Löschen") {
                        withContext(Dispatchers.IO) { anfragenDb?.buchGeloescht(ich.id, id, GELOESCHT_MELDUNG) }
                        vorschlaege?.veraltet(ich.id)
                    }
                    call.respond(HttpStatusCode.NoContent)
                }
                post("/falsch") {
                    if (einst.verwaltungNurLesen) return@post call.respond(HttpStatusCode.ServiceUnavailable, Fehler(NUR_LESEN))
                    val token = call.token() ?: return@post call.nichtAngemeldet()
                    val anfragen = anfragenDb ?: return@post call.anfragenWeg()
                    val id = call.parameters["id"]!!
                    val ich = ichCache.von(token)
                    // Nur eigene Anfragen: ohne sie gibt es kein geladenes Release, das sich sperren liesse.
                    val zeile = withContext(Dispatchers.IO) { anfragen.mitBuch(ich.id, id) }
                        ?: return@post call.respond(HttpStatusCode.NotFound, Fehler(NICHT_UEBER_LIBER))
                    if (!inAbsGeloescht(abs, token, id)) return@post call.keinLoeschrecht()
                    val quelleId = zeile.anfrage.quelleId
                    nachAbsLoeschung("Falsches Buch") {
                        withContext(Dispatchers.IO) {
                            zeile.shelfmarkId?.let { anfragen.sperren(ich.id, quelleId, it) }
                            anfragen.buchGeloescht(ich.id, id, FALSCHE_VERSION_MELDUNG)
                        }
                        vorschlaege?.veraltet(ich.id)
                    }
                    call.respond(FalscheVersion(quelleId, zeile.anfrage.art, zeile.anfrage.titel, zeile.anfrage.autoren))
                }
                get("/cover") {
                    val token = call.token() ?: return@get call.nichtAngemeldet()
                    abs.cover(token, call.parameters["id"]!!) { antwort ->
                        call.response.header(HttpHeaders.CacheControl, "max-age=86400")
                        call.durchreichen(antwort, Durchreiche.BILD)
                    }
                }
                get("/datei") {
                    val token = call.token() ?: return@get call.nichtAngemeldet()
                    val range = call.request.header(HttpHeaders.Range)
                    abs.ebook(token, call.parameters["id"]!!, range) { antwort ->
                        call.durchreichen(antwort, Durchreiche.BUCH)
                    }
                }
                get("/pub/{pfad...}") {
                    // Zweite, strengere CSP für alles aus Büchern, auch für Fehlerantworten.
                    call.response.header("Content-Security-Policy", PUB_CSP)
                    val token = call.token() ?: return@get call.nichtAngemeldet()
                    val id = call.parameters["id"]!!
                    val segmente = pubSegmente(call.request.path(), id)
                    val proxy = pubProxy ?: return@get call.respond(HttpStatusCode.ServiceUnavailable, Fehler(EPUB_WEG))
                    // Nur EPUB; PDF und Comics haben im Web eigene Wege.
                    val pfad = proxy.pubPfad(token, id, einst.medienDir) { buchPfad(abs, einst, token, id) }
                        ?: return@get call.respond(HttpStatusCode.NotFound, Fehler("Nicht gefunden"))
                    proxy.ausliefern(call, pfad, segmente)
                }
                get("/comic") {
                    val token = call.token() ?: return@get call.nichtAngemeldet()
                    val id = call.parameters["id"]!!
                    call.respond(comics.inhalt(id, buchPfad(abs, einst, token, id)))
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
                    val datei = comics.seite(id, buchPfad(abs, einst, token, id), n, groesse)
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
                        call.durchreichen(antwort, Durchreiche.AUDIO)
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
            if (verwaltung != null && rechte != null) {
                verwaltungRouten(abs, verwaltung, rechte, einst, anfragenDb, vorschlaege, trefferRegister, coverVorschau, coverUploads)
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
 * Liber-Teil nach einer schon erfolgten ABS-Löschung: Das Buch ist dann weg, also darf ein Fehler hier
 * (z. B. SQLite) die Antwort nicht kippen – sonst hielte die App das Löschen für gescheitert. Nur loggen.
 */
internal suspend fun nachAbsLoeschung(was: String, block: suspend () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.warn("{}: Buch in ABS gelöscht, Liber-Daten nicht nachgeführt: {}", was, e.toString())
    }
}

/** Löscht das Buch in ABS (hart, mit Dateien); false = ABS verweigert es diesem Konto (403). */
private suspend fun inAbsGeloescht(abs: AbsClient, token: String, id: String): Boolean =
    try {
        abs.loeschen(token, id)
        true
    } catch (e: AbsFehler) {
        if (e.status != 403) throw e
        false
    }

/** true, wenn eine Anfrage des Kontos auf [id] zeigt; Ausfälle (DB, `/api/me`) kosten nur den Menüpunkt. */
private suspend fun ausAnfrage(ichCache: IchCache, anfragenDb: AnfrageDb?, token: String, id: String): Boolean {
    val db = anfragenDb ?: return false
    return try {
        val ich = ichCache.von(token)
        withContext(Dispatchers.IO) { db.mitBuch(ich.id, id) } != null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }
}

private fun artAus(text: String?): Art? = Art.entries.firstOrNull { it.name.equals(text, ignoreCase = true) }

/** ABS-Token: zuerst `Authorization: Bearer` (App), sonst die Web-Sitzung im Cookie. */
internal suspend fun ApplicationCall.token(): String? =
    request.bearerToken() ?: webToken()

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

internal suspend fun ApplicationCall.nichtAngemeldet() =
    respond(HttpStatusCode.Unauthorized, Fehler("Anmeldung fehlt"))

/**
 * CSP für durchgereichte Dateien: öffnet jemand eine davon direkt im Browser, läuft sie ohne Skripte in
 * einem eigenen, undurchsichtigen Ursprung. Bilder, Audio und PDF.js (lädt per fetch) stört das nicht.
 */
internal const val DATEI_CSP = "sandbox; script-src 'none'; object-src 'none'"

/**
 * Welche Inhaltstypen eine durchgereichte Antwort tragen darf. Wegen `script-src 'self'` darf vom eigenen
 * Ursprung nichts als Skript, HTML oder SVG kommen, was ABS bzw. Shelfmark als Typ angibt.
 */
internal enum class Durchreiche(val erlaubt: (ContentType) -> Boolean) {
    /** Rasterbilder (kein SVG). */
    BILD({ it.contentType == "image" && it.contentSubtype != "svg+xml" }),

    /** Buchformate; heruntergeladen (attachment), nur PDF bleibt inline. */
    BUCH({
        it.contentType == "application" &&
            (it.contentSubtype in setOf("epub+zip", "pdf", "octet-stream") || it.contentSubtype.startsWith("vnd.comicbook"))
    }),
    AUDIO({ it.contentType == "audio" }),
}

/**
 * Streamt den ABS-Body samt Status und Datei-Headern weiter, ohne ihn im Speicher zu halten. Der Typ kommt
 * nur durch, wenn [art] ihn erlaubt, sonst `application/octet-stream`.
 */
private suspend fun ApplicationCall.durchreichen(antwort: HttpResponse, art: Durchreiche) {
    for (name in listOf(HttpHeaders.ContentRange, HttpHeaders.AcceptRanges)) {
        antwort.headers[name]?.let { response.header(name, it) }
    }
    val gemeldet = antwort.headers[HttpHeaders.ContentType]
        ?.let { runCatching { ContentType.parse(it.lowercase()).withoutParameters() }.getOrNull() }
    val typ = gemeldet?.takeIf(art.erlaubt) ?: ContentType.Application.OctetStream
    response.header("Content-Security-Policy", DATEI_CSP)
    if (art == Durchreiche.BUCH && !typ.match(ContentType.Application.Pdf)) {
        response.header(HttpHeaders.ContentDisposition, "attachment")
    }
    val laenge = antwort.headers[HttpHeaders.ContentLength]?.toLongOrNull()
    respondBytesWriter(contentType = typ, status = antwort.status, contentLength = laenge) {
        antwort.bodyAsChannel().copyTo(this)
    }
}
