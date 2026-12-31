package app.liber.server.uebernahme

import app.liber.server.bibliothek.KapitelZeile
import app.liber.server.bibliothek.Reihe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import org.sqlite.SQLiteConfig
import java.nio.file.Path
import java.sql.Connection
import java.sql.ResultSet
import java.time.OffsetDateTime

/** Alles, was die Übernahme aus der ABS-Kopie braucht (nie `users.token`, Entscheid 6). */
data class AbsKopieDaten(
    val benutzer: List<AbsKopieBenutzer>,
    val buecher: List<AbsKopieBuch>,
    val fortschritte: List<AbsKopieFortschritt>,
    /** Stände (`mediaItemType = 'book'`), die keinem Buch der Kopie zuzuordnen sind; der Bericht nennt sie. */
    val fortschritteOhneBuch: Int = 0,
)

/** Ein ABS-Benutzer. [pash] ist der bcrypt-Hash; er gehört nie in Bericht, Log oder Fehlertext. */
data class AbsKopieBenutzer(
    val id: String,
    val name: String,
    val pash: String?,
    /** ABS-`type`: `root`, `admin`, `user` oder `guest`. */
    val typ: String,
    val aktiv: Boolean,
    /** `permissions.update` */
    val aendern: Boolean,
    /** `permissions.delete` */
    val loeschen: Boolean,
    /** `permissions.upload` */
    val hochladen: Boolean,
) {
    // Der Hash steht nie in einer Ausgabe, auch nicht über toString() (Review Focus 5).
    override fun toString(): String =
        "AbsKopieBenutzer(id=$id, name=$name, pash=${if (pash == null) "null" else "…"}, typ=$typ, aktiv=$aktiv, " +
            "aendern=$aendern, loeschen=$loeschen, hochladen=$hochladen)"
}

/**
 * Eine Spur in ABS-Folge (Entscheid 10): [pos] ist die Position in `books.audioFiles` ohne `exclude`, in
 * Array-Reihenfolge (= App-Index unter ABS); [index] ist ABS' eigenes `index`-Feld.
 */
data class AbsKopieSpur(val pos: Int, val index: Int, val relPfad: String, val ino: Long?, val dauer: Double)

/** Ein ABS-Buch (`libraryItems` mit `mediaType = 'book'` samt `books`). */
data class AbsKopieBuch(
    /** `libraryItems.id` (= Buch-ID in Liber seit Etappe 1). */
    val id: String,
    /** Absoluter ABS-Pfad des Items; nie in den Bericht (dort nur «Wurzelname/relpfad»). */
    val pfad: String,
    val ino: Long?,
    val istDatei: Boolean,
    val fehlt: Boolean,
    val titel: String?,
    val untertitel: String?,
    /** In `bookAuthors.createdAt`-Folge. */
    val autoren: List<String>,
    val sprecher: List<String>,
    /** In `bookSeries.createdAt`-Folge, `folge` = `sequence`. */
    val reihen: List<Reihe>,
    val beschreibungHtml: String?,
    val isbn: String?,
    val asin: String?,
    val sprache: String?,
    val verlag: String?,
    val jahr: String?,
    val genres: List<String>,
    val tags: List<String>,
    val dauer: Double?,
    val spuren: List<AbsKopieSpur>,
    val kapitel: List<KapitelZeile>,
    /** `books.coverPath` wie in ABS gespeichert (absolut); nie in den Bericht. */
    val coverDatei: String?,
    /** `libraryItems.createdAt` in ms UTC. */
    val erstellt: Long,
    /** Endung der E-Book-Datei (`ebookFile.metadata.ext` ohne Punkt, klein), null ohne E-Book (F15). */
    val ebookFormat: String? = null,
)

/** Ein Stand aus `mediaProgresses` (nur `mediaItemType = 'book'`), zugeordnet zur `libraryItems.id` ([buch]). */
data class AbsKopieFortschritt(
    val benutzer: String,
    val buch: String,
    val sekunden: Double?,
    val dauer: Double?,
    /** `ebookProgress`, wenn > 0, sonst `extraData.progress`. */
    val anteil: Double,
    val locator: String?,
    val fertig: Boolean,
    val fertigAm: Long?,
    val begonnen: Long,
    val aktualisiert: Long,
    val ausgeblendet: Boolean,
)

/**
 * Liest die ABS-Kopie nur lesend (`immutable=1`, read-only): kein Journal, keine `-wal`/`-shm`, die Datei bleibt
 * Byte für Byte gleich. Jedes `SELECT` nennt seine Spalten; `users.token` kommt nie vor (Entscheid 6).
 */
class AbsKopie(datei: Path) : AutoCloseable {

    private val verbindung: Connection =
        SQLiteConfig().apply { setReadOnly(true) }.createConnection("jdbc:sqlite:${uri(datei)}")

    override fun close() = verbindung.close()

    fun lesen(): AbsKopieDaten {
        val buecher = buecherLesen()
        val (fortschritte, ohneBuch) = fortschritteLesen(buecher)
        return AbsKopieDaten(benutzerLesen(), buecher.map { it.second }, fortschritte, ohneBuch)
    }

    private fun benutzerLesen(): List<AbsKopieBenutzer> =
        abfrage("SELECT id, username, pash, type, isActive, permissions FROM users ORDER BY id") { rs ->
            val rechte = json(rs.getString("permissions")) as? JsonObject
            AbsKopieBenutzer(
                id = rs.getString("id"),
                name = rs.getString("username") ?: "",
                pash = rs.getString("pash"),
                typ = rs.getString("type") ?: "",
                aktiv = wahr(rs.getObject("isActive")),
                aendern = rechte.wahr("update"),
                loeschen = rechte.wahr("delete"),
                hochladen = rechte.wahr("upload"),
            )
        }

    /** Paare `books.id` → Buch. */
    private fun buecherLesen(): List<Pair<String, AbsKopieBuch>> {
        val autoren = verknuepft(
            "SELECT ba.bookId AS buch, a.name AS name, NULL AS folge, ba.createdAt AS zeit " +
                "FROM bookAuthors ba JOIN authors a ON a.id = ba.authorId ORDER BY ba.rowid",
        )
        val reihen = verknuepft(
            "SELECT bs.bookId AS buch, s.name AS name, bs.sequence AS folge, bs.createdAt AS zeit " +
                "FROM bookSeries bs JOIN series s ON s.id = bs.seriesId ORDER BY bs.rowid",
        )
        return abfrage(
            "SELECT li.id, li.path, li.ino, li.isFile, li.isMissing, li.createdAt, b.id AS buchId, b.title, " +
                "b.subtitle, b.narrators, b.description, b.isbn, b.asin, b.language, b.publisher, b.publishedYear, " +
                "b.genres, b.tags, b.duration, b.audioFiles, b.chapters, b.coverPath, b.ebookFile, " +
                "b.createdAt AS buchErstellt " +
                "FROM libraryItems li JOIN books b ON b.id = li.mediaId WHERE li.mediaType = 'book' ORDER BY li.id",
        ) { rs ->
            val buchId = rs.getString("buchId")
            buchId to AbsKopieBuch(
                id = rs.getString("id"),
                pfad = rs.getString("path") ?: "",
                ino = rs.getString("ino")?.toLongOrNull(),
                istDatei = wahr(rs.getObject("isFile")),
                fehlt = wahr(rs.getObject("isMissing")),
                titel = rs.getString("title"),
                untertitel = rs.getString("subtitle"),
                autoren = autoren[buchId].orEmpty().map { it.name },
                sprecher = texte(rs.getString("narrators")),
                reihen = reihen[buchId].orEmpty().map { Reihe(it.name, it.folge) },
                beschreibungHtml = rs.getString("description"),
                isbn = rs.getString("isbn"),
                asin = rs.getString("asin"),
                sprache = rs.getString("language"),
                verlag = rs.getString("publisher"),
                jahr = rs.getString("publishedYear"),
                genres = texte(rs.getString("genres")),
                tags = texte(rs.getString("tags")),
                dauer = zahl(rs.getObject("duration")),
                spuren = spuren(rs.getString("audioFiles")),
                kapitel = kapitel(rs.getString("chapters")),
                coverDatei = rs.getString("coverPath"),
                erstellt = sequelizeZeit(rs.getObject("createdAt")) ?: sequelizeZeit(rs.getObject("buchErstellt")) ?: 0L,
                ebookFormat = ebookFormat(rs.getString("ebookFile")),
            )
        }
    }

    /**
     * Fortschritt zum Buch: über `extraData.libraryItemId`, sonst über `libraryItems.mediaId = mediaItemId`
     * (Entscheid 11). Stände ohne Buch in der Kopie fallen weg; ihre Zahl ist der zweite Wert.
     */
    private fun fortschritteLesen(buecher: List<Pair<String, AbsKopieBuch>>): Pair<List<AbsKopieFortschritt>, Int> {
        val itemZuMedium = buecher.associate { (buchId, buch) -> buchId to buch.id }
        var ohneBuch = 0
        val liste = abfrage(
            "SELECT id, userId, mediaItemId, currentTime, duration, ebookLocation, ebookProgress, isFinished, " +
                "finishedAt, hideFromContinueListening, extraData, createdAt, updatedAt " +
                "FROM mediaProgresses WHERE mediaItemType = 'book' ORDER BY id",
        ) { rs ->
            val extra = json(rs.getString("extraData")) as? JsonObject
            val buch = extra?.text("libraryItemId") ?: itemZuMedium[rs.getString("mediaItemId")]
            if (buch == null) {
                ohneBuch++
                return@abfrage null
            }
            val ebook = zahl(rs.getObject("ebookProgress"))
            AbsKopieFortschritt(
                benutzer = rs.getString("userId") ?: return@abfrage null,
                buch = buch,
                sekunden = zahl(rs.getObject("currentTime")),
                dauer = zahl(rs.getObject("duration")),
                anteil = if (ebook != null && ebook > 0) ebook else extra?.zahl("progress") ?: 0.0,
                locator = rs.getString("ebookLocation"),
                fertig = wahr(rs.getObject("isFinished")),
                fertigAm = sequelizeZeit(rs.getObject("finishedAt")),
                begonnen = sequelizeZeit(rs.getObject("createdAt")) ?: 0L,
                aktualisiert = sequelizeZeit(rs.getObject("updatedAt")) ?: 0L,
                ausgeblendet = wahr(rs.getObject("hideFromContinueListening")),
            )
        }.filterNotNull()
        return liste to ohneBuch
    }

    private data class Verknuepfung(val name: String, val folge: String?, val zeit: Long?)

    /** Autoren oder Reihen je `bookId`, stabil nach `createdAt` sortiert (Text mit Zeitzone, darum in Kotlin). */
    private fun verknuepft(sql: String): Map<String, List<Verknuepfung>> =
        abfrage(sql) { rs ->
            rs.getString("buch") to Verknuepfung(
                rs.getString("name") ?: "",
                rs.getString("folge"),
                sequelizeZeit(rs.getObject("zeit")),
            )
        }.groupBy({ it.first }, { it.second })
            .mapValues { (_, liste) -> liste.sortedBy { it.zeit ?: Long.MAX_VALUE } }

    private fun <T> abfrage(sql: String, zeile: (ResultSet) -> T): List<T> =
        verbindung.createStatement().use { st ->
            st.executeQuery(sql).use { rs ->
                buildList { while (rs.next()) add(zeile(rs)) }
            }
        }

    private fun spuren(roh: String?): List<AbsKopieSpur> {
        val liste = json(roh) as? JsonArray ?: return emptyList()
        return liste.filterIsInstance<JsonObject>()
            .filter { !it.wahr("exclude") }
            .mapIndexed { pos, datei ->
                val meta = datei["metadata"] as? JsonObject
                AbsKopieSpur(
                    pos = pos,
                    index = datei.ganz("index") ?: pos,
                    relPfad = meta?.text("relPath") ?: meta?.text("filename") ?: "",
                    ino = datei.text("ino")?.toLongOrNull(),
                    dauer = datei.zahl("duration") ?: 0.0,
                )
            }
    }

    private fun kapitel(roh: String?): List<KapitelZeile> {
        val liste = json(roh) as? JsonArray ?: return emptyList()
        return liste.filterIsInstance<JsonObject>().mapIndexed { i, k ->
            KapitelZeile(i, k.zahl("start") ?: 0.0, k.zahl("end") ?: 0.0, k.text("title") ?: "")
        }
    }

    private fun ebookFormat(roh: String?): String? {
        val datei = json(roh) as? JsonObject ?: return null
        val ext = (datei["metadata"] as? JsonObject)?.text("ext")?.removePrefix(".")?.takeIf { it.isNotBlank() }
        return (ext ?: datei.text("ebookFormat"))?.lowercase()
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }

        /** SQLite-URI mit `immutable=1`; `%`, `?` und `#` im Pfad werden maskiert. */
        fun uri(datei: Path): String {
            val pfad = datei.toAbsolutePath().toString()
                .replace("%", "%25").replace("?", "%3f").replace("#", "%23")
            return "file:$pfad?immutable=1"
        }

        fun json(roh: String?): JsonElement? =
            roh?.takeIf { it.isNotBlank() }?.let { runCatching { JSON.parseToJsonElement(it) }.getOrNull() }

        fun texte(roh: String?): List<String> =
            (json(roh) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }

        /** Sequelize speichert BOOLEAN in SQLite als 0/1; ältere Zeilen tragen auch `true`/`false` als Text. */
        fun wahr(wert: Any?): Boolean = when (wert) {
            null -> false
            is Boolean -> wert
            is Number -> wert.toLong() != 0L
            else -> wert.toString().trim().let { it == "1" || it.equals("true", ignoreCase = true) }
        }

        fun zahl(wert: Any?): Double? = when (wert) {
            null -> null
            is Number -> wert.toDouble()
            else -> wert.toString().toDoubleOrNull()
        }

        fun JsonObject?.wahr(schluessel: String): Boolean {
            val p = this?.get(schluessel) as? JsonPrimitive ?: return false
            return p.booleanOrNull ?: (p.doubleOrNull?.let { it != 0.0 } ?: false)
        }

        fun JsonObject.text(schluessel: String): String? =
            (get(schluessel) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.takeIf { it.isNotEmpty() }

        fun JsonObject.zahl(schluessel: String): Double? = (get(schluessel) as? JsonPrimitive)?.doubleOrNull

        fun JsonObject.ganz(schluessel: String): Int? = (get(schluessel) as? JsonPrimitive)?.intOrNull
    }
}

private val SEQUELIZE_ZEIT =
    Regex("""(\d{4}-\d{2}-\d{2})[ T](\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?)\s*(Z|[+-]\d{2}:?\d{2})?""")

/**
 * Zeit aus der ABS-Kopie in ms UTC: Sequelize-Text `YYYY-MM-DD HH:MM:SS[.SSS] ±HH:MM` (auch mit `T` oder `Z`),
 * eine Zahl in ms oder ein Text aus Ziffern. Ohne Zeitzone gilt UTC. Sonst null.
 */
internal fun sequelizeZeit(wert: Any?): Long? = when (wert) {
    null -> null
    is Number -> wert.toLong()
    else -> {
        val text = wert.toString().trim()
        text.toLongOrNull() ?: SEQUELIZE_ZEIT.matchEntire(text)?.let { m ->
            val (datum, zeit, zone) = m.destructured
            val versatz = when {
                zone.isEmpty() || zone == "Z" -> "Z"
                zone.contains(':') -> zone
                else -> zone.substring(0, 3) + ":" + zone.substring(3)
            }
            runCatching { OffsetDateTime.parse("${datum}T$zeit$versatz").toInstant().toEpochMilli() }.getOrNull()
        }
    }
}
