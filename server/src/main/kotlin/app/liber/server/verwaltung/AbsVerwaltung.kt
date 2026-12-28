package app.liber.server.verwaltung

import app.liber.server.abs.AbsAuthorize
import app.liber.server.abs.AbsFehler
import app.liber.server.abs.AbsItem
import app.liber.server.abs.geprueft
import app.liber.shared.LiberJson
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Was ein ABS-Konto in der Verwaltung darf, abgeleitet aus `POST /api/authorize` (ABS 2.38.0, User.js):
 * `admin` = `type` root/admin, die übrigen wie `canUpdate`/`canDelete`/`canUpload` (Recht und `isActive`).
 * Ein inaktives Konto darf nichts, auch als Admin nicht.
 */
data class AbsRechte(
    val benutzerId: String,
    val admin: Boolean,
    val aendern: Boolean,
    val loeschen: Boolean,
    val hochladen: Boolean,
    val coverImBuchordner: Boolean,
)

/**
 * Ein Treffer aus `GET /api/search/books` (ABS 2.38.0, `BookFinder.search`, Felder der Anbieter wie
 * `GoogleBooks.cleanResult`/`Audible.cleanResult`). Nur die Felder, die Liber zeigt oder übernimmt.
 * `series` hat nur Audible (`[{series, sequence}]`), darum roh; lesen über [reiheVon].
 */
@Serializable
data class AbsTreffer(
    val title: String? = null,
    val subtitle: String? = null,
    val author: String? = null,
    val publishedYear: String? = null,
    val description: String? = null,
    val cover: String? = null,
    val isbn: String? = null,
    val series: JsonElement? = null,
)

/** Name und Nummer der ersten Reihe (Audible: `[{series, sequence}]`); null ohne Reihe oder Namen. */
internal fun AbsTreffer.reiheVon(): Pair<String, String?>? {
    val erste = (series as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
    fun text(feld: String) = (erste[feld] as? JsonPrimitive)?.takeUnless { it is JsonNull }
        ?.content?.trim()?.takeIf { it.isNotEmpty() }
    val name = text("series") ?: return null
    return name to text("sequence")
}

/**
 * Verwaltungsaufrufe an ABS, immer mit dem Token des Aufrufers (Bearer der App oder Web-Sitzung).
 * Der Admin-Schlüssel aus `ABS_ADMIN_TOKEN_FILE` gehört allein dem Abgleich und kommt hier nie vor.
 */
class AbsVerwaltung(basisUrl: String, private val http: HttpClient) {

    private val basis = basisUrl.trimEnd('/')

    /** `POST /api/authorize`: Rechte des Kontos hinter [token]; 401 von ABS geht als [AbsFehler] weiter. */
    suspend fun rechte(token: String): AbsRechte {
        val a = http.post("$basis/api/authorize") { bearerAuth(token) }.geprueft().body<AbsAuthorize>()
        val u = a.user
        if (u.id.isBlank()) throw AbsFehler(502, "ABS lieferte keine Benutzer-ID")
        val aktiv = u.isActive
        return AbsRechte(
            benutzerId = u.id,
            admin = aktiv && u.type in setOf("root", "admin"),
            aendern = aktiv && u.permissions.update,
            loeschen = aktiv && u.permissions.delete,
            hochladen = aktiv && u.permissions.upload,
            coverImBuchordner = a.serverSettings.storeCoverWithItem,
        )
    }

    /** `GET /api/items/{id}?expanded=1`: ein Eintrag frisch aus ABS (mit `isMissing`/`isInvalid`). */
    suspend fun item(token: String, id: String): AbsItem =
        http.get("$basis/api/items/$id?expanded=1") { bearerAuth(token) }.geprueft().body()

    /**
     * `PATCH /api/items/{id}/media` mit [patch] (aus [mediaPatch]). ABS verlangt `canUpdate`; die Antwort
     * (`toOldJSON`, ohne `descriptionPlain`) wird nicht gelesen, wer den neuen Stand braucht, holt [item].
     */
    suspend fun mediaSetzen(token: String, id: String, patch: JsonObject) {
        http.patch("$basis/api/items/$id/media") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(patch)
        }.geprueft()
    }

    /**
     * `POST /api/items/{id}/cover` als Multipart-Feld `cover` mit dem festen Dateinamen `cover.<endung>`
     * (ABS leitet daraus die Endung der Zieldatei ab, `CoverManager.uploadCover`). [endung] kommt allein
     * aus [bildEndung], nie vom Client. ABS verlangt `canUpdate` und `canUpload`.
     */
    suspend fun coverHochladen(token: String, id: String, bytes: ByteArray, endung: String) {
        val typ = bildTyp(endung)
        http.post("$basis/api/items/$id/cover") {
            bearerAuth(token)
            setBody(
                MultiPartFormDataContent(
                    formData {
                        append(
                            "cover",
                            bytes,
                            Headers.build {
                                append(HttpHeaders.ContentDisposition, "filename=\"cover.$endung\"")
                                append(HttpHeaders.ContentType, typ)
                            },
                        )
                    },
                ),
            )
        }.geprueft()
    }

    /**
     * `GET /api/search/books?provider=&title=&author=`: ABS fragt den Anbieter selbst an. Parameter URL-kodiert
     * mit %20 für Leerzeichen, ohne `id` (sonst filtert ABS nach dem Item). Ein Nicht-Array (Fehlerobjekt) zählt als
     * leer; Einträge, die keine Objekte sind oder sich nicht lesen lassen (Google liefert `null`), fallen weg.
     */
    suspend fun suchen(token: String, anbieter: String, titel: String, autor: String): List<AbsTreffer> {
        val antwort = http.get("$basis/api/search/books") {
            bearerAuth(token)
            // Selbst kodiert (Leerzeichen als %20, `+` als %2B): `parameter` schriebe Leerzeichen als `+`.
            url {
                encodedParameters.append("provider", anbieter.encodeURLParameter())
                encodedParameters.append("title", titel.encodeURLParameter())
                encodedParameters.append("author", autor.encodeURLParameter())
            }
        }.geprueft().body<JsonElement>()
        val liste = antwort as? JsonArray ?: return emptyList()
        return liste.mapNotNull { e ->
            if (e !is JsonObject) return@mapNotNull null
            try {
                LiberJson.decodeFromJsonElement(AbsTreffer.serializer(), e)
            } catch (_: SerializationException) {
                // Falscher Typ in einem Feld (etwa eine Zahl als Titel): nur dieser Treffer fällt weg.
                null
            }
        }
    }

    /**
     * `DELETE /api/items/{id}` **ohne** Query-Parameter: ABS entfernt nur den Datenbankeintrag.
     * Nie `hard=1` – das löschte auch die Dateien (`LibraryItemController.delete`, ABS 2.38.0).
     */
    suspend fun eintragEntfernen(token: String, id: String) {
        http.delete("$basis/api/items/$id") { bearerAuth(token) }.geprueft()
    }
}

/**
 * Rechte je Token, [dauerMs] lang gecacht (ein `authorize` statt eines pro Aufruf). ABS prüft bei jeder
 * Aktion selbst noch einmal; verweigert es (403), vergisst die Verwaltungsroute den Eintrag ([vergessen]).
 * Höchstens [maxEintraege] Tokens; darüber fällt der am längsten nicht genutzte heraus (LRU), damit viele
 * gültige Tokens den Speicher nicht füllen.
 */
class RechteCache(
    private val abs: AbsVerwaltung,
    private val dauerMs: Long = 60_000,
    private val uhr: () -> Long = System::currentTimeMillis,
    private val maxEintraege: Int = 500,
) {
    /** Zugriffsreihenfolge (`accessOrder`): der älteste Eintrag steht vorn. Nur unter `synchronized(eintraege)`. */
    private val eintraege = object : LinkedHashMap<String, Pair<AbsRechte, Long>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<AbsRechte, Long>>): Boolean =
            size > maxEintraege
    }

    internal fun groesse(): Int = synchronized(eintraege) { eintraege.size }

    suspend fun von(token: String): AbsRechte {
        val jetzt = uhr()
        synchronized(eintraege) { eintraege[token] }?.let { (rechte, bis) -> if (bis > jetzt) return rechte }
        // ABS-Aufruf ausserhalb der Sperre.
        val rechte = abs.rechte(token)
        synchronized(eintraege) { eintraege[token] = rechte to (jetzt + dauerMs) }
        return rechte
    }

    fun vergessen(token: String) {
        synchronized(eintraege) { eintraege.remove(token) }
    }
}
