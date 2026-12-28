package app.liber.server.backend

import app.liber.server.abs.AbsClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Ein Audiobookshelf im Speicher für Tests (nie das Live-ABS): Benutzer je Token, Items mit Titel,
 * Fortschritt je (Benutzer, Item). `PATCH /api/me/progress/{id}` auf ein unbekanntes Item antwortet 404
 * wie ABS 2.38 (`User.createUpdateMediaProgressFromPayload`). [patches] hält (Token, Item, Body) fest.
 */
class FakeAbs(
    /** Token → (Benutzer-ID, Name). */
    private val benutzer: Map<String, Pair<String, String>>,
    /** Item-ID → Titel. */
    private val items: Map<String, String>,
    /** Item-ID → absoluter Pfad der E-Book-Datei (`media.ebookFile.metadata.path`). */
    private val ebookPfade: Map<String, String> = emptyMap(),
) {
    /** (Benutzer-ID, Item-ID) → Fortschritt als ABS-JSON. */
    val fortschritt = ConcurrentHashMap<Pair<String, String>, JsonObject>()
    val patches = CopyOnWriteArrayList<Triple<String, String, JsonObject>>()
    val anfragen = CopyOnWriteArrayList<Pair<String, String>>()

    /** Antwortet jedes PATCH mit diesem Status statt zu speichern (z. B. 500 = ABS kaputt). */
    @Volatile var patchStatus: HttpStatusCode? = null

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun item(id: String): String {
        val datei = ebookPfade[id]?.let { ""","ebookFile":{"metadata":{"path":"$it"}}""" }.orEmpty()
        val spur = """"tracks":[{"index":1,"duration":3.0,"title":"01.mp3","contentUrl":"/api/items/$id/file/77","mimeType":"audio/mpeg"}]"""
        return """{"id":"$id","addedAt":1,"media":{"metadata":{"title":"${items.getValue(id)}","authorName":"ABS Autor"},""" +
            """"ebookFormat":"epub"$datei,$spur}}"""
    }

    /** Bytes, die ABS für Datei, Spur und Cover streamt. */
    val inhalt = ByteArray(100) { it.toByte() }

    val client = AbsClient(
        "http://abs.test",
        AbsClient.httpClient(
            MockEngine { req ->
                val token = req.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ").orEmpty()
                val pfad = req.url.encodedPath
                anfragen += token to "${req.method.value} $pfad"
                val (uid, name) = benutzer[token] ?: return@MockEngine respond("", HttpStatusCode.Unauthorized)
                val eigene = fortschritt.filterKeys { it.first == uid }
                when {
                    pfad == "/api/me" -> respond(
                        """{"id":"$uid","username":"$name","mediaProgress":[${eigene.values.joinToString(",")}]}""",
                        HttpStatusCode.OK, json,
                    )
                    pfad == "/api/libraries" -> respond(
                        """{"libraries":[{"id":"lib","name":"Bücher","mediaType":"book","folders":[]}]}""", HttpStatusCode.OK, json,
                    )
                    pfad == "/api/libraries/lib/items" ->
                        respond("""{"results":[${items.keys.joinToString(",") { item(it) }}]}""", HttpStatusCode.OK, json)
                    pfad == "/api/me/items-in-progress" -> {
                        val offen = eigene.filterValues { it["isFinished"]?.jsonPrimitive?.booleanOrNull != true }
                            .entries.sortedByDescending { it.value["lastUpdate"]!!.jsonPrimitive.content.toLong() }
                            .map { it.key.second }
                        respond("""{"libraryItems":[${offen.joinToString(",") { item(it) }}]}""", HttpStatusCode.OK, json)
                    }
                    pfad == "/api/libraries/lib/scan" && req.method == HttpMethod.Post -> respond("", HttpStatusCode.OK)
                    pfad.matches(Regex("/api/items/[^/]+/(ebook|cover|file/77)")) && pfad.split('/')[3] in items -> {
                        val typ = when {
                            pfad.endsWith("/ebook") -> "application/epub+zip"
                            pfad.endsWith("/cover") -> "image/png"
                            else -> "audio/mpeg"
                        }
                        val range = req.headers[HttpHeaders.Range]
                        if (range == "bytes=0-9") {
                            respond(
                                inhalt.copyOfRange(0, 10), HttpStatusCode.PartialContent,
                                headersOf(HttpHeaders.ContentType to listOf(typ), HttpHeaders.ContentRange to listOf("bytes 0-9/100")),
                            )
                        } else {
                            respond(inhalt, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, typ))
                        }
                    }
                    pfad.startsWith("/api/items/") && pfad.removePrefix("/api/items/") in items ->
                        respond(item(pfad.removePrefix("/api/items/")), HttpStatusCode.OK, json)
                    pfad.startsWith("/api/me/progress/") -> fortschrittAnfrage(req, uid, token, pfad.removePrefix("/api/me/progress/"))
                    else -> respond("", HttpStatusCode.NotFound)
                }
            },
        ),
    )

    private var uhr = 1_000L

    private suspend fun MockRequestHandleScope.fortschrittAnfrage(
        req: HttpRequestData,
        uid: String,
        token: String,
        id: String,
    ) = when (req.method) {
        HttpMethod.Get -> fortschritt[uid to id]?.let { respond(it.toString(), HttpStatusCode.OK, json) }
            ?: respond("", HttpStatusCode.NotFound)
        HttpMethod.Patch -> {
            val body = Json.parseToJsonElement(String(req.body.toByteArray())).jsonObject
            patches += Triple(token, id, body)
            val status = patchStatus
            when {
                status != null -> respond("kaputt", status)
                id !in items -> respond("Library item not found", HttpStatusCode.NotFound)
                else -> {
                    val alt = fortschritt[uid to id] ?: JsonObject(emptyMap())
                    uhr += 1000
                    fortschritt[uid to id] = buildJsonObject {
                        alt.forEach { (k, v) -> put(k, v) }
                        body.forEach { (k, v) -> put(k, v) }
                        put("libraryItemId", id)
                        put("lastUpdate", uhr)
                        if (body["progress"] == null && body["ebookProgress"]?.jsonPrimitive?.doubleOrNull != null) {
                            put("progress", JsonPrimitive(0.0))
                        }
                    }
                    respond("", HttpStatusCode.OK)
                }
            }
        }
        else -> respond("", HttpStatusCode.MethodNotAllowed)
    }
}
