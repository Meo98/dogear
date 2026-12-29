package app.liber.server.verwaltung.eigen

import app.liber.server.BuchIdPruefen
import app.liber.server.Einstellungen
import app.liber.server.anfrage.GELOESCHT_MELDUNG
import app.liber.server.backend.NichtGefunden
import app.liber.server.nachAbsLoeschung
import app.liber.shared.EntfernGrund
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.aufrufer
import app.liber.server.backend.Bibliothek
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.konten.EigeneKonten
import app.liber.server.konten.LETZTER_ADMIN
import app.liber.server.konten.LetzterAdmin
import app.liber.server.konten.NAME_VERGEBEN
import app.liber.server.konten.NameVergeben
import app.liber.server.konten.Rechte
import app.liber.server.konten.rechte
import app.liber.server.nichtAngemeldet
import app.liber.server.DATEI_CSP
import app.liber.server.verwaltung.COVER_NICHT_GELADEN
import app.liber.server.verwaltung.CoverUploads
import app.liber.server.verwaltung.CoverVorschau
import app.liber.server.verwaltung.INZWISCHEN_GEAENDERT
import app.liber.server.verwaltung.KEINE_VORSCHAU
import app.liber.server.verwaltung.MAX_COVER_BYTES
import app.liber.server.verwaltung.TREFFER_ABGELAUFEN
import app.liber.server.verwaltung.TrefferRegister
import app.liber.server.verwaltung.anbieter.ANBIETER_WEG
import app.liber.server.verwaltung.anbieter.AnbieterDienst
import app.liber.server.verwaltung.anbieter.AnbieterFehler
import app.liber.server.verwaltung.anbieter.AnbieterTreffer
import app.liber.server.verwaltung.KEINE_BERECHTIGUNG
import app.liber.server.verwaltung.NUR_LESEN
import app.liber.server.verwaltung.VERWALTUNG_WEG
import app.liber.server.verwaltung.coverEmpfangen
import app.liber.server.verwaltung.coverLaengeOk
import app.liber.server.verwaltung.dateinamenTitel
import app.liber.server.verwaltung.doppelteGruppen
import app.liber.server.verwaltung.fehlend
import app.liber.server.verwaltung.jsonLesen
import app.liber.server.verwaltung.metadatenPruefen
import app.liber.server.verwaltung.zuEintrag
import app.liber.server.vorschlag.VorschlagDienst
import app.liber.shared.Faehigkeit
import app.liber.shared.Fehler
import app.liber.shared.KontoAendern
import app.liber.shared.KontoAnlegen
import app.liber.shared.METADATEN_ANBIETER
import app.liber.shared.MetadatenAendern
import app.liber.shared.PasswortSetzen
import app.liber.shared.Treffer
import app.liber.shared.TrefferFeld
import app.liber.shared.TrefferUebernehmen
import app.liber.shared.VerwaltungUebersicht
import app.liber.shared.VerwaltungsRechte
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

/** Wert aus `METADATEN_ANBIETER` → Name des eigenen Anbieters; `audible.de` bleibt für ABS, hier heisst er `audible`. */
private fun anbieterName(wert: String): String = if (wert == "audible.de") "audible" else wert

/**
 * Längste Wartezeit der Treffer-Routen auf Anbieter oder Cover: unter dem Lese-Zeitlimit der App (OkHttp, 10 s),
 * damit der Client eine Antwort bekommt statt eines eigenen Abbruchs. Das Zeitlimit je Abfrage (10 s) und das
 * Warten auf andere Abfragen desselben Anbieters zählen beide mit.
 */
private const val ANBIETER_WARTE_MS = 8_000L

/** Höchstlänge von Titel und Autor einer Treffersuche (wie unter ABS). */
private const val MAX_SUCHTEXT = 300

/** Höchstens so viele Treffer je Suche gehen an den Client (und ins Register). */
private const val MAX_TREFFER = 20

/** Höchstgrösse der Konto-Bodys (Name ≤ 64, Passwort ≤ 256 Zeichen und ein paar Schalter passen gut). */
private const val MAX_KONTO_BODY = 4L * 1024

/**
 * Die Verwaltung unter eigenen Konten (`nativ`+`eigen`, Entscheid 12); Main setzt alle Felder (Task 15b). Ohne
 * [verwaltung] antworten Eintrag entfernen, Ignorierliste, Metadaten und Cover 503, ohne [anbieter] die Treffersuche.
 */
class EigeneVerwaltung(
    val konten: EigeneKonten,
    val bibliothek: Bibliothek,
    /** Eintrag entfernen und Ignorierliste (Task 11), Metadaten und Cover (Task 12). */
    val verwaltung: NativeVerwaltung? = null,
    /** Grenzen der Cover-Uploads (gleichzeitig, Lesezeit); nur Tests ändern sie. */
    val coverUploads: CoverUploads = CoverUploads(),
    /** Eigene Metadaten-Anbieter (Task 14b); null = Treffersuche antwortet 503 [ANBIETER_WEG]. */
    val anbieter: AnbieterDienst? = null,
    /** Cover der Treffer (Vorschau und Übernahme), nur von den erlaubten Anbieter-Hosts. */
    val coverVorschau: CoverVorschau? = null,
    /** Gemerkte Treffer (Ruling 7): Clients kennen nur die ID, nie eine URL. */
    val treffer: TrefferRegister<AnbieterTreffer> = TrefferRegister(kappen = AnbieterTreffer::gekappt),
    /** Längste Wartezeit auf Anbieter und Cover je Anfrage; nur Tests ändern sie. */
    val anbieterWarteMs: Long = ANBIETER_WARTE_MS,
)

/**
 * Was die eigene Verwaltung zusätzlich kann (Entscheid 18); gleich für jedes Konto, `konten` zeigt die Oberfläche
 * nur Admins. Unter `abs` und `nativ`+`abs` bleibt [VerwaltungsRechte.faehigkeiten] leer.
 */
private val FAEHIGKEITEN = listOf(Faehigkeit.KONTO, Faehigkeit.KONTEN, Faehigkeit.IGNORIERLISTE, Faehigkeit.EIGENE_ANBIETER)

class EigenerVerwaltungKontextKonfiguration {
    /** Prüfmodus (`VERWALTUNG_NUR_LESEN=1`): nur GET und HEAD kommen durch. */
    var nurLesen: Boolean = false
}

private val LESENDE_METHODEN = setOf(HttpMethod.Get, HttpMethod.Head)

/**
 * Prüfmodus der eigenen Verwaltung: jede nicht lesende Methode bekommt sofort 503 [NUR_LESEN], vor Anmeldung,
 * Rechten und Datenbank. So kann keine ändernde Route den Prüfmodus vergessen. Ohne `RechteCache` und `AbsRechte`:
 * Rechte kommen hier aus dem Konto des Aufrufers.
 */
internal val EigenerVerwaltungKontext =
    createRouteScopedPlugin("EigenerVerwaltungKontext", ::EigenerVerwaltungKontextKonfiguration) {
        val nurLesen = pluginConfig.nurLesen
        onCall { call ->
            if (nurLesen && call.request.local.method !in LESENDE_METHODEN) {
                call.respond(HttpStatusCode.ServiceUnavailable, Fehler(NUR_LESEN))
            }
        }
    }

/**
 * Hängt `/verwaltung/…` unter eigenen Konten an (innerhalb von `route("/api")`): Pfade, Codes und Texte wie unter
 * ABS, dazu die Benutzerverwaltung `/konten`. Der Aufrufer kommt aus Bearer oder Web-Sitzung ([aufrufer]), nie aus
 * `call.token()` (unter `eigen` trägt die Web-Sitzung nur einen Verweis). Fehler aus [EigeneKonten] (401, 403, 404,
 * 422) setzt StatusPages; [LetzterAdmin] und [NameVergeben] werden hier zu 409.
 *
 * Nach «Eintrag entfernen» werden wie unter ABS die Anfragen des Aufrufers zum Buch ([anfragenDb]) und seine
 * Vorschläge ([vorschlaege]) nachgeführt; ein Fehler dort kippt die Antwort nicht.
 */
fun Route.eigeneVerwaltungRouten(e: EigeneVerwaltung, einst: Einstellungen, anfragenDb: AnfrageDb?, vorschlaege: VorschlagDienst?) {
    val konten = e.konten
    route("/verwaltung") {
        install(EigenerVerwaltungKontext) { nurLesen = einst.verwaltungNurLesen }
        get("/rechte") {
            val a = call.aufrufer(konten) ?: return@get call.nichtAngemeldet()
            val r = konten.konto(a).rechte()
            call.respond(VerwaltungsRechte(r.admin, r.aendern, r.loeschen, r.hochladen, false, null, faehigkeiten = FAEHIGKEITEN))
        }
        // Lesend, auch im Prüfmodus: fehlende, doppelte und Einträge mit Dateinamen als Titel.
        get("/uebersicht") {
            val a = call.mitRecht(konten) { it.admin || it.aendern || it.loeschen } ?: return@get
            val buecher = e.bibliothek.buecher(a)
            call.respond(
                VerwaltungUebersicht(
                    fehlend = fehlend(buecher).map { it.zuEintrag() },
                    doppelt = doppelteGruppen(buecher).map { g -> g.map { it.zuEintrag() } },
                    dateinamenTitel = dateinamenTitel(buecher).map { it.zuEintrag() },
                ),
            )
        }
        // Scan aller Wurzeln, nur für Admins; läuft im Hintergrund weiter.
        post("/scan") {
            val a = call.mitRecht(konten) { it.admin } ?: return@post
            e.bibliothek.scanAnstossen(a)
            call.respond(HttpStatusCode.Accepted)
        }
        // Benutzerverwaltung (Entscheid 18 `konten`): das Admin-Recht prüft EigeneKonten (403 KEINE_BERECHTIGUNG).
        route("/konten") {
            get {
                val a = call.aufrufer(konten) ?: return@get call.nichtAngemeldet()
                call.respond(konten.konten(a))
            }
            post {
                val a = call.aufrufer(konten) ?: return@post call.nichtAngemeldet()
                val k = call.jsonLesen(KontoAnlegen.serializer(), MAX_KONTO_BODY) ?: return@post
                val info = call.konflikt { konten.kontoAnlegen(a, k) } ?: return@post
                call.respond(HttpStatusCode.Created, info)
            }
            route("/{id}") {
                put {
                    val a = call.aufrufer(konten) ?: return@put call.nichtAngemeldet()
                    val k = call.jsonLesen(KontoAendern.serializer(), MAX_KONTO_BODY) ?: return@put
                    val info = call.konflikt { konten.kontoAendern(a, call.parameters["id"]!!, k) } ?: return@put
                    call.respond(info)
                }
                delete {
                    val a = call.aufrufer(konten) ?: return@delete call.nichtAngemeldet()
                    call.konflikt { konten.kontoLoeschen(a, call.parameters["id"]!!) } ?: return@delete
                    call.respond(HttpStatusCode.NoContent)
                }
                put("/passwort") {
                    val a = call.aufrufer(konten) ?: return@put call.nichtAngemeldet()
                    val p = call.jsonLesen(PasswortSetzen.serializer(), MAX_KONTO_BODY) ?: return@put
                    konten.kontoPasswortSetzen(a, call.parameters["id"]!!, p.neu)
                    call.respond(HttpStatusCode.NoContent)
                }
            }
        }
        // Entfernt nur den Eintrag (Zeile, Fortschritt, Cover), nie Dateien; der Grund wird frisch geprüft (Entscheid 15).
        route("/eintrag/{id}") {
            install(BuchIdPruefen)
            delete {
                val a = call.mitRecht(konten) { it.loeschen } ?: return@delete
                val v = e.verwaltung ?: return@delete call.respond(HttpStatusCode.ServiceUnavailable, Fehler(VERWALTUNG_WEG))
                val id = call.parameters["id"]!!
                val grund = when (call.request.queryParameters["grund"]) {
                    "fehlt" -> EntfernGrund.FEHLT
                    "doppelt" -> EntfernGrund.DOPPELT
                    else -> return@delete call.respond(HttpStatusCode.BadRequest, Fehler("Ungültig: grund"))
                }
                v.eintragEntfernen(id, grund, e.bibliothek.buecher(a))
                val benutzer = konten.konto(a).id
                nachAbsLoeschung("Eintrag entfernen", inAbs = false) {
                    withContext(Dispatchers.IO) { anfragenDb?.buchGeloescht(benutzer, id, GELOESCHT_MELDUNG) }
                    vorschlaege?.veraltet(benutzer)
                }
                call.respond(HttpStatusCode.NoContent)
            }
        }
        // Ignorierliste (Entscheid 18 `ignorierliste`): lesen und zurücknehmen mit Recht «löschen» (Admin hat es immer).
        route("/ignoriert") {
            get {
                call.mitRecht(konten) { it.admin || it.loeschen } ?: return@get
                val v = e.verwaltung ?: return@get call.respond(HttpStatusCode.ServiceUnavailable, Fehler(VERWALTUNG_WEG))
                call.respond(v.ignoriertListe())
            }
            delete("/{id}") {
                call.mitRecht(konten) { it.admin || it.loeschen } ?: return@delete
                val v = e.verwaltung ?: return@delete call.respond(HttpStatusCode.ServiceUnavailable, Fehler(VERWALTUNG_WEG))
                val id = call.parameters["id"]?.toLongOrNull() ?: throw NichtGefunden()
                v.ignoriertZuruecknehmen(id)
                call.respond(HttpStatusCode.NoContent)
            }
        }
        // Titel, Autoren, erste Reihe und Beschreibung (Entscheid 13): geänderte Felder übersteht jeder Scan.
        route("/buch/{id}/metadaten") {
            install(BuchIdPruefen)
            get {
                val a = call.mitRecht(konten) { it.aendern } ?: return@get
                val v = e.verwaltung ?: return@get call.respond(HttpStatusCode.ServiceUnavailable, Fehler(VERWALTUNG_WEG))
                val id = call.parameters["id"]!!
                // Wie unter ABS (V2) zuerst das Buch im Namen des Aufrufers: 404, wenn er es nicht sieht.
                e.bibliothek.buch(a, id)
                call.respond(v.metadaten(id))
            }
            // Prüfmodus (503) greift schon in EigenerVerwaltungKontext, vor dem Recht.
            put {
                val a = call.mitRecht(konten) { it.aendern } ?: return@put
                val v = e.verwaltung ?: return@put call.respond(HttpStatusCode.ServiceUnavailable, Fehler(VERWALTUNG_WEG))
                val id = call.parameters["id"]!!
                val neu = call.jsonLesen(MetadatenAendern.serializer()) ?: return@put
                metadatenPruefen(neu)?.let { feld ->
                    return@put call.respond(HttpStatusCode.BadRequest, Fehler("Ungültig: $feld"))
                }
                e.bibliothek.buch(a, id)
                // Falscher Stand: Konflikt → 409 INZWISCHEN_GEAENDERT (StatusPages).
                call.respond(v.metadatenSetzen(id, neu))
            }
        }
        // Roher Bildbody wie unter ABS: Grösse vor und beim Lesen begrenzt, Typ nach Magic Bytes, nie eine URL.
        route("/buch/{id}/cover") {
            install(BuchIdPruefen)
            put {
                val a = call.mitRecht(konten) { it.aendern && it.hochladen } ?: return@put
                val v = e.verwaltung ?: return@put call.respond(HttpStatusCode.ServiceUnavailable, Fehler(VERWALTUNG_WEG))
                val id = call.parameters["id"]!!
                if (!call.coverLaengeOk()) return@put
                e.bibliothek.buch(a, id)
                if (!call.coverEmpfangen(e.coverUploads) { bytes, _ -> v.coverSetzen(id, bytes, "hochgeladen") }) return@put
                call.respond(HttpStatusCode.NoContent)
            }
        }
        // Treffer suchen (lesend, auch im Prüfmodus): Liber fragt den Anbieter selbst, merkt sich die vollen
        // Treffer und gibt nur IDs und Text nach aussen, nie eine URL (Ruling 7).
        route("/buch/{id}/treffer") {
            install(BuchIdPruefen)
            get {
                val a = call.mitRecht(konten) { it.aendern } ?: return@get
                val id = call.parameters["id"]!!
                val q = call.request.queryParameters
                val wert = q["anbieter"]?.takeIf { it in METADATEN_ANBIETER }
                    ?: return@get call.respond(HttpStatusCode.BadRequest, Fehler("Ungültig: anbieter"))
                val titel = q["titel"]?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_SUCHTEXT }
                    ?: return@get call.respond(HttpStatusCode.BadRequest, Fehler("Ungültig: titel"))
                val autor = q["autor"].orEmpty().trim().takeIf { it.length <= MAX_SUCHTEXT }
                    ?: return@get call.respond(HttpStatusCode.BadRequest, Fehler("Ungültig: autor"))
                val name = anbieterName(wert)
                val dienst = e.anbieter?.takeIf { name in it.namen }
                    ?: return@get call.respond(HttpStatusCode.ServiceUnavailable, Fehler(ANBIETER_WEG))
                // Wie unter ABS (V2) zuerst das Buch im Namen des Aufrufers: 404, wenn er es nicht sieht.
                e.bibliothek.buch(a, id)
                // Pause nach 429/403: NichtVerfuegbar → 503 ANBIETER_BREMST (StatusPages).
                val gefunden = try {
                    withTimeoutOrNull(e.anbieterWarteMs) { dienst.suchen(name, titel, autor) }
                } catch (_: AnbieterFehler) {
                    null
                } ?: return@get call.respond(HttpStatusCode.BadGateway, Fehler(ANBIETER_WEG))
                val benutzer = konten.konto(a).id
                val liste = gefunden.filter { it.titel.isNotBlank() }.take(MAX_TREFFER)
                    .map { t -> t.zuTreffer(e.treffer.ablegen(benutzer, id, t), wert) }
                call.respond(liste)
            }
        }
        // Cover-Vorschau eines eigenen gespeicherten Treffers (auch iTunes: zeigen ja, speichern nie). Die URL kommt
        // allein aus dem Register; die Vorschau holt nur von den erlaubten Hosts.
        get("/treffer/{trefferId}/cover") {
            val a = call.mitRecht(konten) { it.aendern } ?: return@get
            val t = e.treffer.holen(konten.konto(a).id, null, call.parameters["trefferId"]!!)
                ?: return@get call.respond(HttpStatusCode.NotFound, Fehler(TREFFER_ABGELAUFEN))
            val url = t.coverUrl?.takeIf { it.isNotBlank() }
            val bild = url?.let { u ->
                withTimeoutOrNull(e.anbieterWarteMs) { e.coverVorschau?.holen(u) { typ, bytes -> typ to bytes } }
            } ?: return@get call.respond(HttpStatusCode.NotFound, Fehler(KEINE_VORSCHAU))
            call.response.header(HttpHeaders.CacheControl, "private, max-age=1800")
            call.response.header("Content-Security-Policy", DATEI_CSP)
            call.respondBytes(bild.second, bild.first)
        }
        // Gewählte Felder eines gespeicherten Treffers übernehmen (Entscheid 13); alles allein aus dem Treffer.
        route("/buch/{id}/abgleich") {
            install(BuchIdPruefen)
            // Prüfmodus (503) greift schon in EigenerVerwaltungKontext, vor dem Recht.
            post {
                val a = call.mitRecht(konten) { it.aendern } ?: return@post
                val v = e.verwaltung ?: return@post call.respond(HttpStatusCode.ServiceUnavailable, Fehler(VERWALTUNG_WEG))
                val id = call.parameters["id"]!!
                // Ein `url` im Body kennt TrefferUebernehmen nicht und wird ignoriert.
                val wahl = call.jsonLesen(TrefferUebernehmen.serializer()) ?: return@post
                val felder = wahl.felder.toSet()
                if (felder.isEmpty()) return@post call.respond(HttpStatusCode.BadRequest, Fehler("Ungültig: felder"))
                val t = e.treffer.holen(konten.konto(a).id, id, wahl.trefferId)
                    ?: return@post call.respond(HttpStatusCode.NotFound, Fehler(TREFFER_ABGELAUFEN))
                // iTunes-Cover (nicht speicherbar) übergeht die Übernahme still; dafür braucht es kein «hochladen».
                val mitCover = TrefferFeld.COVER in felder && t.coverSpeicherbar
                if (mitCover && !konten.konto(a).rechte().hochladen) {
                    return@post call.respond(HttpStatusCode.Forbidden, Fehler(KEINE_BERECHTIGUNG))
                }
                e.bibliothek.buch(a, id)
                // Stand und Ergebnis vorab prüfen, damit ein abgelehnter Versuch kein Cover lädt; verbindlich prüft
                // trefferUebernehmen in der Transaktion noch einmal.
                val jetzt = v.metadaten(id)
                if (wahl.stand != jetzt.stand) return@post call.respond(HttpStatusCode.Conflict, Fehler(INZWISCHEN_GEAENDERT))
                metadatenPruefen(jetzt.mitTreffer(t, felder))?.let { feld ->
                    return@post call.respond(HttpStatusCode.UnprocessableEntity, Fehler("Ungültig: $feld"))
                }
                val url = t.coverUrl?.takeIf { mitCover && it.isNotBlank() }
                val bytes = url?.let { u ->
                    withTimeoutOrNull(e.anbieterWarteMs) { e.coverVorschau?.holen(u) { _, b -> b } }
                        ?.takeIf { it.size <= MAX_COVER_BYTES }
                        ?: return@post call.respond(HttpStatusCode.BadGateway, Fehler(COVER_NICHT_GELADEN))
                }
                val st = try {
                    v.trefferUebernehmen(id, t, felder, wahl.stand, bytes)
                } catch (u: TrefferUngueltig) {
                    return@post call.respond(HttpStatusCode.UnprocessableEntity, Fehler("Ungültig: ${u.feld}"))
                }
                call.respond(st)
            }
        }
        // Alles Übrige unter `/verwaltung` (nur `/schatten` gibt es allein unter ABS, Schattenbetrieb läuft nur dort):
        // 503 statt 404, wie unter ABS ohne Schatten.
        route("{...}") {
            handle { call.respond(HttpStatusCode.ServiceUnavailable, Fehler(VERWALTUNG_WEG)) }
        }
    }
}

/** Ein Treffer eines eigenen Anbieters für den Client: Text, statt der Cover-URL nur `hatCover`. */
private fun AnbieterTreffer.zuTreffer(trefferId: String, anbieter: String) = Treffer(
    trefferId = trefferId,
    anbieter = anbieter,
    titel = titel,
    untertitel = untertitel,
    autoren = autoren.takeIf { it.isNotEmpty() }?.joinToString(", "),
    jahr = jahr,
    reihe = reihe,
    reihenNummer = reihenNummer,
    beschreibung = beschreibung?.takeIf { it.isNotEmpty() },
    hatCover = !coverUrl.isNullOrBlank(),
)

/**
 * Aufrufer mit seinen Rechten, wenn [pruefen] sie erlaubt; sonst antwortet die Funktion selbst (401 ohne Anmeldung,
 * 403 [KEINE_BERECHTIGUNG]) und gibt null.
 */
private suspend fun ApplicationCall.mitRecht(konten: EigeneKonten, pruefen: (Rechte) -> Boolean): Aufrufer? {
    val a = aufrufer(konten) ?: run {
        nichtAngemeldet()
        return null
    }
    if (!pruefen(konten.konto(a).rechte())) {
        respond(HttpStatusCode.Forbidden, Fehler(KEINE_BERECHTIGUNG))
        return null
    }
    return a
}

/** Führt [block] aus; [LetzterAdmin] und [NameVergeben] beantwortet die Funktion mit 409 und gibt null. */
private suspend fun <T : Any> ApplicationCall.konflikt(block: suspend () -> T): T? = try {
    block()
} catch (_: LetzterAdmin) {
    respond(HttpStatusCode.Conflict, Fehler(LETZTER_ADMIN))
    null
} catch (_: NameVergeben) {
    respond(HttpStatusCode.Conflict, Fehler(NAME_VERGEBEN))
    null
}
