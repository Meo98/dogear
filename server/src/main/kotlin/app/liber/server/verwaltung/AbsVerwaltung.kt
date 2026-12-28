package app.liber.server.verwaltung

import app.liber.server.abs.AbsAuthorize
import app.liber.server.abs.AbsFehler
import app.liber.server.abs.AbsItem
import app.liber.server.abs.geprueft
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
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap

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
 */
class RechteCache(
    private val abs: AbsVerwaltung,
    private val dauerMs: Long = 60_000,
    private val uhr: () -> Long = System::currentTimeMillis,
) {
    private val eintraege = ConcurrentHashMap<String, Pair<AbsRechte, Long>>()

    suspend fun von(token: String): AbsRechte {
        val jetzt = uhr()
        eintraege[token]?.let { (rechte, bis) -> if (bis > jetzt) return rechte }
        val rechte = abs.rechte(token)
        if (eintraege.size > 1000) eintraege.entries.removeIf { it.value.second <= jetzt }
        eintraege[token] = rechte to (jetzt + dauerMs)
        return rechte
    }

    fun vergessen(token: String) {
        eintraege.remove(token)
    }
}
