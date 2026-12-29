package app.liber.app.daten

import app.liber.shared.Anfrage
import app.liber.shared.AnfordernAnfrage
import app.liber.shared.Angebot
import app.liber.shared.AnmeldeAnfrage
import app.liber.shared.Art
import app.liber.shared.Suchergebnis
import app.liber.shared.AnmeldeAntwort
import app.liber.shared.BuchDetail
import app.liber.shared.BuchKurz
import app.liber.shared.LiberJson
import app.liber.shared.ComicInhalt
import app.liber.shared.FalscheVersion
import app.liber.shared.Fehler
import app.liber.shared.Fortschritt
import app.liber.shared.GenreAuswahl
import app.liber.shared.GenreWahl
import app.liber.shared.Vorschlaege
import app.liber.shared.VerlaufEintrag
import app.liber.shared.FortschrittSetzen
import app.liber.shared.Geraet
import app.liber.shared.IgnoriertInfo
import app.liber.shared.KontoAendern
import app.liber.shared.KontoAnlegen
import app.liber.shared.KontoInfo
import app.liber.shared.PasswortAendern
import app.liber.shared.PasswortSetzen
import app.liber.shared.HoerbuchInhalt
import app.liber.shared.EntfernGrund
import app.liber.shared.MetadatenAendern
import app.liber.shared.MetadatenStand
import app.liber.shared.Treffer
import app.liber.shared.TrefferUebernehmen
import app.liber.shared.VerwaltungUebersicht
import app.liber.shared.VerwaltungsRechte
import app.liber.app.daten.sync.FortschrittServer
import app.liber.app.offline.Beginn
import app.liber.app.offline.DownloadQuelle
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
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.encodeURLParameter
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.jvm.javaio.copyTo
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.io.OutputStream
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlin.coroutines.cancellation.CancellationException

sealed class ApiFehler(meldung: String) : Exception(meldung) {
    object AnmeldungAbgelaufen : ApiFehler("Anmeldung abgelaufen")
    object NichtErreichbar : ApiFehler("Server nicht erreichbar")
    /**
     * `status`: HTTP-Status der Antwort, falls der Fehler von einer kam (z. B. 403, 409); null bei eigenen Fehlern.
     * `retryAfterS`: nur bei 429, Sekunden aus `Retry-After` bis ein neuer Versuch Sinn hat; null ohne lesbaren Header.
     */
    data class Server(val meldung: String, val status: Int? = null, val retryAfterS: Long? = null) : ApiFehler(meldung)

    /** 409 beim Anfordern: das Buch liegt schon in der Bibliothek. */
    data class SchonVorhanden(val buchId: String) : ApiFehler("Schon in deiner Bibliothek")
}

fun neuerHttpClient(engine: HttpClientEngine? = null): HttpClient {
    val konfig: io.ktor.client.HttpClientConfig<*>.() -> Unit = {
        install(ContentNegotiation) { json(LiberJson) }
        // Ohne Vorgaben: nur Aufrufe mit eigenem `timeout { }` ändern die Engine-Limits.
        install(HttpTimeout)
        expectSuccess = false
    }
    return if (engine == null) HttpClient(OkHttp, konfig) else HttpClient(engine, konfig)
}

/**
 * Dünner Client für die Liber-API. Bei 401 wird die Sitzung beendet. Jede erfolgreiche Antwort
 * aktualisiert den [uhrversatz] ihres Servers (aus dem `Date`-Header, Geräteuhr [uhr]).
 * [geraetName] geht bei der Anmeldung als `User-Agent` mit: unter eigenen Konten heisst das Gerät in der
 * Geräteliste so (Entscheid 4); null = Vorgabe des HTTP-Clients.
 */
class ServerApi(
    private val http: HttpClient,
    private val sitzung: Sitzung,
    private val uhrversatz: Uhrversatz = Uhrversatz(),
    private val geraetName: String? = null,
    private val uhr: () -> Long = System::currentTimeMillis,
) : FortschrittServer, DownloadQuelle {

    /** Anmeldung vor bestehender Sitzung: URL kommt aus der Maske, 401 heisst falsche Zugangsdaten. */
    suspend fun anmelden(serverUrl: String, benutzer: String, passwort: String): AnmeldeAntwort {
        val antwort = aufruf {
            http.post(basis(serverUrl) + "/api/anmelden") {
                if (geraetName != null) header(HttpHeaders.UserAgent, geraetName)
                contentType(ContentType.Application.Json)
                setBody(AnmeldeAnfrage(benutzer, passwort))
            }
        }
        if (antwort.status == HttpStatusCode.Unauthorized) {
            throw ApiFehler.Server(meldung(antwort) ?: "Benutzername oder Passwort falsch")
        }
        return lesen(pruefen(antwort).also { versatzMerken(serverUrl, it) })
    }

    /**
     * Widerruft den Token dieser Sitzung beim Server (unter ABS ohne Wirkung). Best effort: jeder Fehler (kein Netz,
     * 401, 5xx) wird verschluckt, abgemeldet wird lokal trotzdem; kurzes Zeitlimit, damit Abmelden nie hängt.
     * Ohne Sitzung kein Aufruf. Die lokale Sitzung lässt diese Funktion stehen (siehe [abmelden]).
     */
    suspend fun abmelden() {
        try {
            val z = sitzung.zustand.first() ?: return
            http.post(basis(z.serverUrl) + "/api/abmelden") {
                header(HttpHeaders.Authorization, "Bearer ${z.token}")
                timeout {
                    requestTimeoutMillis = ABMELDEN_ZEITLIMIT
                    connectTimeoutMillis = ABMELDEN_ZEITLIMIT
                    socketTimeoutMillis = ABMELDEN_ZEITLIMIT
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Best effort: der Token läuft sonst irgendwann ab bzw. lässt sich unter «Geräte» abmelden.
        }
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
                    versatzMerken(z.serverUrl, antwort)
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

    // Verwaltung (Teil 7): jede Aktion prüft der Server mit den ABS-Rechten des Kontos.

    suspend fun rechte(): VerwaltungsRechte = lesen(angemeldet("/api/verwaltung/rechte"))

    suspend fun uebersicht(): VerwaltungUebersicht = lesen(angemeldet("/api/verwaltung/uebersicht"))

    /** Stösst den Scan aller Buch-Bibliotheken an (202); ABS scannt im Hintergrund. */
    suspend fun scan() {
        angemeldet("/api/verwaltung/scan", methode = "POST")
    }

    /** Entfernt nur den Eintrag in ABS, nie Dateien; der Server prüft den Grund vorher frisch (409 sonst). */
    suspend fun eintragEntfernen(id: String, grund: EntfernGrund) {
        val wert = when (grund) {
            EntfernGrund.FEHLT -> "fehlt"
            EntfernGrund.DOPPELT -> "doppelt"
        }
        angemeldet("/api/verwaltung/eintrag/${segment(id)}?grund=$wert", methode = "DELETE")
    }

    suspend fun metadaten(id: String): MetadatenStand = lesen(angemeldet("/api/verwaltung/buch/${segment(id)}/metadaten"))

    suspend fun metadatenSetzen(id: String, m: MetadatenAendern): MetadatenStand =
        lesen(angemeldet("/api/verwaltung/buch/${segment(id)}/metadaten", methode = "PUT") {
            contentType(ContentType.Application.Json)
            setBody(m)
        })

    /** Rohes Bild als Body (kein Multipart) mit seinem Typ; Grösse und Typ prüft der Server. */
    suspend fun coverHochladen(id: String, bytes: ByteArray, mime: String) {
        val typ = try {
            ContentType.parse(mime)
        } catch (e: Exception) {
            ContentType.Application.OctetStream
        }
        angemeldet("/api/verwaltung/buch/${segment(id)}/cover", methode = "PUT") {
            setBody(ByteArrayContent(bytes, typ))
        }
    }

    /** Treffer eines Metadaten-Anbieters ([app.liber.shared.METADATEN_ANBIETER]). */
    suspend fun treffer(id: String, anbieter: String, titel: String, autor: String): List<Treffer> =
        lesen(angemeldet(
            "/api/verwaltung/buch/${segment(id)}/treffer?anbieter=${anbieter.encodeURLParameter()}" +
                "&titel=${titel.encodeURLParameter()}&autor=${autor.encodeURLParameter()}",
        ))

    suspend fun abgleichen(id: String, t: TrefferUebernehmen): MetadatenStand =
        lesen(angemeldet("/api/verwaltung/buch/${segment(id)}/abgleich", methode = "POST") {
            contentType(ContentType.Application.Json)
            setBody(t)
        })

    /** Ignorierliste (nur unter eigenen Konten, Fähigkeit `ignorierliste`). */
    suspend fun ignoriert(): List<IgnoriertInfo> = lesen(angemeldet("/api/verwaltung/ignoriert"))

    /** Nimmt einen Eintrag der Ignorierliste zurück; der Server stösst danach einen Scan an. */
    suspend fun ignoriertZuruecknehmen(id: Long) {
        angemeldet("/api/verwaltung/ignoriert/$id", methode = "DELETE")
    }

    // Benutzerverwaltung (nur Admins, nur unter eigenen Konten); 409 bei letztem Admin oder vergebenem Namen.

    suspend fun konten(): List<KontoInfo> = lesen(angemeldet("/api/verwaltung/konten"))

    suspend fun kontoAnlegen(k: KontoAnlegen): KontoInfo =
        lesen(angemeldet("/api/verwaltung/konten", methode = "POST") {
            contentType(ContentType.Application.Json)
            setBody(k)
        })

    suspend fun kontoAendern(id: String, k: KontoAendern): KontoInfo =
        lesen(angemeldet("/api/verwaltung/konten/${segment(id)}", methode = "PUT") {
            contentType(ContentType.Application.Json)
            setBody(k)
        })

    /** Ein Admin setzt ein neues Passwort; der Server meldet das Konto dabei überall ab. */
    suspend fun kontoPasswortSetzen(id: String, neu: String) {
        angemeldet("/api/verwaltung/konten/${segment(id)}/passwort", methode = "PUT") {
            contentType(ContentType.Application.Json)
            setBody(PasswortSetzen(neu))
        }
    }

    suspend fun kontoLoeschen(id: String) {
        angemeldet("/api/verwaltung/konten/${segment(id)}", methode = "DELETE")
    }

    // Eigenes Konto (nur unter eigenen Konten, Fähigkeit `konto`).

    suspend fun geraete(): List<Geraet> = lesen(angemeldet("/api/konto/geraete"))

    suspend fun geraetAbmelden(id: String) {
        angemeldet("/api/konto/geraete/${segment(id)}", methode = "DELETE")
    }

    /** Widerruft alle Tokens des Kontos, auch den dieser Sitzung. */
    suspend fun ueberallAbmelden() {
        angemeldet("/api/konto/ueberall-abmelden", methode = "POST")
    }

    /** 403 «Altes Passwort falsch», 422 bei einem ungültigen neuen Passwort (Meldung vom Server). */
    suspend fun passwortAendern(alt: String, neu: String) {
        angemeldet("/api/konto/passwort", methode = "PUT") {
            contentType(ContentType.Application.Json)
            setBody(PasswortAendern(alt, neu))
        }
    }

    /** Vorschau eines Treffer-Covers; der Server holt es nur von den Anbieter-Hosts. Ladung mit [authHeader]. */
    suspend fun trefferCoverUrl(trefferId: String): String =
        "${serverUrl()}/api/verwaltung/treffer/${segment(trefferId)}/cover"

    /** Cover eines Suchfunds: [pfad] ist der serverrelative `Fund.coverUrl`; Ladung mit [authHeader]. */
    suspend fun quelleCoverUrl(pfad: String): String = serverUrl() + pfad

    suspend fun coverUrl(id: String): String = "${serverUrl()}/api/buch/$id/cover"

    /** Header für Bild- und Datei-Ladevorgänge ausserhalb dieses Clients. */
    suspend fun authHeader(): Pair<String, String> = HttpHeaders.Authorization to "Bearer ${zustand().token}"

    /**
     * Ein Pfadsegment kodieren (wie im Web), damit eine ID nie aus ihrem Segment ausbricht. Ein reines
     * Punktsegment wird doppelt kodiert (%252E): es bleibt ein Segment, der Server antwortet 404.
     */
    private fun segment(wert: String): String {
        val t = wert.encodeURLParameter()
        return if (t == "." || t == "..") t.replace(".", "%252E") else t
    }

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

        const val KEINE_BERECHTIGUNG = "Keine Berechtigung"

        /** Abmelden wartet höchstens so lange auf den Server, dann geht es lokal weiter. */
        const val ABMELDEN_ZEITLIMIT = 5_000L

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
        return pruefen(antwort).also { versatzMerken(z.serverUrl, it) }
    }

    /** Nur erfolgreiche Antworten zählen; [Uhrversatz] bereinigt die Adresse selbst. */
    private fun versatzMerken(serverUrl: String, antwort: HttpResponse) =
        uhrversatz.merken(serverUrl, antwort.headers[HttpHeaders.Date], uhr())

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
        // Gateway-Fehler ohne eigene Liber-Meldung (HTML-Seite oder leer vom Proxy): der Liber-Server ist
        // nicht erreichbar – wie offline behandeln, damit Fortschritt lokal bleibt und Downloads es später
        // nochmals versuchen. Eine Meldung des Liber-Servers selbst (z. B. ABS antwortet nicht) bleibt sichtbar.
        if (antwort.status.value in GATEWAY_FEHLER && fehler == null) throw ApiFehler.NichtErreichbar
        val vorhandenId = fehler?.buchId
        if (antwort.status == HttpStatusCode.Conflict && vorhandenId != null) throw ApiFehler.SchonVorhanden(vorhandenId)
        // 403 ohne eigene Meldung (z. B. vom Proxy): ABS hat das Recht nicht (mehr).
        if (antwort.status == HttpStatusCode.Forbidden && fehler == null) throw ApiFehler.Server(KEINE_BERECHTIGUNG, 403)
        val warten = if (antwort.status == HttpStatusCode.TooManyRequests) retryAfter(antwort) else null
        throw ApiFehler.Server(fehler?.meldung ?: "Fehler ${antwort.status.value}", antwort.status.value, warten)
    }

    /**
     * `Retry-After` in Sekunden (der Server schickt Sekunden; ein HTTP-Datum geht auch, gerechnet ab der
     * Geräteuhr); null ohne oder bei unlesbarem Header. Wie `retryAfterAus` im Web.
     */
    private fun retryAfter(antwort: HttpResponse): Long? {
        val roh = antwort.headers[HttpHeaders.RetryAfter]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (roh.all { it in '0'..'9' }) return roh.toLongOrNull()
        return try {
            val zeit = ZonedDateTime.parse(roh, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            maxOf(0L, (zeit - uhr() + 999) / 1000)
        } catch (e: DateTimeParseException) {
            null
        }
    }

    private suspend fun meldung(antwort: HttpResponse): String? = fehler(antwort)?.meldung

    private suspend fun fehler(antwort: HttpResponse): Fehler? =
        try {
            antwort.body<Fehler>()
        } catch (e: Exception) {
            null
        }
}
