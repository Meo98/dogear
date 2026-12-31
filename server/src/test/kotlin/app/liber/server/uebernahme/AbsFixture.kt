package app.liber.server.uebernahme

import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager

/**
 * Synthetische ABS-Datenbank (Teilmenge des Schemas von Audiobookshelf 2.38.0, `server/models/`) für die
 * Übernahme-Tests. Spaltennamen wie bei Sequelize, Zeiten als Sequelize-Text `YYYY-MM-DD HH:MM:SS.SSS +00:00`,
 * Wahrheitswerte als 0/1, JSON-Felder als Text. Nur Testdaten, nie eine echte ABS-Datenbank.
 *
 * [mitTokenSpalte] = false lässt `users.token` weg: Der Leser darf die Spalte nie brauchen (Entscheid 6).
 */
class AbsFixture(val datei: Path, private val mitTokenSpalte: Boolean = true) {

    companion object {
        /** bcrypt von `geheim-leser1`, cost 8, Präfix `2a` (wie ABS; derselbe Hash wie in `PasswoerterTest`). */
        const val TESTHASH = "\$2a\$08\$rZiMQ5elnRzn.7cBB92ahezzxj6u6c.Srzx4x/opP1E3vP.Gf3H8e"
        const val ZEIT = "2026-11-01 08:00:00.000 +00:00"
        const val BIBLIOTHEK = "lib-1"
        const val ORDNER = "ordner-1"
        const val ORDNER_PFAD = "/medien/hoerbuecher"

        /** Zwei Spuren in Array-Folge, keine ausgeschlossen. */
        const val SPUREN = """[
            {"index":1,"ino":"3001","metadata":{"filename":"01.mp3","ext":".mp3","relPath":"01.mp3"},"duration":120.5,"exclude":false},
            {"index":2,"ino":"3002","metadata":{"filename":"02.mp3","ext":".mp3","relPath":"02.mp3"},"duration":80.25,"exclude":false}
        ]"""
    }

    init {
        mit { c ->
            c.createStatement().use { st ->
                val token = if (mitTokenSpalte) "`token` VARCHAR(255), " else ""
                st.execute(
                    "CREATE TABLE `users` (`id` UUID PRIMARY KEY, `username` VARCHAR(255), `email` VARCHAR(255), " +
                        "`pash` VARCHAR(255), `type` VARCHAR(255), $token`isActive` TINYINT(1) DEFAULT 0, " +
                        "`isLocked` TINYINT(1) DEFAULT 0, `lastSeen` DATETIME, `permissions` JSON, `bookmarks` JSON, " +
                        "`extraData` JSON, `createdAt` DATETIME NOT NULL, `updatedAt` DATETIME NOT NULL)",
                )
                st.execute(
                    "CREATE TABLE `libraries` (`id` UUID PRIMARY KEY, `name` VARCHAR(255), `displayOrder` INTEGER, " +
                        "`icon` VARCHAR(255), `mediaType` VARCHAR(255), `provider` VARCHAR(255), `lastScan` DATETIME, " +
                        "`lastScanVersion` VARCHAR(255), `settings` JSON, `extraData` JSON, " +
                        "`createdAt` DATETIME NOT NULL, `updatedAt` DATETIME NOT NULL)",
                )
                st.execute(
                    "CREATE TABLE `libraryFolders` (`id` UUID PRIMARY KEY, `path` VARCHAR(255), " +
                        "`createdAt` DATETIME NOT NULL, `updatedAt` DATETIME NOT NULL, " +
                        "`libraryId` UUID REFERENCES `libraries` (`id`) ON DELETE CASCADE)",
                )
                st.execute(
                    "CREATE TABLE `libraryItems` (`id` UUID PRIMARY KEY, `ino` VARCHAR(255), `path` VARCHAR(255), " +
                        "`relPath` VARCHAR(255), `mediaId` UUID, `mediaType` VARCHAR(255), `isFile` TINYINT(1), " +
                        "`isMissing` TINYINT(1), `isInvalid` TINYINT(1), `mtime` DATETIME(6), `ctime` DATETIME(6), " +
                        "`birthtime` DATETIME(6), `size` BIGINT, `lastScan` DATETIME, `lastScanVersion` VARCHAR(255), " +
                        "`libraryFiles` JSON, `extraData` JSON, `title` VARCHAR(255), `titleIgnorePrefix` VARCHAR(255), " +
                        "`authorNamesFirstLast` VARCHAR(255), `authorNamesLastFirst` VARCHAR(255), " +
                        "`createdAt` DATETIME NOT NULL, `updatedAt` DATETIME NOT NULL, " +
                        "`libraryId` UUID REFERENCES `libraries` (`id`), `libraryFolderId` UUID REFERENCES `libraryFolders` (`id`))",
                )
                st.execute(
                    "CREATE TABLE `books` (`id` UUID PRIMARY KEY, `title` VARCHAR(255), `titleIgnorePrefix` VARCHAR(255), " +
                        "`subtitle` VARCHAR(255), `publishedYear` VARCHAR(255), `publishedDate` VARCHAR(255), " +
                        "`publisher` VARCHAR(255), `description` TEXT, `isbn` VARCHAR(255), `asin` VARCHAR(255), " +
                        "`language` VARCHAR(255), `explicit` TINYINT(1), `abridged` TINYINT(1), `coverPath` VARCHAR(255), " +
                        "`duration` FLOAT, `narrators` JSON, `audioFiles` JSON, `ebookFile` JSON, `chapters` JSON, " +
                        "`tags` JSON, `genres` JSON, `createdAt` DATETIME NOT NULL, `updatedAt` DATETIME NOT NULL)",
                )
                st.execute(
                    "CREATE TABLE `authors` (`id` UUID PRIMARY KEY, `name` VARCHAR(255), `lastFirst` VARCHAR(255), " +
                        "`asin` VARCHAR(255), `description` TEXT, `imagePath` VARCHAR(255), " +
                        "`createdAt` DATETIME NOT NULL, `updatedAt` DATETIME NOT NULL, " +
                        "`libraryId` UUID REFERENCES `libraries` (`id`) ON DELETE CASCADE)",
                )
                st.execute(
                    "CREATE TABLE `bookAuthors` (`id` UUID PRIMARY KEY, `createdAt` DATETIME NOT NULL, " +
                        "`bookId` UUID REFERENCES `books` (`id`) ON DELETE CASCADE, " +
                        "`authorId` UUID REFERENCES `authors` (`id`) ON DELETE CASCADE)",
                )
                st.execute(
                    "CREATE TABLE `series` (`id` UUID PRIMARY KEY, `name` VARCHAR(255), `nameIgnorePrefix` VARCHAR(255), " +
                        "`description` TEXT, `createdAt` DATETIME NOT NULL, `updatedAt` DATETIME NOT NULL, " +
                        "`libraryId` UUID REFERENCES `libraries` (`id`) ON DELETE CASCADE)",
                )
                st.execute(
                    "CREATE TABLE `bookSeries` (`id` UUID PRIMARY KEY, `sequence` VARCHAR(255), `createdAt` DATETIME NOT NULL, " +
                        "`bookId` UUID REFERENCES `books` (`id`) ON DELETE CASCADE, " +
                        "`seriesId` UUID REFERENCES `series` (`id`) ON DELETE CASCADE)",
                )
                st.execute(
                    "CREATE TABLE `mediaProgresses` (`id` UUID PRIMARY KEY, `mediaItemId` UUID, `mediaItemType` VARCHAR(255), " +
                        "`duration` FLOAT, `currentTime` FLOAT, `isFinished` TINYINT(1), " +
                        "`hideFromContinueListening` TINYINT(1), `ebookLocation` VARCHAR(255), `ebookProgress` FLOAT, " +
                        "`finishedAt` DATETIME, `extraData` JSON, `createdAt` DATETIME NOT NULL, " +
                        "`updatedAt` DATETIME NOT NULL, `podcastId` UUID, " +
                        "`userId` UUID REFERENCES `users` (`id`) ON DELETE CASCADE)",
                )
            }
            einfuegen(
                c, "libraries", "id" to BIBLIOTHEK, "name" to "Hörbücher", "displayOrder" to 1, "icon" to "audiobookshelf",
                "mediaType" to "book", "provider" to "google", "settings" to "{}", "extraData" to "{}",
                "createdAt" to ZEIT, "updatedAt" to ZEIT,
            )
            einfuegen(
                c, "libraryFolders", "id" to ORDNER, "path" to ORDNER_PFAD, "libraryId" to BIBLIOTHEK,
                "createdAt" to ZEIT, "updatedAt" to ZEIT,
            )
        }
    }

    fun benutzer(
        id: String = "u-leser1",
        name: String = "leser1",
        pash: String? = TESTHASH,
        typ: String = "user",
        aktiv: Boolean = true,
        rechte: String = """{"download":true,"update":false,"delete":false,"upload":false}""",
        token: String? = "TOKEN-$id",
        erstellt: String = ZEIT,
    ) = mit { c ->
        val werte = mutableListOf<Pair<String, Any?>>(
            "id" to id, "username" to name, "email" to null, "pash" to pash, "type" to typ,
            "isActive" to if (aktiv) 1 else 0, "isLocked" to 0, "permissions" to rechte, "bookmarks" to "[]",
            "extraData" to "{}", "createdAt" to erstellt, "updatedAt" to erstellt,
        )
        if (mitTokenSpalte) werte += "token" to token
        einfuegen(c, "users", *werte.toTypedArray())
    }

    /**
     * Ein Buch: Zeile in `libraryItems` ([id]) und `books` ([buchId]), dazu Autoren (`name to createdAt` von
     * `bookAuthors`) und Reihen (`name`, `sequence`, `createdAt`). [mediaType] = `podcast` legt ein Podcast-Item an.
     */
    fun buch(
        id: String = "li-1",
        buchId: String = "b-$id",
        relPfad: String = "Testbuch",
        ino: String? = "1001",
        istDatei: Boolean = false,
        fehlt: Boolean = false,
        mediaType: String = "book",
        titel: String? = "Testbuch",
        untertitel: String? = null,
        autoren: List<Pair<String, String>> = listOf("Autorin Eins" to ZEIT),
        reihen: List<Triple<String, String?, String>> = emptyList(),
        sprecher: String = """["Sprecher Eins"]""",
        beschreibung: String? = "<p>Eine Beschreibung.</p>",
        isbn: String? = null,
        asin: String? = null,
        sprache: String? = "de",
        verlag: String? = null,
        jahr: String? = "2020",
        genres: String = """["Krimi"]""",
        tags: String = "[]",
        dauer: Double? = 200.75,
        audioFiles: String = SPUREN,
        kapitel: String = """[{"id":0,"start":0,"end":120.5,"title":"Kapitel 1"},{"id":1,"start":120.5,"end":200.75,"title":"Kapitel 2"}]""",
        coverPath: String? = null,
        ebookFile: String? = null,
        erstellt: String = ZEIT,
        /** Absoluter ABS-Pfad des Items; Vorgabe `ORDNER_PFAD/relPfad` (Tests mit Pfad-Zuordnung setzen ihn auf die Liber-Wurzel). */
        pfad: String = "$ORDNER_PFAD/$relPfad",
    ) = mit { c ->
        einfuegen(
            c, "libraryItems", "id" to id, "ino" to ino, "path" to pfad, "relPath" to relPfad,
            "mediaId" to buchId, "mediaType" to mediaType, "isFile" to if (istDatei) 1 else 0,
            "isMissing" to if (fehlt) 1 else 0, "isInvalid" to 0, "size" to 1000, "libraryFiles" to "[]",
            "extraData" to "{}", "title" to titel, "createdAt" to erstellt, "updatedAt" to erstellt,
            "libraryId" to BIBLIOTHEK, "libraryFolderId" to ORDNER,
        )
        if (mediaType != "book") return@mit
        einfuegen(
            c, "books", "id" to buchId, "title" to titel, "titleIgnorePrefix" to titel, "subtitle" to untertitel,
            "publishedYear" to jahr, "publisher" to verlag, "description" to beschreibung, "isbn" to isbn,
            "asin" to asin, "language" to sprache, "explicit" to 0, "abridged" to 0, "coverPath" to coverPath,
            "duration" to dauer, "narrators" to sprecher, "audioFiles" to audioFiles, "ebookFile" to ebookFile,
            "chapters" to kapitel, "tags" to tags, "genres" to genres, "createdAt" to erstellt, "updatedAt" to erstellt,
        )
        autoren.forEachIndexed { i, (name, zeit) ->
            val autorId = "a-$buchId-$i"
            einfuegen(
                c, "authors", "id" to autorId, "name" to name, "lastFirst" to name, "createdAt" to zeit,
                "updatedAt" to zeit, "libraryId" to BIBLIOTHEK,
            )
            einfuegen(c, "bookAuthors", "id" to "ba-$buchId-$i", "createdAt" to zeit, "bookId" to buchId, "authorId" to autorId)
        }
        reihen.forEachIndexed { i, (name, folge, zeit) ->
            val reiheId = "s-$buchId-$i"
            einfuegen(
                c, "series", "id" to reiheId, "name" to name, "nameIgnorePrefix" to name, "createdAt" to zeit,
                "updatedAt" to zeit, "libraryId" to BIBLIOTHEK,
            )
            einfuegen(
                c, "bookSeries", "id" to "bs-$buchId-$i", "sequence" to folge, "createdAt" to zeit,
                "bookId" to buchId, "seriesId" to reiheId,
            )
        }
    }

    /** Ein Stand in `mediaProgresses`; [extraData] ist roh (z. B. `{"libraryItemId":"li-1","progress":0.5}`). */
    fun fortschritt(
        id: String = "mp-1",
        benutzer: String = "u-leser1",
        mediaItemId: String = "b-li-1",
        mediaItemType: String = "book",
        sekunden: Double? = 60.0,
        dauer: Double? = 200.75,
        ebookLocation: String? = null,
        ebookProgress: Double? = 0.0,
        fertig: Boolean = false,
        fertigAm: Any? = null,
        ausgeblendet: Boolean = false,
        extraData: String? = """{"libraryItemId":"li-1","progress":0.3}""",
        erstellt: Any = ZEIT,
        aktualisiert: Any = "2026-11-02 09:30:00.000 +00:00",
    ) = mit { c ->
        einfuegen(
            c, "mediaProgresses", "id" to id, "mediaItemId" to mediaItemId, "mediaItemType" to mediaItemType,
            "duration" to dauer, "currentTime" to sekunden, "isFinished" to if (fertig) 1 else 0,
            "hideFromContinueListening" to if (ausgeblendet) 1 else 0, "ebookLocation" to ebookLocation,
            "ebookProgress" to ebookProgress, "finishedAt" to fertigAm, "extraData" to extraData,
            "createdAt" to erstellt, "updatedAt" to aktualisiert, "userId" to benutzer,
        )
    }

    private fun <T> mit(block: (Connection) -> T): T =
        DriverManager.getConnection("jdbc:sqlite:${datei.toAbsolutePath()}").use(block)

    private fun einfuegen(c: Connection, tabelle: String, vararg werte: Pair<String, Any?>) {
        val spalten = werte.joinToString(", ") { "`${it.first}`" }
        val platz = werte.joinToString(", ") { "?" }
        c.prepareStatement("INSERT INTO `$tabelle` ($spalten) VALUES ($platz)").use { ps ->
            werte.forEachIndexed { i, (_, wert) -> ps.setObject(i + 1, wert) }
            ps.executeUpdate()
        }
    }
}
