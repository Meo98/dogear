package app.dogear.server.quelle

import app.dogear.shared.Angebot
import app.dogear.shared.Art
import app.dogear.shared.DogearJson
import app.dogear.shared.Fund
import app.dogear.server.vorschlag.kernTitel
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.appendPathSegments
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.http.takeFrom
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Shelfmark nicht erreichbar oder Fehlerantwort; `status` ist der HTTP-Status (null = keine Antwort). */
class ShelfmarkFehler(val status: Int?, meldung: String, ursache: Throwable? = null) : Exception(meldung, ursache)

/** Erlaubte `quelleId`: `<provider>:<book_id>`. */
private val QUELLE_ID = Regex("([A-Za-z0-9_-]+):([^\\s]+)")

fun gueltigeQuelleId(quelleId: String): Boolean = QUELLE_ID.matches(quelleId)

/** So lange gelten gemerkte Angebote fürs Anfordern. */
const val ANGEBOTE_MS = 10L * 60 * 1000

/** Shelfmark meldet so, dass dasselbe Release schon in der Warteschlange steht (queue_release). */
private const val SCHON_IN_WARTESCHLANGE = "already in the download queue"

/** Obergrenze für `limit` der Metadatensuche (beliebt, vonAutor, finden, reihe). */
private const val MAX_LIMIT = 50

/** Formate, die wir aus Release-Titeln wie «Autor.Titel.2022.Retail.EPUB» lesen. */
private val FORMAT_IM_TITEL = Regex("(?i)(?<![a-z0-9])(epub|pdf|cbz|cbr|mobi|azw3|fb2|m4b|mp3)(?![a-z0-9])")

/** Ein gewähltes Angebot samt rohem Release; [aufgabeId] = Shelfmark-`source_id` (bleibt im Server). */
class Auswahl internal constructor(
    val angebot: Angebot,
    val aufgabeId: String,
    internal val buch: SmBuch?,
    internal val roh: JsonObject,
    /** `extra.author` des Releases, für [passtZumBuch]. */
    internal val releaseAutor: String? = null,
    /** Für [bewerte]. */
    internal val merkmale: ReleaseMerkmale = ReleaseMerkmale(),
)

/** Zusatz zum Suchbegriff, mit dem deutsche Szene-Releases markiert sind («Titel.ebook.german.epub»). */
private const val DEUTSCH_SUCHWORT = "German"

/** Die Zusatzsuche geht nur an Prowlarr: nur Indexer kennen Sprach-Tags im Release-Namen. */
private const val ZUSATZ_QUELLE = "prowlarr"

/** So lange wird eine Zusatzsuche ohne passendes deutsches Release nicht wiederholt (Usenet-Tageslimits). */
const val ZUSATZ_OHNE_TREFFER_MS = 6L * 60 * 60 * 1000

/**
 * Spricht mit Shelfmark (auf meo ohne Anmeldung, nur lokal). Wählt nie Quellen und ändert keine Einstellungen.
 * [uhr] nur für Tests (Ablauf der gemerkten Angebote). [cover] merkt Cover-Pfade (im Betrieb dauerhaft).
 * [standardSprache] (ISO 639-1) gilt für Funde ohne eigene Sprache (Hardcover liefert keine); null = keine
 * Zusatzsuche, Sprache dann nur aus den Release-Buchdaten.
 *
 * Bewusst so: Im Betrieb ist [standardSprache] «de» (`VORSCHLAG_SPRACHE=ger`), und Hardcover meldet nie eine
 * Sprache. Damit gilt jeder Fund ohne Sprache als deutsch – auch ein englisches Buch. Dessen englische Releases
 * bekommen in [bewerte] einen Abzug, und es läuft eine Zusatzsuche «… German». Für einen deutschsprachigen
 * Einzelnutzer ist das gewollt; der Negativ-Cache ([ZUSATZ_OHNE_TREFFER_MS]) hält die Zusatzsuchen dabei klein.
 */
class ShelfmarkClient(
    basisUrl: String,
    private val http: HttpClient,
    private val uhr: () -> Long = System::currentTimeMillis,
    /** Cover-Pfade aus der Suche; nach aussen gehen nur IDs (siehe [CoverRegister]). */
    private val cover: CoverRegister = CoverRegister(),
    private val standardSprache: String? = null,
) {

    companion object {
        /** Release-Suchen dauern teils lange (Indexer); Verbindungsaufbau dagegen kurz. */
        fun standardEngine(): HttpClientEngine = CIO.create {
            requestTimeout = 120_000
            endpoint.connectTimeout = 3_000
        }

        fun httpClient(engine: HttpClientEngine = standardEngine()): HttpClient =
            HttpClient(engine) {
                install(ContentNegotiation) { json(DogearJson) }
            }
    }

    private val basis = basisUrl.trimEnd('/')

    /** Release-Liste eines Funds, wie sie [angebote] zuletzt geliefert hat. */
    private class Releases(val liste: List<Auswahl>, val zeit: Long)

    /**
     * Zuletzt gelieferte Releases je `quelleId|art`, [ANGEBOTE_MS] lang: Anfordern nimmt das gewählte
     * Angebot von hier statt die (langsame) Release-Suche zu wiederholen.
     */
    private val gemerkt = object : LinkedHashMap<String, Releases>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Releases>) = size > 200
    }

    /** Zeitpunkt der letzten Zusatzsuche ohne passendes deutsches Release je `quelleId|art` (Negativ-Cache). */
    private val zusatzOhneTreffer = object : LinkedHashMap<String, Long>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>) = size > 2000
    }

    /**
     * Titel der Funde aus der Metadatensuche je `quelleId`: `/api/releases` liefert als Buch oft den
     * Originaltitel («The Trial»), gesucht und gezeigt wurde aber z. B. «Der Proceß».
     */
    private val fundTitel = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 2000
    }

    /** Schlüssel für undurchsichtige Angebots-IDs (HMAC über `source_id`, wie [CoverRegister]). */
    private val idSchluessel = ByteArray(32).also { SecureRandom().nextBytes(it) }

    suspend fun suche(text: String): List<Fund> = metadatenSuche {
        parameter("query", text)
        parameter("limit", 20)
    }

    /** Beliebteste Treffer zu einem Suchwort (z. B. Genre). */
    suspend fun beliebt(suchwort: String, limit: Int = 30): List<Fund> = metadatenSuche {
        parameter("query", suchwort)
        parameter("sort", "popularity")
        parameter("limit", gekappt(limit))
    }

    /** Beliebteste Bücher eines Autors (Shelfmark verlangt dafür ein leeres `query`). */
    suspend fun vonAutor(autor: String, limit: Int = 30): List<Fund> = metadatenSuche {
        parameter("query", "")
        parameter("author", autor)
        parameter("sort", "popularity")
        parameter("limit", gekappt(limit))
    }

    /** Treffer zu Titel (und Autor), für das Auflösen fremder Vorschläge. */
    suspend fun finden(titel: String, autor: String?, limit: Int = 5): List<Fund> = metadatenSuche {
        parameter("query", "")
        parameter("title", titel)
        if (autor != null) parameter("author", autor)
        parameter("limit", gekappt(limit))
    }

    /** Bücher einer Reihe in Reihenfolge. */
    suspend fun reihe(name: String, limit: Int = 50): List<Fund> = metadatenSuche {
        parameter("query", "")
        parameter("series", name)
        parameter("sort", "series_order")
        parameter("limit", gekappt(limit))
    }

    /** Shelfmark/Hardcover nie mit beliebig grossen Seiten belasten. */
    private fun gekappt(limit: Int) = limit.coerceIn(1, MAX_LIMIT)

    /** Gemeinsame Metadatensuche (nur lesend, nie Release-Endpunkte). */
    private suspend fun metadatenSuche(abfrage: HttpRequestBuilder.() -> Unit): List<Fund> = shelfmark {
        http.get("$basis/api/metadata/search") { abfrage() }
            .geprueft().body<SmSuche>().books.distinctBy { "${it.provider}:${it.provider_id}" }.map { b ->
                titelMerken("${b.provider}:${b.provider_id}", b.title)
                Fund(
                    quelleId = "${b.provider}:${b.provider_id}",
                    titel = b.title,
                    autoren = b.authors,
                    coverUrl = b.cover_url?.let(cover::merken)?.let { "/api/quelle/cover/$it" },
                    jahr = b.publish_year,
                    beschreibung = b.description,
                    reihe = b.series_name,
                    reihenNummer = b.series_position,
                )
            }
    }

    /**
     * Angebote frisch aus Shelfmark, beste zuerst ([bewerte]); gemerkt für ein anschliessendes Anfordern.
     * Releases mit `source_id` in [gesperrt] («Falsches Buch») fehlen.
     */
    suspend fun angebote(quelleId: String, art: Art, gesperrt: Set<String> = emptySet()): List<Angebot> =
        releases(quelleId, art, gesperrt).liste.filter { it.aufgabeId !in gesperrt }.map { it.angebot }

    /**
     * Wählt das gewünschte (undurchsichtige [angebotId]) Angebot ohne Titelprüfung, sonst unter den zum Buch
     * passenden Releases ([passtZumBuch]) das nach [bewerte] beste. Nimmt die gemerkten Releases;
     * nur ohne Angebot der Art dort wird neu gesucht. null = kein Angebot (der Art bzw. mit [angebotId]);
     * [KeinPassendesAngebot] = Angebote da, aber keines passt sicher zum Buch (oder alle passenden sind
     * [gesperrt]). Die automatische Wahl überspringt Releases mit `source_id` in [gesperrt];
     * ist das gewünschte Angebot gesperrt (veraltete Liste von vor «Falsch»), folgt [GesperrtesAngebot].
     */
    suspend fun waehlen(quelleId: String, art: Art, angebotId: String?, gesperrt: Set<String> = emptySet()): Auswahl? {
        gemerkte(quelleId, art)?.let { r -> auswahl(quelleId, r, art, angebotId, gesperrt)?.let { return it } }
        return auswahl(quelleId, releases(quelleId, art, gesperrt), art, angebotId, gesperrt)
    }

    /** Löst den Download der [auswahl] aus. Shelfmark vergibt `source_id` als Aufgaben-ID. */
    suspend fun bestellen(auswahl: Auswahl): Bestellung {
        val buch = auswahl.buch
        val art = auswahl.angebot.art
        val autoren = buch?.authors.orEmpty()
        val titel = buch?.title ?: auswahl.angebot.titel
        // Wie buildReleaseDownloadPayload im Shelfmark-Frontend: Release unverändert, dazu die Buchdaten.
        val nutzlast = buildJsonObject {
            for ((k, v) in auswahl.roh) put(k, v)
            put("title", JsonPrimitive(titel))
            put("author", JsonPrimitive(autoren.joinToString(", ")))
            put("content_type", JsonPrimitive(art.inhaltstyp()))
            put("year", buch?.publish_year?.let { JsonPrimitive(it) } ?: JsonNull)
            put("preview", buch?.cover_url?.let { JsonPrimitive(it) } ?: JsonNull)
            put("series_name", buch?.series_name?.let { JsonPrimitive(it) } ?: JsonNull)
            put("series_position", buch?.series_position?.let { JsonPrimitive(it) } ?: JsonNull)
            put("subtitle", buch?.subtitle?.let { JsonPrimitive(it) } ?: JsonNull)
        }
        try {
            shelfmark {
                http.post("$basis/api/releases/download") {
                    contentType(ContentType.Application.Json)
                    setBody(nutzlast)
                }.geprueft()
            }
        } catch (e: ShelfmarkFehler) {
            // Ein anderes Konto hat dasselbe Release schon angefordert: dieselbe Aufgabe mitverfolgen.
            if (e.message?.contains(SCHON_IN_WARTESCHLANGE) != true) throw e
        }
        return Bestellung(aufgabeId = auswahl.aufgabeId, titel = titel, autoren = autoren)
    }

    /** [waehlen] und [bestellen] in einem; null bzw. [KeinPassendesAngebot] wie bei [waehlen]. */
    suspend fun herunterladen(quelleId: String, art: Art, angebotId: String?): Bestellung? =
        waehlen(quelleId, art, angebotId)?.let { bestellen(it) }

    /** Alle Aufgaben aus Warteschlange und Download-Historie. */
    suspend fun aktivitaet(): List<ShelfmarkAufgabe> = shelfmark {
        http.get("$basis/api/activity/snapshot").geprueft().body<SmSnapshot>().status
            .flatMap { (eimer, aufgaben) ->
                aufgaben.map { (id, a) -> ShelfmarkAufgabe(a.id ?: id, eimer, a.progress, a.status_message) }
            }
    }

    /** `POST /api/download/<id>/retry`; die ID enthält oft «/» und bleibt ein einziges Pfadsegment. */
    suspend fun nochmals(aufgabeId: String) {
        shelfmark {
            http.post {
                url {
                    takeFrom(basis)
                    appendPathSegments(listOf("api", "download", aufgabeId, "retry"), encodeSlash = true)
                }
            }.geprueft()
        }
    }

    /** Gemerkter Shelfmark-Pfad zu einer Cover-ID; null = unbekannt (nie aus der Suche). */
    fun coverPfad(coverId: String): String? = cover.pfad(coverId)

    /** Streamt das Cover zu [coverId]; unbekannte IDs → [ShelfmarkFehler] 404 ohne Shelfmark-Aufruf. */
    suspend fun <T> cover(coverId: String, block: suspend (HttpResponse) -> T): T {
        val pfad = cover.pfad(coverId) ?: throw ShelfmarkFehler(404, "Unbekanntes Cover")
        return shelfmark {
            http.prepareGet("$basis$pfad").execute { antwort -> block(antwort.geprueft()) }
        }
    }

    private fun auswahl(quelleId: String, r: Releases, art: Art, angebotId: String?, gesperrt: Set<String>): Auswahl? {
        // Bewusst gewählt: keine Titelprüfung, aber nie eine als falsch markierte Version.
        if (angebotId != null) {
            val gewaehlt = r.liste.firstOrNull { it.angebot.angebotId == angebotId } ?: return null
            if (gewaehlt.aufgabeId in gesperrt) throw GesperrtesAngebot()
            return gewaehlt
        }
        val vonArt = r.liste.filter { it.angebot.art == art }
        if (vonArt.isEmpty()) return null
        val passend = vonArt.filter { a ->
            a.aufgabeId !in gesperrt && passt(quelleId, a) // «Falsches Buch»: nie wieder automatisch
        }
        // Die Liste ist schon nach Bewertung sortiert (releases).
        return passend.firstOrNull() ?: throw KeinPassendesAngebot()
    }

    /** [passtZumBuch] gegen alle bekannten Titel; ohne Buchdaten nicht prüfbar, also nie automatisch. */
    private fun passt(quelleId: String, a: Auswahl): Boolean {
        val buch = a.buch ?: return false
        val titel = (listOf(buch.title) + buch.titles_by_language.orEmpty().values.filterNotNull() + listOfNotNull(gemerkterTitel(quelleId)))
            .filter { it.isNotBlank() }.distinct()
        return passtZumBuch(a.angebot.titel, a.releaseAutor, titel, buch.authors)
    }

    @Synchronized
    private fun titelMerken(quelleId: String, titel: String) {
        fundTitel[quelleId] = titel
    }

    @Synchronized
    private fun gemerkterTitel(quelleId: String): String? = fundTitel[quelleId]

    private fun schluessel(quelleId: String, art: Art) = "$quelleId|${art.name}"

    @Synchronized
    private fun gemerkte(quelleId: String, art: Art): Releases? {
        val r = gemerkt[schluessel(quelleId, art)] ?: return null
        return r.takeIf { uhr() - it.zeit < ANGEBOTE_MS }
    }

    @Synchronized
    private fun merken(quelleId: String, art: Art, r: Releases) {
        gemerkt[schluessel(quelleId, art)] = r
    }

    /** Kürzlich ([ZUSATZ_OHNE_TREFFER_MS]) schon ohne passendes deutsches Release zusätzlich gesucht? */
    @Synchronized
    private fun zusatzKuerzlichOhneTreffer(quelleId: String, art: Art): Boolean {
        val zeit = zusatzOhneTreffer[schluessel(quelleId, art)] ?: return false
        return uhr() - zeit < ZUSATZ_OHNE_TREFFER_MS
    }

    @Synchronized
    private fun zusatzOhneTrefferMerken(quelleId: String, art: Art) {
        zusatzOhneTreffer[schluessel(quelleId, art)] = uhr()
    }

    /** Undurchsichtige, pro Prozess stabile ID zu einer Shelfmark-`source_id`. */
    private fun undurchsichtig(sourceId: String): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(idSchluessel, "HmacSHA256")) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(sourceId.toByteArray()).copyOf(18))
    }

    /**
     * Releases samt Buchdaten frisch aus Shelfmark (und gemerkt), nach [bewerte] sortiert; jedes Angebot mit
     * seinem rohen JSON. Hat ein deutscher Fund danach kein passendes ([passt]) deutsch markiertes Release, folgt
     * eine Zusatzsuche «<deutscher Titel> German» (Shelfmark-`manual_query`, nur Prowlarr); ihre neuen Releases
     * kommen dazu, Fehler darin zählen nicht. Releases in [gesperrt] zählen dabei nicht als vorhanden.
     * Nur bei Bedarf: Usenet-Indexer haben Tageslimits. Brachte die Zusatzsuche selbst kein passendes deutsches
     * Release, ruht sie für diesen Fund und diese Art [ZUSATZ_OHNE_TREFFER_MS] lang (ein Fehler zählt nicht so).
     */
    private suspend fun releases(quelleId: String, art: Art, gesperrt: Set<String>): Releases {
        val treffer = requireNotNull(QUELLE_ID.matchEntire(quelleId)) { "Ungültige quelleId" }
        val (provider, buchId) = treffer.destructured
        val antwort = shelfmark {
            http.get("$basis/api/releases") {
                parameter("provider", provider)
                parameter("book_id", buchId)
                parameter("content_type", art.inhaltstyp())
            }.geprueft().body<SmReleases>()
        }
        val fundSprache = sprachCode(antwort.book?.language) ?: sprachCode(standardSprache)
        var liste = auswahlen(antwort.releases, antwort.book)
        val zusatzTitel = deutscherSuchtitel(antwort.book)
        fun deutschUndPassend(a: Auswahl) =
            a.angebot.art == art && a.aufgabeId !in gesperrt && istDeutsch(a) && passt(quelleId, a)
        val brauchtZusatz = standardSprache != null && fundSprache == "de" && zusatzTitel != null &&
            liste.none(::deutschUndPassend) && !zusatzKuerzlichOhneTreffer(quelleId, art)
        if (brauchtZusatz) {
            val zusatz = zusatzsuche(provider, buchId, art, "$zusatzTitel $DEUTSCH_SUCHWORT")
            if (zusatz != null) {
                val bekannt = liste.map { it.aufgabeId }.toSet()
                val neu = auswahlen(zusatz.releases, antwort.book).filter { it.aufgabeId !in bekannt }
                liste = liste + neu
                if (liste.none(::deutschUndPassend)) zusatzOhneTrefferMerken(quelleId, art)
            }
        }
        val sortiert = liste.sortedByDescending { bewerte(it.angebot, fundSprache, it.merkmale) }
        return Releases(sortiert, uhr()).also { merken(quelleId, art, it) }
    }

    /** Rohe Releases → Auswahlen (ohne doppelte `source_id`), alle mit den Buchdaten der Hauptsuche. */
    private fun auswahlen(releases: List<JsonObject>, buch: SmBuch?): List<Auswahl> = releases
        .map { roh -> DogearJson.decodeFromJsonElement(SmRelease.serializer(), roh) to roh }
        .distinctBy { (r, _) -> r.source_id }
        .map { (r, roh) ->
            val angebot = Angebot(
                angebotId = undurchsichtig(r.source_id),
                format = formatVon(r),
                groesse = r.size_bytes,
                quelle = r.source,
                art = if (r.content_type?.lowercase() == "audiobook") Art.HOERBUCH else Art.BUCH,
                titel = r.title,
            )
            val merkmale = ReleaseMerkmale(sprache = r.language, seeders = r.seeders, grabs = r.extra.grabs)
            Auswahl(angebot, r.source_id, buch, roh, r.extra.author, merkmale)
        }

    /** Deutsch markiert: Shelfmark-`language` de oder ein deutscher Sprach-Tag im Titel. */
    private fun istDeutsch(a: Auswahl): Boolean =
        sprachCode(a.merkmale.sprache) == "de" || "de" in sprachenImTitel(a.angebot.titel)

    /** Release-Suche mit eigenem Suchbegriff; null bei Fehler (Zusatz, nie Grund für einen Abbruch). */
    private suspend fun zusatzsuche(provider: String, buchId: String, art: Art, suchbegriff: String): SmReleases? = try {
        shelfmark {
            http.get("$basis/api/releases") {
                parameter("provider", provider)
                parameter("book_id", buchId)
                parameter("content_type", art.inhaltstyp())
                parameter("source", ZUSATZ_QUELLE)
                parameter("manual_query", suchbegriff)
            }.geprueft().body<SmReleases>()
        }
    } catch (e: ShelfmarkFehler) {
        null
    }

    /** Deutscher Ausgabentitel (Kerntitel), sonst der Buchtitel; null ohne Buchdaten. */
    private fun deutscherSuchtitel(buch: SmBuch?): String? {
        buch ?: return null
        val titel = buch.titles_by_language.orEmpty().let { it["de"] ?: it["ger"] ?: it["German"] } ?: buch.title
        return kernTitel(titel).takeIf { it.isNotBlank() }
    }

    /** `format`, sonst `extra.formats`, sonst aus dem Titel; klein geschrieben. */
    private fun formatVon(r: SmRelease): String? =
        (r.format?.takeIf { it.isNotBlank() }
            ?: r.extra.formats?.firstOrNull { it.isNotBlank() }
            ?: FORMAT_IM_TITEL.find(r.title)?.value)?.lowercase()

    private fun Art.inhaltstyp(): String = if (this == Art.HOERBUCH) "audiobook" else "ebook"

    private suspend fun HttpResponse.geprueft(): HttpResponse {
        if (!status.isSuccess()) {
            throw ShelfmarkFehler(status.value, "Shelfmark antwortete ${status.value}: ${bodyAsText().take(200)}")
        }
        return this
    }

    /** Alles ausser Abbruch wird zu [ShelfmarkFehler], damit es nicht als ABS-Fehler erscheint. */
    private suspend fun <T> shelfmark(block: suspend () -> T): T =
        try {
            block()
        } catch (e: ShelfmarkFehler) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ShelfmarkFehler(null, "Shelfmark nicht erreichbar: ${e.message}", e)
        }
}
