package app.dogear.app.daten

import app.dogear.shared.Anfrage
import app.dogear.shared.AnfordernAnfrage
import app.dogear.shared.Angebot
import app.dogear.shared.AnmeldeAnfrage
import app.dogear.shared.Art
import app.dogear.shared.Suchergebnis
import app.dogear.shared.AnmeldeAntwort
import app.dogear.shared.BuchDetail
import app.dogear.shared.BuchKurz
import app.dogear.shared.DogearJson
import app.dogear.shared.ComicInhalt
import app.dogear.shared.FalscheVersion
import app.dogear.shared.Fehler
import app.dogear.shared.Fortschritt
import app.dogear.shared.GenreAuswahl
import app.dogear.shared.GenreWahl
import app.dogear.shared.Vorschlaege
import app.dogear.shared.VerlaufEintrag
import app.dogear.shared.FortschrittSetzen
import app.dogear.shared.HoerbuchInhalt
import app.dogear.app.daten.sync.FortschrittServer
import app.dogear.app.offline.Beginn
import app.dogear.app.offline.DownloadQuelle
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.timeout
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.prepareGet
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentLength
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.jvm.javaio.copyTo
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.io.OutputStream
import kotlin.coroutines.cancellation.CancellationException

sealed class ApiFehler(meldung: String) : Exception(meldung) {
    object AnmeldungAbgelaufen : ApiFehler("Anmeldung abgelaufen")
    object NichtErreichbar : ApiFehler("Server nicht erreichbar")
    data class Server(val meldung: String) : ApiFehler(meldung)

    /** 409 beim Anfordern: das Buch liegt schon in der Bibliothek. */
    data class SchonVorhanden(val buchId: String) : ApiFehler("Schon in deiner Bibliothek")
}

fun neuerHttpClient(engine: HttpClientEngine? = null): HttpClient {
    val konfig: io.ktor.client.HttpClientConfig<*>.() -> Unit = {
        install(ContentNegotiation) { json(DogearJson) }
        // Ohne Vorgaben: nur Aufrufe mit eigenem `timeout { }` ändern die Engine-Limits.
        install(HttpTimeout)
        expectSuccess = false
    }
    return if (engine == null) HttpClient(OkHttp, konfig) else HttpClient(engine, konfig)
}

/** Dünner Client für die Dogear-API. Bei 401 wird die Sitzung beendet. */
class ServerApi(private val http: HttpClient, private val sitzung: Sitzung) : FortschrittServer, DownloadQuelle {

    /** Anmeldung vor bestehender Sitzung: URL kommt aus der Maske, 401 heisst falsche Zugangsdaten. */
    suspend fun anmelden(serverUrl: String, benutzer: String, passwort: String): AnmeldeAntwort {
        val antwort = aufruf {
            http.post(basis(serverUrl) + "/api/anmelden") {
                contentType(ContentType.Application.Json)
                setBody(AnmeldeAnfrage(benutzer, passwort))
            }
        }
        if (antwort.status == HttpStatusCode.Unauthorized) {
            throw ApiFehler.Server(meldung(antwort) ?: "Benutzername oder Passwort falsch")
        }
        return lesen(pruefen(antwort))
    }

    suspend fun bibliothek(typ: String? = null): List<BuchKurz> =
        lesen(angemeldet("/api/bibliothek" + if (typ != null) "?typ=$typ" else ""))

    suspend fun weiter(): List<BuchKurz> = lesen(angemeldet("/api/weiter"))

    override suspend fun buch(id: String): BuchDetail = lesen(angemeldet("/api/buch/$id"))

    /** Löscht das Buch samt Dateien aus der Bibliothek (der Server prüft das Löschrecht in ABS). */
    suspend fun buchLoeschen(id: String) {
        angemeldet("/api/buch/$id", methode = "DELETE")
    }

    /** «Falsches Buch»: sperrt das geladene Release, löscht das Buch; liefert, wo eine andere Version zu wählen ist. */
    suspend fun falschesBuch(id: String): FalscheVersion = lesen(angemeldet("/api/buch/$id/falsch", methode = "POST"))

    override suspend fun fortschritt(id: String): Fortschritt? {
        val antwort = angemeldet("/api/buch/$id/fortschritt")
        return if (antwort.status == HttpStatusCode.NoContent) null else lesen(antwort)
    }

    override suspend fun fortschrittSetzen(id: String, f: FortschrittSetzen) {
        angemeldet("/api/buch/$id/fortschritt", methode = "PUT") {
            contentType(ContentType.Application.Json)
            setBody(f)
        }
    }

    override suspend fun comicInhalt(id: String): ComicInhalt = lesen(angemeldet("/api/buch/$id/comic"))

    override suspend fun hoerbuch(id: String): HoerbuchInhalt = lesen(angemeldet("/api/buch/$id/hoerbuch"))

    /** Adresse der Audiodatei Nr. [index]; der Player holt sie selbst (mit [authHeader]). */
    suspend fun spurUrl(id: String, index: Int): String = "${serverUrl()}/api/buch/$id/spur/$index"

    suspend fun seitenUrl(id: String, index: Int, groesse: String = "gross"): String =
        "${serverUrl()}/api/buch/$id/comic/seite/$index?groesse=$groesse"

    /**
     * Lädt die Buchdatei gestreamt (nicht ganz in den Speicher). [ab] > 0 setzt per HTTP-Range fort;
     * [ziel] erfährt, ab welchem Byte der Server wirklich liefert, und gibt den Strom dafür zurück.
     */
    override suspend fun dateiLaden(id: String, ab: Long, ziel: (Beginn) -> OutputStream) =
        streamen("/api/buch/$id/datei", ab, ziel)

    /** Comic-Seite Nr. [index] in voller Grösse. */
    override suspend fun seiteLaden(id: String, index: Int, ziel: OutputStream) =
        streamen("/api/buch/$id/comic/seite/$index?groesse=gross", 0) { ziel }

    /** Audiodatei Nr. [index] eines Hörbuchs; [ab] wie bei [dateiLaden]. */
    override suspend fun spurLaden(id: String, index: Int, ab: Long, ziel: (Beginn) -> OutputStream) =
        streamen("/api/buch/$id/spur/$index", ab, ziel)

    override suspend fun coverLaden(id: String, ziel: OutputStream) = streamen("/api/buch/$id/cover", 0) { ziel }

    /**
     * Gemeinsamer Streaming-Weg aller Ladefunktionen. 401 beendet die Sitzung wie bei jeder anderen
     * Anfrage. Ein Schreibfehler am Ziel (z. B. volle Platte) bleibt eine [IOException] und wird
     * nicht zu [ApiFehler.NichtErreichbar]. Passt die Antwort auf ein Fortsetzen nicht (416, falscher
     * Bereich), wird einmal ohne Range von vorn geladen.
     */
    private suspend fun streamen(pfad: String, ab: Long, ziel: (Beginn) -> OutputStream) {
        val z = zustand()
        val url = basis(z.serverUrl) + pfad
        var vonVorn = false
        try {
            aufruf {
                http.prepareGet(url) {
                    header(HttpHeaders.Authorization, "Bearer ${z.token}")
                    if (ab > 0) header(HttpHeaders.Range, "bytes=$ab-")
                }.execute { antwort ->
                    abgelaufenPruefen(antwort)
                    if (ab > 0 && antwort.status == HttpStatusCode.RequestedRangeNotSatisfiable) {
                        vonVorn = true
                        return@execute antwort
                    }
                    pruefen(antwort)
                    val beginn = beginn(antwort, ab)
                    if (beginn == null) {
                        vonVorn = true
                        return@execute antwort
                    }
                    antwort.bodyAsChannel().copyTo(ZielStrom(ziel(beginn)))
                    antwort
                }
            }
        } catch (e: ZielFehler) {
            throw e.ursache
        }
        if (vonVorn) streamen(pfad, 0, ziel)
    }

    /**
     * Wo die Antwort beginnt: 200 = von vorn; 206 nur, wenn `Content-Range` genau bei [ab] beginnt,
     * bis zum Ende reicht und zur `Content-Length` passt. Sonst null (von vorn laden).
     */
    private fun beginn(antwort: HttpResponse, ab: Long): Beginn? {
        val laenge = antwort.contentLength()
        if (antwort.status != HttpStatusCode.PartialContent) return Beginn(0, laenge)
        val treffer = BEREICH.matchEntire(antwort.headers[HttpHeaders.ContentRange]?.trim() ?: "") ?: return null
        val start = treffer.groupValues[1].toLong()
        val ende = treffer.groupValues[2].toLong()
        val gesamt = treffer.groupValues[3].toLongOrNull()
        if (start != ab || ende < start) return null
        if (laenge != null && laenge != ende - start + 1) return null
        if (gesamt != null && ende != gesamt - 1) return null
        return Beginn(ab, gesamt ?: (ende + 1))
    }

    /** Verpackt Schreibfehler, damit [aufruf] sie nicht als Netzfehler deutet. */
    private class ZielFehler(val ursache: IOException) : RuntimeException(ursache)

    private class ZielStrom(private val ziel: OutputStream) : OutputStream() {
        private inline fun <T> schuetzen(block: () -> T): T =
            try {
                block()
            } catch (e: IOException) {
                throw ZielFehler(e)
            }

        override fun write(b: Int) = schuetzen { ziel.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) = schuetzen { ziel.write(b, off, len) }
        override fun flush() = schuetzen { ziel.flush() }
    }

    suspend fun suche(text: String): Suchergebnis =
        lesen(angemeldet("/api/suche?q=${text.encodeURLParameter()}"))

    /** Release-Suche über Indexer: dauert teils über eine Minute, daher [LANGE_SUCHE]. */
    suspend fun angebote(quelleId: String, art: Art): List<Angebot> =
        lesen(angemeldet("/api/quelle/angebote?quelleId=${quelleId.encodeURLParameter()}&art=${art.name}") {
            langeWarten()
        })

    /** Ohne `angebotId` sucht der Server die Releases ggf. neu, daher ebenfalls [LANGE_SUCHE]. */
    suspend fun anfordern(a: AnfordernAnfrage): Anfrage =
        lesen(angemeldet("/api/anfragen", methode = "POST") {
            langeWarten()
            contentType(ContentType.Application.Json)
            setBody(a)
        })

    /** Vorschlagsreihen der Startseite; kalt berechnet der Server im Hintergrund und antwortet mit Hinweis. */
    suspend fun vorschlaege(): Vorschlaege = lesen(angemeldet("/api/vorschlaege"))

    /** Leseverlauf: zuletzt gelesene/gehörte und abgeschlossene Bücher. */
    suspend fun verlauf(): List<VerlaufEintrag> = lesen(angemeldet("/api/verlauf"))

    suspend fun genres(): List<GenreWahl> = lesen(angemeldet("/api/genres"))

    /** Lieblingsgenres ersetzen: Katalog-Schlüssel in Rangfolge, höchstens 8. */
    suspend fun genresSetzen(schluessel: List<String>) {
        angemeldet("/api/genres", methode = "PUT") {
            contentType(ContentType.Application.Json)
            setBody(GenreAuswahl(schluessel))
        }
    }

    suspend fun anfragen(): List<Anfrage> = lesen(angemeldet("/api/anfragen"))

    suspend fun nochmals(id: Long): Anfrage = lesen(angemeldet("/api/anfragen/$id/nochmals", methode = "POST"))

    /** Cover eines Suchfunds: [pfad] ist der serverrelative `Fund.coverUrl`; Ladung mit [authHeader]. */
    suspend fun quelleCoverUrl(pfad: String): String = serverUrl() + pfad

    suspend fun coverUrl(id: String): String = "${serverUrl()}/api/buch/$id/cover"

    /** Header für Bild- und Datei-Ladevorgänge ausserhalb dieses Clients. */
    suspend fun authHeader(): Pair<String, String> = HttpHeaders.Authorization to "Bearer ${zustand().token}"

    private suspend fun zustand(): SitzungZustand =
        sitzung.zustand.first() ?: throw ApiFehler.AnmeldungAbgelaufen

    private suspend fun serverUrl(): String = basis(zustand().serverUrl)

    /** Server-Adresse bereinigen; ohne http(s)://Host wäre jede Anfrage sinnlos. */
    private fun basis(url: String): String {
        val u = url.trim().trimEnd('/')
        if (!ADRESSE.matches(u)) throw ApiFehler.Server("Adresse ungültig")
        return u
    }

    private companion object {
        /** `Content-Range: bytes <start>-<ende>/<gesamt|*>` */
        val BEREICH = Regex("^bytes (\\d+)-(\\d+)/(\\d+|\\*)$")

        val ADRESSE = Regex("^https?://[^/\\s]+(/\\S*)?$", RegexOption.IGNORE_CASE)

        /** Zeitlimit für Release-Suchen (OkHttp-Vorgabe wären 10 s). */
        const val LANGE_SUCHE = 150_000L

        /** 502, 503, 504: Server hinter dem Proxy nicht erreichbar. */
        val GATEWAY_FEHLER = 502..504
    }

    private fun HttpRequestBuilder.langeWarten() = timeout {
        requestTimeoutMillis = LANGE_SUCHE
        socketTimeoutMillis = LANGE_SUCHE
    }

    private suspend fun angemeldet(
        pfad: String,
        methode: String = "GET",
        block: HttpRequestBuilder.() -> Unit = {},
    ): HttpResponse {
        val z = zustand()
        val url = basis(z.serverUrl) + pfad
        val antwort = aufruf {
            val b: HttpRequestBuilder.() -> Unit = {
                header(HttpHeaders.Authorization, "Bearer ${z.token}")
                block()
            }
            when (methode) {
                "PUT" -> http.put(url, b)
                "POST" -> http.post(url, b)
                "DELETE" -> http.delete(url, b)
                else -> http.get(url, b)
            }
        }
        abgelaufenPruefen(antwort)
        return pruefen(antwort)
    }

    /** 401 auf einer angemeldeten Anfrage: Sitzung beenden, zurück zur Anmeldung. */
    private suspend fun abgelaufenPruefen(antwort: HttpResponse) {
        if (antwort.status == HttpStatusCode.Unauthorized) {
            sitzung.abmelden()
            throw ApiFehler.AnmeldungAbgelaufen
        }
    }

    private suspend fun aufruf(block: suspend () -> HttpResponse): HttpResponse =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw ApiFehler.NichtErreichbar
        } catch (e: IllegalArgumentException) {
            // Ktor: URL ohne Schema o. ä. (URLParserException ist eine IllegalStateException)
            throw ApiFehler.Server("Adresse ungültig")
        } catch (e: IllegalStateException) {
            throw ApiFehler.Server("Adresse ungültig")
        }

    /** Antwort-Body lesen; HTML oder kaputtes JSON wird zu einem Fehler statt zum Absturz. */
    private suspend inline fun <reified T> lesen(antwort: HttpResponse): T =
        try {
            antwort.body()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // SerializationException, NoTransformationFoundException, JsonConvertException
            throw ApiFehler.Server("Unerwartete Antwort vom Server")
        }

    private suspend fun pruefen(antwort: HttpResponse): HttpResponse {
        if (antwort.status.value in 200..299) return antwort
        val fehler = fehler(antwort)
        // Gateway-Fehler ohne eigene Dogear-Meldung (HTML-Seite oder leer vom Proxy): der Dogear-Server ist
        // nicht erreichbar – wie offline behandeln, damit Fortschritt lokal bleibt und Downloads es später
        // nochmals versuchen. Eine Meldung des Dogear-Servers selbst (z. B. ABS antwortet nicht) bleibt sichtbar.
        if (antwort.status.value in GATEWAY_FEHLER && fehler == null) throw ApiFehler.NichtErreichbar
        val vorhandenId = fehler?.buchId
        if (antwort.status == HttpStatusCode.Conflict && vorhandenId != null) throw ApiFehler.SchonVorhanden(vorhandenId)
        throw ApiFehler.Server(fehler?.meldung ?: "Fehler ${antwort.status.value}")
    }

    private suspend fun meldung(antwort: HttpResponse): String? = fehler(antwort)?.meldung

    private suspend fun fehler(antwort: HttpResponse): Fehler? =
        try {
            antwort.body<Fehler>()
        } catch (e: Exception) {
            null
        }
}
