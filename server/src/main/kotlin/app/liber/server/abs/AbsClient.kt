package app.liber.server.abs

import app.liber.server.bibliothek.anzeigeTitel
import app.liber.shared.AnmeldeAntwort
import app.liber.shared.BuchDetail
import app.liber.shared.BuchFormat
import app.liber.shared.BuchKurz
import app.liber.shared.LiberJson
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import app.liber.shared.HoerbuchInhalt
import app.liber.shared.Kapitel
import app.liber.shared.Spur
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.cio.CIOEngineConfig
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Fehler von Audiobookshelf; `status` ist der HTTP-Status von ABS. */
class AbsFehler(val status: Int, meldung: String) : Exception(meldung)

class AbsClient(private val basisUrl: String, private val http: HttpClient) {

    companion object {
        /** CIO ohne Gesamt-Zeitlimit (grosse Streams, z. B. 550-MB-Comics), aber mit Verbindungs-Limit. */
        val cioKonfiguration: CIOEngineConfig.() -> Unit = {
            requestTimeout = 0
            endpoint.connectTimeout = 10_000
        }

        fun standardEngine(): HttpClientEngine = CIO.create(cioKonfiguration)

        /** HTTP-Client mit dem gemeinsamen JSON-Format. Fehlerstatus prüft [AbsClient] selbst. */
        fun httpClient(engine: HttpClientEngine = standardEngine()): HttpClient =
            HttpClient(engine) {
                install(ContentNegotiation) { json(LiberJson) }
            }
    }

    private val basis = basisUrl.trimEnd('/')

    suspend fun anmelden(benutzer: String, passwort: String): AnmeldeAntwort {
        val antwort = http.post("$basis/login") {
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject {
                put("username", JsonPrimitive(benutzer))
                put("password", JsonPrimitive(passwort))
            })
        }.geprueft()
        val user = antwort.body<AbsLoginAntwort>().user
        // Legacy-Token läuft nicht ab; der JWT (accessToken) nur nach 1 h.
        val token = user.token?.takeIf { it.isNotBlank() } ?: user.accessToken
            ?: throw AbsFehler(502, "ABS lieferte keinen Token")
        return AnmeldeAntwort(token = token, benutzer = user.username)
    }

    /** `GET /api/me`: Benutzer-ID und Name zum Token. */
    suspend fun ich(token: String): AbsIch {
        val me = api(token, "/api/me").body<AbsMe>()
        if (me.id.isBlank()) throw AbsFehler(502, "ABS lieferte keine Benutzer-ID")
        return AbsIch(me.id, me.username)
    }

    /** Stösst in allen Buch-Bibliotheken einen Scan an (`POST /api/libraries/{id}/scan`, nur Admin). */
    suspend fun scan(token: String) {
        val bibliotheken = api(token, "/api/libraries").body<AbsBibliotheken>().libraries
        for (bib in bibliotheken.filter { it.mediaType == "book" }) {
            http.post("$basis/api/libraries/${bib.id}/scan") { bearerAuth(token) }.geprueft()
        }
    }

    /** Alle Items der Buch-Bibliotheken, roh (Grundlage für [buecher] und die Vorschläge). */
    suspend fun itemsRoh(token: String): List<AbsItem> {
        val bibliotheken = api(token, "/api/libraries").body<AbsBibliotheken>().libraries
        return bibliotheken.filter { it.mediaType == "book" }.flatMap { bib ->
            api(token, "/api/libraries/${bib.id}/items?sort=addedAt&desc=1&limit=0")
                .body<AbsItemListe>().results
        }
    }

    /** `GET /api/me`: der ganze Fortschritt des Benutzers (nur mit dessen eigenem Token). */
    suspend fun meFortschritt(token: String): List<AbsFortschritt> =
        api(token, "/api/me").body<AbsMe>().mediaProgress

    suspend fun buecher(token: String): List<BuchKurz> {
        val items = itemsRoh(token)
        val anteile = fortschrittProItem(token)
        return items.map { it.zuKurz(anteile[it.id]) }
    }

    suspend fun inArbeit(token: String): List<BuchKurz> {
        val anteile = fortschrittProItem(token)
        return inArbeitRoh(token).map { it.zuKurz(anteile[it.id]) }
    }

    /** `GET /api/me/items-in-progress`: Items «Weiterlesen» in der Reihenfolge von ABS, roh. */
    suspend fun inArbeitRoh(token: String): List<AbsItem> =
        api(token, "/api/me/items-in-progress?limit=1000").body<AbsInArbeit>().libraryItems

    /** `GET /api/items/{id}?expanded=1`: ein Item, roh. */
    suspend fun itemRoh(token: String, id: String): AbsItem =
        api(token, "/api/items/$id?expanded=1").body<AbsItem>()

    /** Ein Aufruf `GET /api/me`: Fortschritt je libraryItemId (ebookProgress, wenn > 0, sonst progress). */
    private suspend fun fortschrittProItem(token: String): Map<String, Double> =
        meFortschritt(token)
            .mapNotNull { mp ->
                val id = mp.libraryItemId ?: return@mapNotNull null
                id to mp.anteil()
            }.toMap()

    /** Fortschritt für die Detailansicht: 401 geht weiter, andere Fehler heissen «kein Fortschritt». */
    private suspend fun fortschrittOderNull(token: String, id: String): Double? =
        try {
            fortschritt(token, id)?.anteil
        } catch (e: AbsFehler) {
            if (e.status == 401) throw e
            null
        }

    suspend fun buch(token: String, id: String): BuchDetail {
        val item = api(token, "/api/items/$id?expanded=1").body<AbsItem>()
        val meta = item.media.metadata
        return BuchDetail(
            kurz = item.zuKurz(fortschrittOderNull(token, id)),
            beschreibung = meta.descriptionPlain ?: meta.description,
            seiten = null,
            dauerSekunden = item.media.duration?.takeIf { it > 0 },
            dateiGroesse = item.media.ebookFile?.metadata?.size ?: item.media.size ?: item.size,
        )
    }

    /**
     * Löscht das Buch samt Dateien (`DELETE /api/items/<id>?hard=1`) mit dem Token des Benutzers.
     * ABS prüft selbst `canDelete` (403) und den Zugriff auf die Bibliothek (403/404).
     */
    suspend fun loeschen(token: String, id: String) {
        http.delete("$basis/api/items/$id") {
            bearerAuth(token)
            parameter("hard", 1)
        }.geprueft()
    }

    suspend fun dateipfad(token: String, id: String): String {
        val item = api(token, "/api/items/$id?expanded=1").body<AbsItem>()
        return item.media.ebookFile?.metadata?.path
            ?: throw AbsFehler(404, "Keine E-Book-Datei für $id")
    }

    suspend fun fortschritt(token: String, id: String): Fortschritt? {
        val antwort = http.get("$basis/api/me/progress/$id") { bearerAuth(token) }
        if (antwort.status == HttpStatusCode.NotFound) return null
        val f = antwort.geprueft().body<AbsFortschritt>()
        return Fortschritt(
            buchId = f.libraryItemId ?: id,
            anteil = f.anteil(),
            locator = f.ebookLocation,
            fertig = f.isFinished,
            aktualisiert = f.lastUpdate,
            sekunden = f.currentTime,
        )
    }

    suspend fun fortschrittSetzen(token: String, id: String, f: FortschrittSetzen) {
        if (f.vonVorn) {
            // «Von vorn» braucht zwei PATCHes (MediaProgress.applyProgressUpdate in ABS 2.38):
            // `progress` wirkt nur ohne isFinished und nur wenn es vom berechneten Getter abweicht;
            // der ist bei E-Books (duration 0) immer 0, also bliebe extraData.progress hängen.
            // Einziger Weg, der auch bei unfertigen Einträgen extraData.progress auf 0 setzt:
            //   1. {isFinished:true}  -> Eintrag fertig, extraData.progress = 1
            //   2. {isFinished:false, Nullwerte} -> Zweig «fertig -> unfertig»: finishedAt null,
            //      extraData.progress 0, currentTime 0; set() schreibt ebookProgress/-Location.
            // markAsFinishedTimeRemaining:0 verhindert, dass ABS ein kurzes Hörbuch
            // (Dauer < 10 s, Standard) im selben Schritt gleich wieder als fertig markiert.
            patchFortschritt(token, id, buildJsonObject { put("isFinished", JsonPrimitive(true)) })
            patchFortschritt(token, id, buildJsonObject {
                fortschrittBody(f).forEach { (k, v) -> put(k, v) }
                put("isFinished", JsonPrimitive(false))
                if (f.sekunden != null) put("markAsFinishedTimeRemaining", JsonPrimitive(0))
            })
        } else {
            patchFortschritt(token, id, buildJsonObject {
                fortschrittBody(f).forEach { (k, v) -> put(k, v) }
                // Nur true mitschicken: isFinished:false würde in ABS einen fertigen Eintrag zurücksetzen.
                // Alte App-Versionen schicken fertig=false: nie weiterreichen, nur true.
                f.fertig?.takeIf { it }?.let { put("isFinished", JsonPrimitive(true)) }
            })
        }
    }

    private suspend fun patchFortschritt(token: String, id: String, body: JsonObject) {
        http.patch("$basis/api/me/progress/$id") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(body)
        }.geprueft()
    }

    /** Positionsfelder ohne isFinished; «Von vorn» erzwingt Nullwerte, egal was der Client schickt. */
    private fun fortschrittBody(f: FortschrittSetzen): JsonObject = buildJsonObject {
        val sekunden = f.sekunden
        val dauer = f.dauer
        if (sekunden != null) {
            // Hörbuch: Zeitposition statt E-Book-Felder.
            val pos = if (f.vonVorn) 0.0 else sekunden
            put("currentTime", JsonPrimitive(pos))
            dauer?.let { put("duration", JsonPrimitive(it)) }
            val progress = when {
                f.vonVorn -> 0.0
                dauer != null && dauer > 0 -> sekunden / dauer
                else -> f.anteil
            }
            put("progress", JsonPrimitive(progress))
        } else {
            put("ebookProgress", JsonPrimitive(if (f.vonVorn) 0.0 else f.anteil))
            put("ebookLocation", f.locator?.takeUnless { f.vonVorn }?.let { JsonPrimitive(it) } ?: JsonNull)
            if (f.vonVorn) put("progress", JsonPrimitive(0.0))
        }
    }

    /** Spuren und Kapitel eines Hörbuchs (`media.tracks`, `media.chapters`). */
    suspend fun hoerbuch(token: String, id: String): HoerbuchInhalt {
        val media = api(token, "/api/items/$id?expanded=1").body<AbsItem>().media
        val spuren = media.tracks.mapIndexed { i, t ->
            Spur(index = i, start = t.startOffset, dauer = t.duration, mime = t.mimeType)
        }
        val kapitel = if (media.chapters.isNotEmpty()) {
            media.chapters.mapIndexed { i, c -> Kapitel(i, c.title, c.start, c.end) }
        } else {
            // Ohne Kapitel: eine Spur = ein Kapitel, Titel = Dateiname ohne Endung.
            media.tracks.mapIndexed { i, t ->
                Kapitel(i, t.title.substringBeforeLast('.'), t.startOffset, t.startOffset + t.duration)
            }
        }
        val dauer = media.duration ?: spuren.sumOf { it.dauer }
        return HoerbuchInhalt(buchId = id, dauer = dauer, kapitel = kapitel, spuren = spuren)
    }

    /** Streamt die Audiodatei der Spur [index] (Position in der Spurliste); `Range` wird durchgereicht. */
    suspend fun <T> spur(
        token: String,
        id: String,
        index: Int,
        range: String?,
        block: suspend (HttpResponse) -> T,
    ): T {
        val tracks = api(token, "/api/items/$id?expanded=1").body<AbsItem>().media.tracks
        val track = tracks.getOrNull(index) ?: throw AbsFehler(404, "Keine Spur $index für $id")
        return streamen(token, track.contentUrl, range, block)
    }

    /** Streamt das Cover: [block] liest den Body, solange die Verbindung offen ist. */
    suspend fun <T> cover(token: String, id: String, block: suspend (HttpResponse) -> T): T =
        streamen(token, "/api/items/$id/cover", null, block)

    /** Streamt die E-Book-Datei; `Range` wird durchgereicht, 206 geht an [block]. */
    suspend fun <T> ebook(token: String, id: String, range: String?, block: suspend (HttpResponse) -> T): T =
        streamen(token, "/api/items/$id/ebook", range, block)

    private suspend fun <T> streamen(
        token: String,
        pfad: String,
        range: String?,
        block: suspend (HttpResponse) -> T,
    ): T =
        http.prepareGet("$basis$pfad") {
            bearerAuth(token)
            if (range != null) header(HttpHeaders.Range, range)
        }.execute { antwort -> block(antwort.geprueft()) }

    private suspend fun api(
        token: String,
        pfad: String,
        extra: HttpRequestBuilder.() -> Unit = {},
    ): HttpResponse =
        http.get("$basis$pfad") {
            bearerAuth(token)
            extra()
        }.geprueft()
}

/** Wirft [AbsFehler] mit dem ABS-Status, wenn die Antwort kein Erfolg ist. */
internal suspend fun HttpResponse.geprueft(): HttpResponse {
    if (!status.isSuccess()) throw AbsFehler(status.value, "ABS antwortete ${status.value}: ${bodyAsText().take(200)}")
    return this
}

/** Regel: ebookProgress, wenn > 0, sonst progress. */
internal fun AbsFortschritt.anteil(): Double = ebookProgress?.takeIf { it > 0 } ?: progress

internal fun AbsItem.zuKurz(fortschritt: Double?): BuchKurz {
    val m = media
    val format = when {
        m.ebookFormat != null -> BuchFormat.ausEndung(m.ebookFormat)
        m.numAudioFiles > 0 || m.numTracks > 0 -> BuchFormat.HOERBUCH
        else -> BuchFormat.ANDERES
    }
    return BuchKurz(
        id = id,
        titel = anzeigeTitel(m.metadata.title),
        autor = m.metadata.authorName?.takeIf { it.isNotBlank() },
        reihe = m.metadata.seriesName?.takeIf { it.isNotBlank() },
        format = format,
        hinzugefuegt = addedAt,
        fortschritt = fortschritt,
        dauerSekunden = m.duration?.takeIf { it > 0 && format == BuchFormat.HOERBUCH },
    )
}
