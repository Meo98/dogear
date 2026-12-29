package app.liber.server.verwaltung.anbieter

import app.liber.server.SERVER_VERSION
import app.liber.server.bibliothek.lesen.MAX_ASIN
import app.liber.server.bibliothek.lesen.MAX_BESCHREIBUNG
import app.liber.server.bibliothek.lesen.MAX_FOLGE
import app.liber.server.bibliothek.lesen.MAX_ISBN
import app.liber.server.bibliothek.lesen.MAX_JAHR
import app.liber.server.bibliothek.lesen.MAX_NAME
import app.liber.server.bibliothek.lesen.MAX_NAMEN
import app.liber.server.bibliothek.lesen.MAX_TITEL
import app.liber.server.bibliothek.lesen.feld
import app.liber.server.verwaltung.htmlZuText
import app.liber.server.verwaltung.vorschauErlaubt
import app.liber.shared.LiberJson
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream

/** 502, wenn ein Anbieter nicht erreichbar ist oder Unbrauchbares liefert. */
internal const val ANBIETER_WEG = "Anbieter gerade nicht erreichbar"

/** 503, solange ein Anbieter nach 429/403 pausiert (Entscheid 17). */
internal const val ANBIETER_BREMST = "Anbieter bremst – bitte später noch einmal"

/** User-Agent aller Anbieter-Abfragen (Entscheid 17): Name, Version, Projektseite; keine Kontaktdaten. */
internal val ANBIETER_USER_AGENT = "Liber/$SERVER_VERSION (+https://github.com/Meo98/liber)"

/** Gesamtzeit einer Anbieter-Abfrage. */
internal const val ANBIETER_ZEITLIMIT_MS = 10_000L

/** Grösste Antwort eines Anbieters, gezählt beim Lesen. */
internal const val MAX_ANBIETER_BYTES = 2L * 1024 * 1024

/** Höchstens so viele Treffer je Abfrage. */
internal const val MAX_TREFFER = 20

/** Längste Cover-URL, die ein Treffer mitbringen darf. */
private const val MAX_COVER_URL = 2048

/**
 * Ein Treffer eines Metadaten-Anbieters, so wie Liber ihn zeigt und übernimmt. [beschreibung] ist Text
 * (aus dem HTML des Anbieters über [htmlZuText]), nie HTML. [coverSpeicherbar] ist false, wenn das Cover nur
 * gezeigt, aber nie gespeichert werden darf (iTunes).
 */
@Serializable
data class AnbieterTreffer(
    val titel: String,
    val untertitel: String? = null,
    val autoren: List<String> = emptyList(),
    val sprecher: List<String> = emptyList(),
    val jahr: String? = null,
    val beschreibung: String? = null,
    val isbn: String? = null,
    val asin: String? = null,
    val reihe: String? = null,
    val reihenNummer: String? = null,
    val coverUrl: String? = null,
    val coverSpeicherbar: Boolean = true,
) {
    /**
     * Bereinigt und begrenzt wie die Felder aus den Dateien (E8): Steuer- und Bidi-Zeichen raus, Längen und
     * Anzahl Namen gekappt. Eine Cover-URL bleibt nur, wenn die Vorschau sie überhaupt abrufen dürfte.
     */
    fun gekappt(): AnbieterTreffer = AnbieterTreffer(
        titel = feld(titel, MAX_TITEL).orEmpty(),
        untertitel = feld(untertitel, MAX_TITEL),
        autoren = namen(autoren),
        sprecher = namen(sprecher),
        jahr = feld(jahr, MAX_JAHR),
        beschreibung = feld(beschreibung, MAX_BESCHREIBUNG, mehrzeilig = true),
        isbn = feld(isbn, MAX_ISBN),
        asin = feld(asin, MAX_ASIN),
        reihe = feld(reihe, MAX_NAME),
        reihenNummer = feld(reihenNummer, MAX_FOLGE),
        coverUrl = coverUrl?.takeIf { it.length <= MAX_COVER_URL && vorschauErlaubt(it) },
        coverSpeicherbar = coverSpeicherbar,
    )

    private fun namen(liste: List<String>): List<String> =
        liste.asSequence().take(MAX_NAMEN * 4).mapNotNull { feld(it, MAX_NAME) }.distinct().take(MAX_NAMEN).toList()
}

/** Ein Metadaten-Anbieter; [name] ist `openlibrary`, `google`, `audible` oder `itunes`. */
interface Anbieter {
    val name: String

    /** Eine einzelne, vom Benutzer ausgelöste Suche; [autor] darf leer sein. */
    suspend fun suchen(titel: String, autor: String): List<AnbieterTreffer>
}

/**
 * Ein Anbieter antwortete nicht brauchbar: HTTP-[status] ausserhalb 2xx, sonst null (Netz, Zeitlimit, zu gross,
 * kein JSON). Trägt bewusst keine Meldung und keine Ursache, damit weder URL noch Key in ein Log geraten.
 * [retryAfter] ist der rohe `Retry-After`-Kopf einer 429/403-Antwort (gekürzt).
 */
class AnbieterFehler(val status: Int?, val retryAfter: String? = null) : Exception()

/**
 * HTTP-Client für die Anbieter: folgt keiner Weiterleitung, 10 s je Anfrage, 5 s Verbindungsaufbau und
 * Funkstille, eigener User-Agent ([ANBIETER_USER_AGENT]). [engine] nur für Tests.
 */
fun anbieterHttp(engine: HttpClientEngine? = null): HttpClient {
    val konfig: HttpClientConfig<*>.() -> Unit = {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) {
            requestTimeoutMillis = ANBIETER_ZEITLIMIT_MS
            connectTimeoutMillis = 5_000
            socketTimeoutMillis = 5_000
        }
        install(UserAgent) { agent = ANBIETER_USER_AGENT }
    }
    return if (engine == null) HttpClient(CIO, konfig) else HttpClient(engine, konfig)
}

/**
 * Ruft [url] ab und gibt das JSON-Objekt der Antwort zurück. Alles andere als 2xx, mehr als
 * [MAX_ANBIETER_BYTES], kein JSON oder kein Objekt wird zu [AnbieterFehler]. Fehlertexte des Anbieters
 * werden nie gelesen.
 */
internal suspend fun jsonHolen(http: HttpClient, url: String, anfrage: HttpRequestBuilder.() -> Unit): JsonObject {
    val bytes = http.prepareGet(url) {
        header(HttpHeaders.Accept, "application/json")
        anfrage()
    }.execute { antwort ->
        val status = antwort.status.value
        if (status !in 200..299) {
            throw AnbieterFehler(status, antwort.headers[HttpHeaders.RetryAfter]?.take(64))
        }
        val laenge = antwort.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (laenge != null && laenge > MAX_ANBIETER_BYTES) throw AnbieterFehler(null)
        hoechstens(antwort) ?: throw AnbieterFehler(null)
    }
    val element = try {
        LiberJson.parseToJsonElement(bytes.toString(Charsets.UTF_8))
    } catch (_: Exception) {
        throw AnbieterFehler(null)
    }
    return element as? JsonObject ?: throw AnbieterFehler(null)
}

/** Liest den Body, solange er höchstens [MAX_ANBIETER_BYTES] hat; sonst null beim ersten Byte darüber. */
private suspend fun hoechstens(antwort: HttpResponse): ByteArray? {
    val kanal = antwort.bodyAsChannel()
    val aus = ByteArrayOutputStream()
    val puffer = ByteArray(64 * 1024)
    var gelesen = 0L
    while (true) {
        val n = kanal.readAvailable(puffer, 0, puffer.size)
        if (n == -1) break
        gelesen += n
        if (gelesen > MAX_ANBIETER_BYTES) return null
        aus.write(puffer, 0, n)
    }
    return aus.toByteArray()
}

// --- Nachsichtiges Lesen: Anbieter ändern ihr JSON ohne Ankündigung ---

/** Text eines einfachen Werts (auch Zahlen); null für fehlend, `null`, Objekte und Listen. */
internal fun JsonElement?.text(): String? =
    (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf { it.isNotBlank() }

internal fun JsonElement?.objekt(): JsonObject? = this as? JsonObject

/** Elemente einer Liste; ein einzelner Wert gilt als Liste mit einem Element. */
internal fun JsonElement?.liste(): List<JsonElement> = when (this) {
    null, is JsonNull -> emptyList()
    is JsonArray -> this
    else -> listOf(this)
}

/** Texte einer Liste (oder eines einzelnen Texts). */
internal fun JsonElement?.texte(): List<String> = liste().mapNotNull { it.text() }

/** Die erste vierstellige Jahreszahl in [text] (`2019-04-02`, `2018-03-01T08:00:00Z`, `2014`). */
internal fun jahrAus(text: String?): String? = text?.let { JAHR.find(it)?.value }

private val JAHR = Regex("\\d{4}")

/** Beschreibung als Text; HTML des Anbieters über [htmlZuText]. */
internal fun beschreibungAus(html: String?): String? = html?.let(::htmlZuText)?.takeIf { it.isNotBlank() }

/** Gekappte Treffer mit Titel, höchstens [MAX_TREFFER]. */
internal fun Sequence<AnbieterTreffer>.fertig(): List<AnbieterTreffer> =
    map { it.gekappt() }.filter { it.titel.isNotEmpty() }.take(MAX_TREFFER).toList()
