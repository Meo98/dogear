package app.liber.server.verwaltung

import app.liber.server.BuchIdPruefen
import app.liber.server.DATEI_CSP
import app.liber.server.Einstellungen
import app.liber.server.abs.AbsFehler
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.anfrage.GELOESCHT_MELDUNG
import app.liber.server.backend.Bibliothek
import app.liber.server.backend.Konten
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.SchattenBerichtLaeuft
import app.liber.server.bibliothek.SchattenVergleich
import app.liber.server.nachAbsLoeschung
import app.liber.server.nichtAngemeldet
import app.liber.server.token
import app.liber.server.vorschlag.VorschlagDienst
import app.liber.shared.Fehler
import app.liber.shared.LiberJson
import app.liber.shared.METADATEN_ANBIETER
import app.liber.shared.MetadatenAendern
import app.liber.shared.Treffer
import app.liber.shared.TrefferFeld
import app.liber.shared.TrefferUebernehmen
import app.liber.shared.VerwaltungUebersicht
import app.liber.shared.VerwaltungsRechte
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.hooks.CallFailed
import io.ktor.server.request.contentLength
import io.ktor.server.request.contentType
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.util.AttributeKey
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import java.io.ByteArrayOutputStream

/** 403-Text, wenn Liber oder ABS eine Verwaltungsaktion verweigert. */
internal const val KEINE_BERECHTIGUNG = "Keine Berechtigung"
internal const val SCHATTEN_AUS = "Schattenbetrieb aus"

internal const val NUR_LESEN = "Prüfmodus: nur lesen"

/** Antwort, wenn der Server ohne Verwaltung läuft (nur Tests bzw. alter Aufruf von `liber(…)`). */
internal const val VERWALTUNG_WEG = "Verwaltung gerade nicht verfügbar"

/** 409, wenn der Grund zum Entfernen bei der frischen Prüfung nicht mehr gilt. */
internal const val EINTRAG_GEAENDERT = "Eintrag hat sich geändert – Liste neu laden"

/** 409 beim Entfernen eines fehlenden Eintrags, der nicht in einer Buch-Bibliothek liegt (Ruling V3b). */
internal const val NUR_BUCH_BIBLIOTHEKEN = "Nur Einträge in Buch-Bibliotheken"

/** 409, wenn in der Bibliothek des Eintrags so viele fehlen, dass eher der Ordner weg ist ([bibliothekWirktOffline]). */
internal const val BIBLIOTHEK_NICHT_ERREICHBAR = "Bibliothek wirkt nicht erreichbar – erst Ordner prüfen"

/** 400, wenn der Body nicht als JSON der erwarteten Form lesbar ist. */
internal const val UNGUELTIGE_ANFRAGE = "Ungültig: Anfrage"

/** Höchstgrösse eines JSON-Bodys der Verwaltung (Formular, Abgleich); das Cover hat sein eigenes Limit. */
internal const val MAX_JSON_BYTES = 64L * 1024

/** 413 über [MAX_JSON_BYTES]. */
internal const val ANFRAGE_ZU_GROSS = "Anfrage zu gross"

/** 409, wenn das Buch in ABS seit dem Laden des Formulars geändert wurde (`stand` ≠ `updatedAt`). */
internal const val INZWISCHEN_GEAENDERT = "Inzwischen geändert – bitte neu laden"

/** Cover-Upload: 413 über [MAX_COVER_BYTES], 415 ohne passende Magic Bytes, 411 ohne `Content-Length`. */
internal const val COVER_ZU_GROSS = "Cover zu gross (höchstens 10 MB)"
internal const val NUR_BILDER = "Nur JPEG, PNG oder WebP"
internal const val LAENGE_FEHLT = "Content-Length fehlt"

/** 429, wenn schon [CoverUploads.max] Cover-Uploads laufen. */
internal const val COVER_UPLOADS_BELEGT = "Gerade laufen schon andere Cover-Uploads – bitte gleich noch einmal"

/** 408, wenn der Body eines Cover-Uploads nicht innerhalb von [CoverUploads.leseZeitMs] ankommt. */
internal const val UPLOAD_ZU_LANGSAM = "Upload zu langsam – bitte noch einmal"

/**
 * Grenzen der Cover-Uploads: höchstens [max] gleichzeitig (jeder hält bis zu [MAX_COVER_BYTES] im Speicher),
 * der Body muss innerhalb von [leseZeitMs] ganz ankommen. Einmal je Server.
 */
class CoverUploads(val max: Int = 2, val leseZeitMs: Long = 60_000) {
    internal val plaetze = Semaphore(max)
}

/** 409, wenn ABS Cover in den Buchordner schreibt (`storeCoverWithItem`, Ruling 9). */
internal const val COVER_IM_BUCHORDNER = "Cover liegen in ABS im Buchordner – bitte in Audiobookshelf ändern"

/** 404, wenn ein Treffer fehlt, abgelaufen ist oder einem anderen Konto bzw. Buch gehört. */
internal const val TREFFER_ABGELAUFEN = "Treffer abgelaufen – bitte neu suchen"

/** 502, wenn ABS das Cover eines Treffers nicht laden konnte (400 aus `uploadCover`); ABS ändert dann nichts. */
internal const val COVER_NICHT_GELADEN = "Cover konnte nicht geladen werden"

/** Höchstens so viele Treffer je Suche gehen an den Client (und ins Register). */
private const val MAX_TREFFER = 20

/** Höchstlänge von Titel und Autor einer Treffersuche. */
private const val MAX_SUCHTEXT = 300

/** Warum ein Eintrag entfernt werden darf (`?grund=`); jeder Grund wird vor dem DELETE frisch bei ABS geprüft. */
private enum class EntfernGrund(val wert: String) {
    FEHLT("fehlt"),
    DOPPELT("doppelt"),
    ;

    companion object {
        fun aus(wert: String?): EntfernGrund? = entries.firstOrNull { it.wert == wert }
    }
}

private val RECHTE_CACHE = AttributeKey<RechteCache>("RechteCache")

class VerwaltungKontextKonfiguration {
    lateinit var rechte: RechteCache

    /** Prüfmodus (`VERWALTUNG_NUR_LESEN=1`): nur GET und HEAD kommen durch. */
    var nurLesen: Boolean = false
}

/** Methoden, die im Prüfmodus erlaubt bleiben; alles andere kann ändern. */
private val LESENDE_METHODEN = setOf(HttpMethod.Get, HttpMethod.Head)

/**
 * Für alle Verwaltungsrouten: legt den [RechteCache] in den Call (für [mitRecht]) und vergisst die
 * gecachten Rechte des Aufrufers, sobald ABS einen Aufruf mit 403 verweigert. Die Antwort (403
 * [KEINE_BERECHTIGUNG]) macht danach StatusPages.
 *
 * Im Prüfmodus antwortet es auf jede nicht lesende Methode sofort 503 [NUR_LESEN], vor jedem
 * ABS-Aufruf (auch vor `authorize`). So kann keine ändernde Route den Prüfmodus vergessen.
 */
internal val VerwaltungKontext = createRouteScopedPlugin("VerwaltungKontext", ::VerwaltungKontextKonfiguration) {
    val rechte = pluginConfig.rechte
    val nurLesen = pluginConfig.nurLesen
    onCall { call ->
        if (nurLesen && call.request.local.method !in LESENDE_METHODEN) {
            call.respond(HttpStatusCode.ServiceUnavailable, Fehler(NUR_LESEN))
            return@onCall
        }
        call.attributes.put(RECHTE_CACHE, rechte)
    }
    on(CallFailed) { call, ursache ->
        if (ursache is AbsFehler && ursache.status == 403) call.token()?.let { rechte.vergessen(it) }
    }
}

/**
 * Hängt `/verwaltung/…` an (innerhalb von `route("/api")`). Jede Aktion läuft mit dem Token des Aufrufers.
 */
fun Route.verwaltungRouten(
    bibliothek: Bibliothek,
    konten: Konten,
    verwaltung: AbsVerwaltung,
    rechte: RechteCache,
    einst: Einstellungen,
    anfragenDb: AnfrageDb?,
    vorschlaege: VorschlagDienst?,
    treffer: TrefferRegister<AbsTreffer>,
    coverVorschau: CoverVorschau?,
    coverUploads: CoverUploads = CoverUploads(),
    /** null = kein Schattenbetrieb: `/verwaltung/schatten` antwortet 503 [SCHATTEN_AUS]. */
    schatten: SchattenVergleich? = null,
) {
    // Listen und Scan laufen über die Bibliothek, im Namen des Aufrufers (sein Token).
    fun aufrufer(token: String) = Aufrufer(token, konten::ich)
    // Eine Sperre je Server für «doppelt»-Entfernen (Prüfung + DELETE); selten genug, dass global reicht.
    val doppeltSperre = Mutex()
    route("/verwaltung") {
        install(VerwaltungKontext) {
            this.rechte = rechte
            nurLesen = einst.verwaltungNurLesen
        }
        get("/rechte") {
            val token = call.token() ?: return@get call.nichtAngemeldet()
            val r = rechte.von(token)
            call.respond(VerwaltungsRechte(r.admin, r.aendern, r.loeschen, r.hochladen, r.coverImBuchordner, einst.absWebUrl))
        }
        // Lesend, auch im Prüfmodus: fehlende, doppelte und Einträge mit Dateinamen als Titel.
        get("/uebersicht") {
            val (token, _) = call.mitRecht { it.admin || it.aendern || it.loeschen } ?: return@get
            val buecher = bibliothek.buecher(aufrufer(token))
            call.respond(
                VerwaltungUebersicht(
                    fehlend = fehlend(buecher).map { it.zuEintrag() },
                    doppelt = doppelteGruppen(buecher).map { g -> g.map { it.zuEintrag() } },
                    dateinamenTitel = dateinamenTitel(buecher).map { it.zuEintrag() },
                ),
            )
        }
        // Schattenbericht (Ruling 20): ABS gegen die eigene Bibliothek, nur Admin, nur lesend (auch im Prüfmodus).
        get("/schatten") {
            call.response.header(HttpHeaders.CacheControl, "no-store")
            val (token, _) = call.mitRecht { it.admin } ?: return@get
            val s = schatten ?: return@get call.respond(HttpStatusCode.ServiceUnavailable, Fehler(SCHATTEN_AUS))
            val bericht = try {
                s.bericht(token)
            } catch (e: SchattenBerichtLaeuft) {
                return@get call.respond(HttpStatusCode.TooManyRequests, Fehler(e.message.orEmpty()))
            }
            call.respond(bericht)
        }
        // Scan aller Buch-Bibliotheken mit dem Token des Aufrufers (ABS verlangt Admin).
        post("/scan") {
            val (token, _) = call.mitRecht { it.admin } ?: return@post
            bibliothek.scanAnstossen(aufrufer(token))
            call.respond(HttpStatusCode.Accepted)
        }
        // Entfernt nur den ABS-Eintrag, nie Dateien; der Grund muss bei ABS frisch noch gelten. «fehlt» nur in
        // Buch-Bibliotheken und nicht, wenn die ganze Bibliothek offline wirkt (Ruling V3b).
        route("/eintrag/{id}") {
            install(BuchIdPruefen)
            delete {
                val (token, ich) = call.mitRecht { it.loeschen } ?: return@delete
                val id = call.parameters["id"]!!
                val grund = EntfernGrund.aus(call.request.queryParameters["grund"])
                    ?: return@delete call.respond(HttpStatusCode.BadRequest, Fehler("Ungültig: grund"))
                when (grund) {
                    EntfernGrund.FEHLT -> {
                        val item = verwaltung.item(token, id)
                        if (!item.isMissing && !item.isInvalid) {
                            return@delete call.respond(HttpStatusCode.Conflict, Fehler(EINTRAG_GEAENDERT))
                        }
                        // Die Bibliothek liest nur Buch-Bibliotheken: wer dort fehlt, liegt in einer anderen (Podcasts).
                        val buecher = bibliothek.buecher(aufrufer(token))
                        val gelistet = buecher.firstOrNull { it.id == id }
                            ?: return@delete call.respond(HttpStatusCode.Conflict, Fehler(NUR_BUCH_BIBLIOTHEKEN))
                        if (bibliothekWirktOffline(buecher, gelistet.gruppe)) {
                            return@delete call.respond(HttpStatusCode.Conflict, Fehler(BIBLIOTHEK_NICHT_ERREICHBAR))
                        }
                        verwaltung.eintragEntfernen(token, id)
                    }
                    EntfernGrund.DOPPELT -> {
                        // Prüfung und DELETE unter einer Sperre: zwei gleichzeitige Anfragen auf beide Einträge
                        // eines Paars fänden sonst beide noch ein Paar und entfernten beide.
                        val entfernt = doppeltSperre.withLock {
                            if (doppelteGruppen(bibliothek.buecher(aufrufer(token))).none { g -> g.any { it.id == id } }) {
                                false
                            } else {
                                verwaltung.eintragEntfernen(token, id)
                                true
                            }
                        }
                        if (!entfernt) return@delete call.respond(HttpStatusCode.Conflict, Fehler(EINTRAG_GEAENDERT))
                    }
                }
                nachAbsLoeschung("Eintrag entfernen") {
                    withContext(Dispatchers.IO) { anfragenDb?.buchGeloescht(ich.benutzerId, id, GELOESCHT_MELDUNG) }
                    vorschlaege?.veraltet(ich.benutzerId)
                }
                call.respond(HttpStatusCode.NoContent)
            }
        }
        // Titel, Autoren, erste Reihe und Beschreibung; immer frisch aus ABS mit dem Token des Aufrufers (V2).
        route("/buch/{id}/metadaten") {
            install(BuchIdPruefen)
            get {
                val (token, _) = call.mitRecht { it.aendern } ?: return@get
                call.respond(verwaltung.item(token, call.parameters["id"]!!).zuMetadatenStand())
            }
            // Prüfmodus (503) greift schon in VerwaltungKontext, vor dem Recht.
            put {
                val (token, _) = call.mitRecht { it.aendern } ?: return@put
                val id = call.parameters["id"]!!
                // Höchstens MAX_JSON_BYTES; kaputtes oder unvollständiges JSON: eigene Meldung statt der Ktor-Vorgabe.
                val neu = call.jsonLesen(MetadatenAendern.serializer()) ?: return@put
                metadatenPruefen(neu)?.let { feld ->
                    return@put call.respond(HttpStatusCode.BadRequest, Fehler("Ungültig: $feld"))
                }
                val alt = verwaltung.item(token, id)
                if (neu.stand != alt.updatedAt) return@put call.respond(HttpStatusCode.Conflict, Fehler(INZWISCHEN_GEAENDERT))
                val patch = mediaPatch(alt, neu) ?: return@put call.respond(alt.zuMetadatenStand())
                verwaltung.mediaSetzen(token, id, patch)
                call.respond(verwaltung.item(token, id).zuMetadatenStand())
            }
        }
        // Treffer suchen (lesend, auch im Prüfmodus): ABS fragt den Anbieter, Liber merkt sich die vollen
        // Treffer und gibt nur IDs und Text nach aussen, nie eine URL (Ruling 7).
        route("/buch/{id}/treffer") {
            install(BuchIdPruefen)
            get {
                val (token, ich) = call.mitRecht { it.aendern } ?: return@get
                val id = call.parameters["id"]!!
                val q = call.request.queryParameters
                val anbieter = q["anbieter"]?.takeIf { it in METADATEN_ANBIETER }
                    ?: return@get call.respond(HttpStatusCode.BadRequest, Fehler("Ungültig: anbieter"))
                val titel = q["titel"]?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_SUCHTEXT }
                    ?: return@get call.respond(HttpStatusCode.BadRequest, Fehler("Ungültig: titel"))
                val autor = q["autor"].orEmpty().trim().takeIf { it.length <= MAX_SUCHTEXT }
                    ?: return@get call.respond(HttpStatusCode.BadRequest, Fehler("Ungültig: autor"))
                // V2: das Buch zuerst mit dem Token des Aufrufers holen (Bibliotheks-/Tag-Grenzen von ABS).
                verwaltung.item(token, id)
                val liste = verwaltung.suchen(token, anbieter, titel, autor)
                    .filter { !it.title.isNullOrBlank() }
                    .take(MAX_TREFFER)
                    .map { t -> t.zuTreffer(treffer.ablegen(ich.benutzerId, id, t), anbieter) }
                call.respond(liste)
            }
        }
        // Cover-Vorschau eines gespeicherten Treffers: Liber holt sie nur von den Anbieter-Hosts (Ruling 7);
        // die URL kommt allein aus dem Register, nie vom Client.
        get("/treffer/{trefferId}/cover") {
            val (_, ich) = call.mitRecht { it.aendern } ?: return@get
            val t = treffer.holen(ich.benutzerId, null, call.parameters["trefferId"]!!)
                ?: return@get call.respond(HttpStatusCode.NotFound, Fehler(TREFFER_ABGELAUFEN))
            val url = t.cover?.takeIf { it.isNotBlank() }
            val geliefert = url?.let { u ->
                coverVorschau?.holen(u) { typ, bytes ->
                    call.response.header(HttpHeaders.CacheControl, "private, max-age=1800")
                    call.response.header("Content-Security-Policy", DATEI_CSP)
                    call.respondBytes(bytes, typ)
                }
            }
            if (geliefert == null) call.respond(HttpStatusCode.NotFound, Fehler(KEINE_VORSCHAU))
        }
        // Gewählte Felder eines gespeicherten Treffers übernehmen; der PATCH entsteht allein aus dem Treffer.
        route("/buch/{id}/abgleich") {
            install(BuchIdPruefen)
            // Prüfmodus (503) greift schon in VerwaltungKontext, vor dem Recht.
            post {
                val (token, ich) = call.mitRecht { it.aendern } ?: return@post
                val id = call.parameters["id"]!!
                // Ein `url` im Body kennt TrefferUebernehmen nicht und wird ignoriert.
                val wahl = call.jsonLesen(TrefferUebernehmen.serializer()) ?: return@post
                val felder = wahl.felder.toSet()
                if (felder.isEmpty()) return@post call.respond(HttpStatusCode.BadRequest, Fehler("Ungültig: felder"))
                val t = treffer.holen(ich.benutzerId, id, wahl.trefferId)
                    ?: return@post call.respond(HttpStatusCode.NotFound, Fehler(TREFFER_ABGELAUFEN))
                if (TrefferFeld.COVER in felder) {
                    if (!ich.hochladen) return@post call.respond(HttpStatusCode.Forbidden, Fehler(KEINE_BERECHTIGUNG))
                    if (ich.coverImBuchordner) return@post call.respond(HttpStatusCode.Conflict, Fehler(COVER_IM_BUCHORDNER))
                    // Wie beim Cover-Upload frisch, nicht aus dem 60-s-Cache: sonst schriebe ABS das Cover über
                    // `url` in den Buchordner, wenn der Admin `storeCoverWithItem` gerade eingeschaltet hat.
                    val frisch = verwaltung.rechte(token)
                    if (!frisch.aendern || !frisch.hochladen) {
                        rechte.vergessen(token)
                        return@post call.respond(HttpStatusCode.Forbidden, Fehler(KEINE_BERECHTIGUNG))
                    }
                    if (frisch.coverImBuchordner) return@post call.respond(HttpStatusCode.Conflict, Fehler(COVER_IM_BUCHORDNER))
                }
                // Anbieterwerte wie Formularwerte prüfen (Grenzen aus Task 5); 422, weil der Treffer, nicht die Anfrage, ungültig ist.
                trefferPruefen(t, felder)?.let { feld ->
                    return@post call.respond(HttpStatusCode.UnprocessableEntity, Fehler("Ungültig: $feld"))
                }
                val alt = verwaltung.item(token, id)
                if (wahl.stand != alt.updatedAt) return@post call.respond(HttpStatusCode.Conflict, Fehler(INZWISCHEN_GEAENDERT))
                val patch = trefferPatch(alt, t, felder) ?: return@post call.respond(alt.zuMetadatenStand())
                try {
                    verwaltung.mediaSetzen(token, id, patch)
                } catch (e: AbsFehler) {
                    // ABS antwortet 400, wenn es das Bild hinter `url` nicht laden kann, und ändert dann gar nichts.
                    if (e.status == 400 && "url" in patch) {
                        return@post call.respond(HttpStatusCode.BadGateway, Fehler(COVER_NICHT_GELADEN))
                    }
                    throw e
                }
                call.respond(verwaltung.item(token, id).zuMetadatenStand())
            }
        }
        // Roher Bildbody (kein Multipart vom Client): Grösse vor und beim Lesen begrenzt, Typ nach Magic Bytes.
        route("/buch/{id}/cover") {
            install(BuchIdPruefen)
            // Prüfmodus (503) greift schon in VerwaltungKontext, vor dem Recht.
            put {
                val (token, gecacht) = call.mitRecht { it.aendern && it.hochladen } ?: return@put
                val id = call.parameters["id"]!!
                if (gecacht.coverImBuchordner) return@put call.respond(HttpStatusCode.Conflict, Fehler(COVER_IM_BUCHORDNER))
                if (!call.coverLaengeOk()) return@put
                // `storeCoverWithItem` frisch, nicht aus dem 60-s-Cache: der Admin kann es gerade umgestellt haben,
                // dann schriebe ABS das Cover in den Buchordner.
                val frisch = verwaltung.rechte(token)
                if (!frisch.aendern || !frisch.hochladen) {
                    rechte.vergessen(token)
                    return@put call.respond(HttpStatusCode.Forbidden, Fehler(KEINE_BERECHTIGUNG))
                }
                if (frisch.coverImBuchordner) return@put call.respond(HttpStatusCode.Conflict, Fehler(COVER_IM_BUCHORDNER))
                if (!call.coverEmpfangen(coverUploads) { bytes, endung -> verwaltung.coverHochladen(token, id, bytes, endung) }) return@put
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}

/** Ein ABS-Treffer für den Client: Text als Klartext, statt der Cover-URL nur `hatCover`. */
private fun AbsTreffer.zuTreffer(trefferId: String, anbieter: String): Treffer {
    val reihe = reiheVon()
    return Treffer(
        trefferId = trefferId,
        anbieter = anbieter,
        titel = title.orEmpty(),
        untertitel = subtitle,
        autoren = author,
        jahr = publishedYear,
        reihe = reihe?.first,
        reihenNummer = reihe?.second,
        beschreibung = description?.let(::htmlZuText)?.takeIf { it.isNotEmpty() },
        hatCover = !cover.isNullOrBlank(),
    )
}

/**
 * Prüft das `Content-Length` eines Cover-Uploads vor dem Lesen: ohne 411 [LAENGE_FEHLT], über [MAX_COVER_BYTES]
 * 413 [COVER_ZU_GROSS]. Dann antwortet die Funktion selbst und gibt false. Für ABS und die eigene Verwaltung.
 */
internal suspend fun ApplicationCall.coverLaengeOk(): Boolean {
    val laenge = request.contentLength()
    if (laenge == null) {
        respond(HttpStatusCode.LengthRequired, Fehler(LAENGE_FEHLT))
        return false
    }
    if (laenge > MAX_COVER_BYTES) {
        respond(HttpStatusCode.PayloadTooLarge, Fehler(COVER_ZU_GROSS))
        return false
    }
    return true
}

/**
 * Liest den rohen Cover-Body in einem Platz von [uploads] und ruft [speichern] mit Bytes und Endung (nach Magic Bytes,
 * [coverEndung]), solange der Platz gehalten wird. Sonst antwortet die Funktion selbst und gibt false: 429
 * [COVER_UPLOADS_BELEGT], 408 [UPLOAD_ZU_LANGSAM], 413 [COVER_ZU_GROSS], 415 [NUR_BILDER].
 */
internal suspend fun ApplicationCall.coverEmpfangen(uploads: CoverUploads, speichern: suspend (ByteArray, String) -> Unit): Boolean {
    // Jeder Upload hält bis zu 10 MB im Speicher: höchstens CoverUploads.max gleichzeitig, sonst 429.
    if (!uploads.plaetze.tryAcquire()) {
        respond(HttpStatusCode.TooManyRequests, Fehler(COVER_UPLOADS_BELEGT))
        return false
    }
    try {
        // Der Header kann lügen: höchstens MAX_COVER_BYTES + 1 Bytes lesen, dann abbrechen. Ein Client,
        // der den Body hängen lässt, hält den Platz höchstens leseZeitMs.
        val gelesen = withTimeoutOrNull(uploads.leseZeitMs) { Gelesen(receiveChannel().hoechstens(MAX_COVER_BYTES)) }
        if (gelesen == null) {
            respond(HttpStatusCode.RequestTimeout, Fehler(UPLOAD_ZU_LANGSAM))
            return false
        }
        val bytes = gelesen.bytes
        if (bytes == null) {
            respond(HttpStatusCode.PayloadTooLarge, Fehler(COVER_ZU_GROSS))
            return false
        }
        val endung = coverEndung(bytes)
        if (endung == null) {
            respond(HttpStatusCode.UnsupportedMediaType, Fehler(NUR_BILDER))
            return false
        }
        speichern(bytes, endung)
        return true
    } finally {
        uploads.plaetze.release()
    }
}

/** Ergebnis von [hoechstens] innerhalb eines Zeitlimits: [bytes] null = zu gross. */
private class Gelesen(val bytes: ByteArray?)

/**
 * Liest [this] ganz, solange es höchstens [max] Bytes sind; sonst null, sobald das erste Byte darüber
 * ankommt (der Rest wird nicht gepuffert).
 */
private suspend fun ByteReadChannel.hoechstens(max: Long): ByteArray? {
    val aus = ByteArrayOutputStream()
    val puffer = ByteArray(64 * 1024)
    var gelesen = 0L
    while (true) {
        val n = readAvailable(puffer, 0, puffer.size)
        if (n == -1) break
        gelesen += n
        if (gelesen > max) return null
        aus.write(puffer, 0, n)
    }
    return aus.toByteArray()
}

/**
 * Liest den Body als JSON nach [serializer], höchstens [max] Bytes (auch ohne `Content-Length`: der Rest
 * wird nicht gepuffert). Sonst antwortet die Funktion selbst und gibt null: 413 [ANFRAGE_ZU_GROSS],
 * 415 ohne JSON-Inhaltstyp (wie `receive`), 400 [UNGUELTIGE_ANFRAGE] bei kaputtem oder unvollständigem JSON.
 */
internal suspend fun <T> ApplicationCall.jsonLesen(serializer: KSerializer<T>, max: Long = MAX_JSON_BYTES): T? {
    if (!request.contentType().match(ContentType.Application.Json)) {
        respond(HttpStatusCode.UnsupportedMediaType, Fehler(UNGUELTIGE_ANFRAGE))
        return null
    }
    val laenge = request.contentLength()
    val bytes = if (laenge != null && laenge > max) null else receiveChannel().hoechstens(max)
    if (bytes == null) {
        respond(HttpStatusCode.PayloadTooLarge, Fehler(ANFRAGE_ZU_GROSS))
        return null
    }
    return try {
        LiberJson.decodeFromString(serializer, bytes.decodeToString())
    } catch (_: SerializationException) {
        respond(HttpStatusCode.BadRequest, Fehler(UNGUELTIGE_ANFRAGE))
        null
    } catch (_: IllegalArgumentException) {
        respond(HttpStatusCode.BadRequest, Fehler(UNGUELTIGE_ANFRAGE))
        null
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
