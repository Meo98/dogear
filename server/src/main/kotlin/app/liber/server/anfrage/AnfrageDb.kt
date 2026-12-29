package app.liber.server.anfrage

import app.liber.shared.Anfrage
import app.liber.shared.AnfrageStand
import app.liber.shared.Art
import app.liber.shared.LiberJson
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.slf4j.LoggerFactory
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.Types

/** Warum eine Anfrage nicht (automatisch) in der Bibliothek landete. */
enum class Ursache {
    /** Shelfmark meldet Fehler oder Abbruch; «Nochmals» kann helfen. */
    SHELFMARK_FEHLER,

    /** Aufgabe fehlt in Shelfmark (entfernt, aus der Historie gefallen); nicht wiederholbar. */
    VERSCHWUNDEN,

    /** Download fertig, aber 24 h kein passender ABS-Eintrag gefunden. */
    NICHT_ZUGEORDNET,

    /** Buch wurde aus der Bibliothek gelöscht (auch «Falsches Buch»); nicht wiederholbar. */
    GELOESCHT,
}

/** Meldung der Anfrage, nachdem ihr Buch aus der Bibliothek gelöscht wurde. */
const val GELOESCHT_MELDUNG = "Aus der Bibliothek gelöscht"

/** Meldung nach «Falsches Buch»: das geladene Release wird nicht mehr angeboten. */
const val FALSCHE_VERSION_MELDUNG = "Falsche Version – bitte eine andere wählen"

/** Hinweis bei [Ursache.NICHT_ZUGEORDNET]: das Buch ist da, nur die Zuordnung fehlt. */
const val NICHT_ZUGEORDNET_MELDUNG = "Nicht automatisch gefunden – bitte in der Bibliothek suchen"

private val LINK = Regex("https?://\\S+")

/** Entfernt URLs (Indexer-Adressen, API-Schlüssel) aus Shelfmark-Meldungen. */
fun ohneLinks(text: String): String = LINK.replace(text, "[Link entfernt]")

/**
 * Wurzeln (id, relpfad) zu einem Pfad der alten Ignorierliste (bis Schema 11 ohne Wurzel), für die Migration auf
 * Schema 12 und den Übergang in `BibliothekDb.ignorieren` bis Task 11. Ein absoluter Pfad geht an die Wurzel mit
 * dem längsten passenden Präfix (`/w/bb/…` gehört nicht zu `/w/b`); ohne Treffer oder ohne Rest: leer. Ein
 * relativer Pfad gilt für jede Wurzel. [wurzeln] sind (id, absoluter Pfad), ein abschliessender `/` zählt nicht.
 */
internal fun ignoriertZiele(pfad: String, wurzeln: List<Pair<Long, String>>): List<Pair<Long, String>> {
    if (!pfad.startsWith("/")) return wurzeln.map { (id, _) -> id to pfad }
    val (id, w) = wurzeln.map { (id, w) -> id to w.trimEnd('/') }
        .filter { (_, w) -> pfad.startsWith("$w/") }
        .maxByOrNull { it.second.length } ?: return emptyList()
    val rest = pfad.removePrefix("$w/").trim('/')
    return if (rest.isEmpty()) emptyList() else listOf(id to rest)
}

/** Eine Zeile mit den Feldern, die nur der Server braucht (Besitzer, Shelfmark-Aufgabe). */
data class AnfrageZeile(
    val anfrage: Anfrage,
    val benutzer: String,
    val shelfmarkId: String?,
    val aktualisiert: Long,
    val ursache: Ursache? = null,
)

/**
 * Anfragen je ABS-Benutzer in SQLite (`STATE_DIR/liber.db`). Eine Verbindung, alle Zugriffe
 * synchronisiert; Aufrufer aus Coroutinen gehen über `Dispatchers.IO`.
 */
class AnfrageDb(pfad: Path) : Closeable {

    private val log = LoggerFactory.getLogger(AnfrageDb::class.java)

    private val autorenListe = ListSerializer(String.serializer())
    /** Auch für `VorschlagSpeicher`; Zugriffe nur unter `synchronized(this)`. */
    internal val verbindung: Connection

    init {
        pfad.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        verbindung = DriverManager.getConnection("jdbc:sqlite:${pfad.toAbsolutePath()}")
        verbindung.createStatement().use { st ->
            st.execute("PRAGMA journal_mode = WAL")
            // Nur ausserhalb einer Transaktion wirksam; gilt je Verbindung (Kaskaden der Bibliothekstabellen).
            st.execute("PRAGMA foreign_keys = ON")
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS anfrage (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    benutzer TEXT NOT NULL,
                    quelle_id TEXT NOT NULL,
                    titel TEXT NOT NULL,
                    autoren_json TEXT NOT NULL,
                    art TEXT NOT NULL,
                    stand TEXT NOT NULL,
                    fortschritt REAL,
                    meldung TEXT,
                    shelfmark_id TEXT,
                    buch_id TEXT,
                    erstellt INTEGER NOT NULL,
                    aktualisiert INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            st.execute("CREATE INDEX IF NOT EXISTS anfrage_benutzer ON anfrage(benutzer)")
            val version = st.executeQuery("PRAGMA user_version").use { rs -> rs.getInt(1) }
            if (version < 2) migrierenAuf2(st)
            if (version < 3) migrierenAuf3(st)
            if (version < 4) migrierenAuf4(st)
            if (version < 5) migrierenAuf5(st)
            if (version < 6) migrierenAuf6(st)
            if (version < 7) migrierenAuf7(st)
            if (version < 8) migrierenAuf8(st)
            if (version < 9) migrierenAuf9(st)
            if (version < 10) migrierenAuf10(st)
            if (version < 11) migrierenAuf11(st)
            if (version < 12) migrierenAuf12(st)
        }
    }

    /**
     * Version 2: Spalte `ursache`. Alte Fehlschläge bekommen ihre Ursache aus der Meldung;
     * «Nicht in der Bibliothek gefunden» war kein Fehlschlag und wird «fertig» mit Hinweis.
     */
    private fun migrierenAuf2(st: java.sql.Statement) {
        val spalten = st.executeQuery("PRAGMA table_info(anfrage)").use { rs ->
            buildList { while (rs.next()) add(rs.getString("name")) }
        }
        verbindung.autoCommit = false
        try {
            if ("ursache" !in spalten) st.execute("ALTER TABLE anfrage ADD COLUMN ursache TEXT")
            st.execute(
                "UPDATE anfrage SET stand = 'FERTIG', ursache = 'NICHT_ZUGEORDNET', meldung = '$NICHT_ZUGEORDNET_MELDUNG' " +
                    "WHERE stand = 'FEHLGESCHLAGEN' AND meldung = 'Nicht in der Bibliothek gefunden'",
            )
            st.execute(
                "UPDATE anfrage SET ursache = 'VERSCHWUNDEN' " +
                    "WHERE stand = 'FEHLGESCHLAGEN' AND meldung = 'In Shelfmark nicht mehr gefunden'",
            )
            st.execute("UPDATE anfrage SET ursache = 'SHELFMARK_FEHLER' WHERE stand = 'FEHLGESCHLAGEN' AND ursache IS NULL")
            st.execute("PRAGMA user_version = 2")
            verbindung.commit()
        } catch (e: Exception) {
            verbindung.rollback()
            throw e
        } finally {
            verbindung.autoCommit = true
        }
    }

    /**
     * Version 3: Lieblingsgenres, Vorschlags-Cache je Benutzer und gemerkte Auflösungen
     * (`fund_json` NULL = kein Treffer). Anfragen bleiben unverändert.
     */
    private fun migrierenAuf3(st: java.sql.Statement) {
        verbindung.autoCommit = false
        try {
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS lieblingsgenre (
                    benutzer TEXT NOT NULL,
                    schluessel TEXT NOT NULL,
                    rang INTEGER NOT NULL,
                    PRIMARY KEY (benutzer, schluessel)
                )
                """.trimIndent(),
            )
            st.execute("CREATE TABLE IF NOT EXISTS vorschlag_cache (benutzer TEXT PRIMARY KEY, json TEXT NOT NULL, erstellt INTEGER NOT NULL)")
            st.execute("CREATE TABLE IF NOT EXISTS aufloesung (schluessel TEXT PRIMARY KEY, fund_json TEXT, erstellt INTEGER NOT NULL)")
            st.execute("PRAGMA user_version = 3")
            verbindung.commit()
        } catch (e: Exception) {
            verbindung.rollback()
            throw e
        } finally {
            verbindung.autoCommit = true
        }
    }

    /**
     * Version 4: gesperrte Angebote je Benutzer und Fund («Falsches Buch»). [angebot_schluessel] ist die
     * Shelfmark-`source_id` (bleibt im Server). Bestehende Tabellen bleiben unverändert.
     */
    private fun migrierenAuf4(st: java.sql.Statement) {
        verbindung.autoCommit = false
        try {
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS gesperrt (
                    benutzer TEXT NOT NULL,
                    quelle_id TEXT NOT NULL,
                    angebot_schluessel TEXT NOT NULL,
                    erstellt INTEGER NOT NULL,
                    PRIMARY KEY (benutzer, quelle_id, angebot_schluessel)
                )
                """.trimIndent(),
            )
            st.execute("PRAGMA user_version = 4")
            verbindung.commit()
        } catch (e: Exception) {
            verbindung.rollback()
            throw e
        } finally {
            verbindung.autoCommit = true
        }
    }

    /** Version 5: dauerhafte Cover-Zuordnungen (`CoverDb`), damit Cover-IDs Neustarts überstehen. */
    private fun migrierenAuf5(st: java.sql.Statement) {
        verbindung.autoCommit = false
        try {
            st.execute("CREATE TABLE IF NOT EXISTS cover (id TEXT PRIMARY KEY, pfad TEXT NOT NULL, zuletzt INTEGER NOT NULL)")
            st.execute("PRAGMA user_version = 5")
            verbindung.commit()
        } catch (e: Exception) {
            verbindung.rollback()
            throw e
        } finally {
            verbindung.autoCommit = true
        }
    }

    /**
     * Version 6: Web-Sitzungen (`WebSitzungen`). [hash] ist sha256 der Sitzungs-ID als Hex, die rohe ID
     * steht nie in der Datenbank. Bestehende Tabellen bleiben unverändert.
     */
    private fun migrierenAuf6(st: java.sql.Statement) {
        verbindung.autoCommit = false
        try {
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS web_sitzung (
                    hash TEXT PRIMARY KEY,
                    abs_token TEXT NOT NULL,
                    benutzer TEXT NOT NULL,
                    erstellt INTEGER NOT NULL,
                    zuletzt INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            st.execute("PRAGMA user_version = 6")
            verbindung.commit()
        } catch (e: Exception) {
            verbindung.rollback()
            throw e
        } finally {
            verbindung.autoCommit = true
        }
    }

    /**
     * Version 7: eigene Bibliothek (`BibliothekDb`): Wurzeln, Bücher mit Personen, Reihen, Dateien,
     * Spuren und Kapiteln, Ignorierliste und Volltextsuche. Kindtabellen folgen Löschen und
     * ID-Umschreibung des Buchs. `buch.nr` ist die stabile Zeilennummer (Alias der rowid, übersteht VACUUM)
     * und zugleich die rowid in `buch_fts`; so geht Ersetzen und Suchen ohne Tabellenscan, und die Suche
     * folgt einer ID-Umschreibung. Bestehende Tabellen bleiben unverändert; alles in einer Transaktion.
     */
    private fun migrierenAuf7(st: java.sql.Statement) {
        val kind = "buch TEXT NOT NULL REFERENCES buch(id) ON DELETE CASCADE ON UPDATE CASCADE"
        verbindung.autoCommit = false
        try {
            st.execute("CREATE TABLE IF NOT EXISTS wurzel (id INTEGER PRIMARY KEY, pfad TEXT NOT NULL UNIQUE, art TEXT NOT NULL)")
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS buch (
                    nr INTEGER PRIMARY KEY,
                    id TEXT NOT NULL UNIQUE,
                    wurzel INTEGER NOT NULL REFERENCES wurzel(id),
                    relpfad TEXT NOT NULL,
                    ist_datei INTEGER NOT NULL,
                    dev INTEGER,
                    ino INTEGER,
                    fingerprint TEXT,
                    groesse INTEGER,
                    format TEXT NOT NULL,
                    titel TEXT NOT NULL,
                    untertitel TEXT,
                    beschreibung_html TEXT,
                    beschreibung TEXT,
                    isbn TEXT,
                    asin TEXT,
                    sprache TEXT,
                    verlag TEXT,
                    jahr TEXT,
                    genres TEXT NOT NULL DEFAULT '[]',
                    tags TEXT NOT NULL DEFAULT '[]',
                    dauer REAL,
                    cover TEXT,
                    cover_hash TEXT,
                    hinzugefuegt INTEGER NOT NULL,
                    geaendert INTEGER NOT NULL,
                    gescannt INTEGER NOT NULL,
                    fehlt_seit INTEGER,
                    ungueltig INTEGER NOT NULL DEFAULT 0,
                    von_hand TEXT NOT NULL DEFAULT '[]',
                    UNIQUE (wurzel, relpfad)
                )
                """.trimIndent(),
            )
            st.execute("CREATE INDEX IF NOT EXISTS buch_dev_ino ON buch(dev, ino)")
            st.execute("CREATE INDEX IF NOT EXISTS buch_fingerprint ON buch(fingerprint)")
            st.execute("CREATE INDEX IF NOT EXISTS buch_fehlt_seit ON buch(fehlt_seit)")
            st.execute("CREATE TABLE IF NOT EXISTS buch_person ($kind, name TEXT NOT NULL, rolle TEXT NOT NULL, pos INTEGER NOT NULL)")
            st.execute("CREATE INDEX IF NOT EXISTS buch_person_buch ON buch_person(buch)")
            st.execute("CREATE INDEX IF NOT EXISTS buch_person_name ON buch_person(name)")
            st.execute("CREATE TABLE IF NOT EXISTS buch_reihe ($kind, name TEXT NOT NULL, folge TEXT, pos INTEGER NOT NULL)")
            st.execute("CREATE INDEX IF NOT EXISTS buch_reihe_buch ON buch_reihe(buch)")
            st.execute("CREATE INDEX IF NOT EXISTS buch_reihe_name ON buch_reihe(name)")
            st.execute(
                "CREATE TABLE IF NOT EXISTS datei ($kind, relpfad TEXT NOT NULL, dev INTEGER, ino INTEGER, " +
                    "groesse INTEGER NOT NULL, mtime INTEGER NOT NULL, art TEXT NOT NULL, PRIMARY KEY (buch, relpfad))",
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS spur ($kind, idx INTEGER NOT NULL, datei TEXT NOT NULL, start REAL NOT NULL, " +
                    "dauer REAL NOT NULL, mime TEXT NOT NULL, PRIMARY KEY (buch, idx))",
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS kapitel ($kind, idx INTEGER NOT NULL, start REAL NOT NULL, ende REAL NOT NULL, " +
                    "titel TEXT NOT NULL, PRIMARY KEY (buch, idx))",
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS ignoriert (pfad TEXT NOT NULL UNIQUE, dev INTEGER, ino INTEGER, grund TEXT NOT NULL, seit INTEGER NOT NULL)",
            )
            st.execute(
                "CREATE VIRTUAL TABLE IF NOT EXISTS buch_fts USING fts5(buch UNINDEXED, titel, personen, reihe, beschreibung, " +
                    "tokenize='unicode61 remove_diacritics 2', prefix='2 3')",
            )
            st.execute("PRAGMA user_version = 7")
            verbindung.commit()
        } catch (e: Exception) {
            verbindung.rollback()
            throw e
        } finally {
            verbindung.autoCommit = true
        }
    }

    /**
     * Version 8: `fortschritt_lokal`, der Lesestand je ABS-Benutzer für Bücher der eigenen Bibliothek, die
     * Audiobookshelf nicht kennt (E19). Bücher mit ABS-Gegenstück behalten ihren Fortschritt in ABS.
     * Folgt Löschen und ID-Umschreibung des Buchs wie die anderen Kindtabellen.
     */
    private fun migrierenAuf8(st: java.sql.Statement) {
        verbindung.autoCommit = false
        try {
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS fortschritt_lokal (
                    benutzer TEXT NOT NULL,
                    buch TEXT NOT NULL REFERENCES buch(id) ON DELETE CASCADE ON UPDATE CASCADE,
                    anteil REAL NOT NULL,
                    locator TEXT,
                    fertig INTEGER NOT NULL DEFAULT 0,
                    fertig_am INTEGER,
                    sekunden REAL,
                    aktualisiert INTEGER NOT NULL,
                    PRIMARY KEY (benutzer, buch)
                )
                """.trimIndent(),
            )
            st.execute("CREATE INDEX IF NOT EXISTS fortschritt_lokal_buch ON fortschritt_lokal(buch)")
            st.execute("PRAGMA user_version = 8")
            verbindung.commit()
        } catch (e: Exception) {
            verbindung.rollback()
            throw e
        } finally {
            verbindung.autoCommit = true
        }
    }

    /**
     * Version 9: Teilwort-Suche (E13). `buch_tri` ist eine FTS5-Tabelle mit Trigrammen über denselben schon
     * normalisierten Suchtext wie `buch_fts` (Titel, Personen, Reihe; die Beschreibung nicht, wie in 0.8.0),
     * rowid = `buch.nr`. Bestehende Bücher werden aus `buch_fts` befüllt. Ein Trigger entfernt beim Löschen
     * eines Buchs dessen Zeilen aus beiden Suchtabellen. Alles in einer Transaktion.
     */
    private fun migrierenAuf9(st: java.sql.Statement) {
        verbindung.autoCommit = false
        try {
            st.execute(
                "CREATE VIRTUAL TABLE IF NOT EXISTS buch_tri USING fts5(titel, personen, reihe, " +
                    "tokenize='trigram remove_diacritics 1')",
            )
            st.execute("DELETE FROM buch_tri")
            st.execute("INSERT INTO buch_tri (rowid, titel, personen, reihe) SELECT rowid, titel, personen, reihe FROM buch_fts")
            st.execute(
                "CREATE TRIGGER IF NOT EXISTS buch_suche_loeschen AFTER DELETE ON buch BEGIN " +
                    "DELETE FROM buch_fts WHERE rowid = old.nr; DELETE FROM buch_tri WHERE rowid = old.nr; END",
            )
            st.execute("PRAGMA user_version = 9")
            verbindung.commit()
        } catch (e: Exception) {
            verbindung.rollback()
            throw e
        } finally {
            verbindung.autoCommit = true
        }
    }

    /**
     * Version 10 (Fix-Welle C):
     * - `wartet_auf_abs`: neue Bücher, für die ABS noch kein Item meldet, mit dem ersten Sichtzeitpunkt. Der Scanner
     *   legt sie erst an, wenn ABS sie kennt (dann mit der ABS-ID) oder die Wartezeit um ist (dann mit eigener ID).
     * - `buch.abs_id_offen`: 1 = die ID stammt nicht (sicher) aus ABS; ein späterer Vollscan darf sie auf die
     *   ABS-ID umschlüsseln. Bestehende Bücher bekommen 1 (Herkunft unbekannt, der nächste Abgleich klärt es).
     * - `buch.erneut_lesen`: 1 = ungültig nur wegen Zeitüberschreitung/Auslastung; der nächste Lauf liest neu.
     * Alles in einer Transaktion.
     */
    private fun migrierenAuf10(st: java.sql.Statement) {
        verbindung.autoCommit = false
        try {
            st.execute(
                "CREATE TABLE IF NOT EXISTS wartet_auf_abs (wurzel INTEGER NOT NULL, relpfad TEXT NOT NULL, " +
                    "erstmals INTEGER NOT NULL, PRIMARY KEY (wurzel, relpfad))",
            )
            val spalten = st.executeQuery("PRAGMA table_info(buch)").use { rs ->
                buildList { while (rs.next()) add(rs.getString("name")) }
            }
            if ("abs_id_offen" !in spalten) {
                st.execute("ALTER TABLE buch ADD COLUMN abs_id_offen INTEGER NOT NULL DEFAULT 0")
                st.execute("UPDATE buch SET abs_id_offen = 1")
            }
            if ("erneut_lesen" !in spalten) st.execute("ALTER TABLE buch ADD COLUMN erneut_lesen INTEGER NOT NULL DEFAULT 0")
            st.execute("PRAGMA user_version = 10")
            verbindung.commit()
        } catch (e: Exception) {
            verbindung.rollback()
            throw e
        } finally {
            verbindung.autoCommit = true
        }
    }

    /**
     * Version 11 (Review Fix-Welle C):
     * - `wartet_auf_abs.gewartet`/`zuletzt`: Die Wartezeit zählt nur, solange ABS erreichbar ist. `zuletzt` ist die
     *   letzte erfolgreiche Prüfung (NULL = pausiert); bestehende Einträge zählen ab `erstmals` weiter.
     * - `buch.erneut_versuche`/`erneut_ab`: begrenztes, gestaffeltes Neulesen nach Zeitüberschreitungen.
     * - `zustand`: einfache Schlüssel/Wert-Marken (z. B. erster vollständiger Vollscan).
     * `buch.abs_id_offen` kennt ab hier auch 2 (eigene ID, gegen ABS geprüft, bleibt eigen). Eine Transaktion.
     */
    private fun migrierenAuf11(st: java.sql.Statement) {
        verbindung.autoCommit = false
        try {
            fun spalten(tabelle: String) = st.executeQuery("PRAGMA table_info($tabelle)").use { rs ->
                buildList { while (rs.next()) add(rs.getString("name")) }
            }
            val warten = spalten("wartet_auf_abs")
            if ("gewartet" !in warten) st.execute("ALTER TABLE wartet_auf_abs ADD COLUMN gewartet INTEGER NOT NULL DEFAULT 0")
            if ("zuletzt" !in warten) {
                st.execute("ALTER TABLE wartet_auf_abs ADD COLUMN zuletzt INTEGER")
                st.execute("UPDATE wartet_auf_abs SET zuletzt = erstmals")
            }
            val buch = spalten("buch")
            if ("erneut_versuche" !in buch) st.execute("ALTER TABLE buch ADD COLUMN erneut_versuche INTEGER NOT NULL DEFAULT 0")
            if ("erneut_ab" !in buch) st.execute("ALTER TABLE buch ADD COLUMN erneut_ab INTEGER")
            st.execute("CREATE TABLE IF NOT EXISTS zustand (schluessel TEXT PRIMARY KEY, wert TEXT NOT NULL)")
            st.execute("PRAGMA user_version = 11")
            verbindung.commit()
        } catch (e: Exception) {
            verbindung.rollback()
            throw e
        } finally {
            verbindung.autoCommit = true
        }
    }

    /**
     * Version 12 (Etappe 2): eigene Konten (`benutzer`, `token`), eigener Fortschritt (`fortschritt`), Cache der
     * Metadaten-Anbieter (`anbieter_cache`), Ignorierliste mit Wurzel und Grösse/Fingerprint, `web_sitzung.token_hash`.
     *
     * - `ignoriert` neu: Ein alter absoluter Pfad geht über das Präfix an seine Wurzel, ein relativer gilt für jede
     *   Wurzel; Zeilen ohne Zuordnung fallen weg (WARN mit Anzahl).
     * - `buch` wird nach dem SQLite-Ablauf «12 Schritte» neu aufgebaut: dieselben Spalten und `nr` (rowid von
     *   `buch_fts`/`buch_tri`), aber statt `UNIQUE (wurzel, relpfad)` der Teilindex `buch_pfad … WHERE fehlt_seit IS NULL`
     *   (Entscheid 14). Die Kindtabellen verweisen über den Namen und bleiben unberührt (samt ON UPDATE CASCADE).
     *   Dafür sind die Fremdschlüssel während des Umbaus aus (nur ausserhalb einer Transaktion umschaltbar);
     *   `foreign_key_check` muss vor dem Commit leer sein.
     * Alles in einer Transaktion; danach sind die Fremdschlüssel wieder an, auch nach einem Fehler. Ein zweiter Lauf
     * (Version zurückgesetzt) lässt schon umgebaute Tabellen stehen; `buch` wird dann nochmals gleich aufgebaut.
     */
    private fun migrierenAuf12(st: java.sql.Statement) {
        st.execute("PRAGMA foreign_keys = OFF")
        verbindung.autoCommit = false
        try {
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS benutzer (
                    id TEXT PRIMARY KEY,
                    name TEXT NOT NULL,
                    name_klein TEXT NOT NULL UNIQUE,
                    pw_hash TEXT NOT NULL,
                    typ TEXT NOT NULL CHECK (typ IN ('admin','normal')),
                    darf_aendern INTEGER NOT NULL DEFAULT 0,
                    darf_loeschen INTEGER NOT NULL DEFAULT 0,
                    darf_hochladen INTEGER NOT NULL DEFAULT 0,
                    aktiv INTEGER NOT NULL DEFAULT 1,
                    erstellt INTEGER NOT NULL,
                    zuletzt_gesehen INTEGER
                )
                """.trimIndent(),
            )
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS token (
                    hash TEXT PRIMARY KEY,
                    benutzer TEXT NOT NULL REFERENCES benutzer(id) ON DELETE CASCADE,
                    geraet TEXT NOT NULL,
                    erstellt INTEGER NOT NULL,
                    zuletzt_genutzt INTEGER
                )
                """.trimIndent(),
            )
            st.execute("CREATE INDEX IF NOT EXISTS token_benutzer ON token(benutzer)")
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS fortschritt (
                    benutzer TEXT NOT NULL REFERENCES benutzer(id) ON DELETE CASCADE,
                    buch TEXT NOT NULL REFERENCES buch(id) ON DELETE CASCADE ON UPDATE CASCADE,
                    sekunden REAL,
                    dauer REAL,
                    anteil REAL NOT NULL,
                    locator TEXT,
                    fertig INTEGER NOT NULL DEFAULT 0,
                    fertig_am INTEGER,
                    begonnen INTEGER NOT NULL,
                    aktualisiert INTEGER NOT NULL,
                    PRIMARY KEY (benutzer, buch)
                )
                """.trimIndent(),
            )
            st.execute("CREATE INDEX IF NOT EXISTS fortschritt_buch ON fortschritt(buch)")
            st.execute(
                "CREATE TABLE IF NOT EXISTS anbieter_cache (anbieter TEXT NOT NULL, schluessel TEXT NOT NULL, " +
                    "json TEXT NOT NULL, geholt_am INTEGER NOT NULL, PRIMARY KEY (anbieter, schluessel))",
            )
            // Wiederholbar wie die früheren Schritte: schon umgebaute Teile bleiben, wie sie sind.
            fun spalten(tabelle: String) = st.executeQuery("PRAGMA table_info($tabelle)").use { rs ->
                buildList { while (rs.next()) add(rs.getString("name")) }
            }
            if ("wurzel" !in spalten("ignoriert")) ignoriertNeu(st)
            if ("token_hash" !in spalten("web_sitzung")) {
                st.execute("ALTER TABLE web_sitzung ADD COLUMN token_hash TEXT REFERENCES token(hash) ON DELETE CASCADE")
            }
            buchNeuAufbauen(st)
            val verwaist = st.executeQuery("PRAGMA foreign_key_check").use { rs ->
                buildList { while (rs.next()) add("${rs.getString(1)}→${rs.getString(3)}") }
            }
            if (verwaist.isNotEmpty()) {
                throw IllegalStateException("Schema 12: ${verwaist.size} verwaiste Verweise (${verwaist.distinct().take(5)}), nichts geändert")
            }
            st.execute("PRAGMA user_version = 12")
            verbindung.commit()
        } catch (e: Exception) {
            verbindung.rollback()
            throw e
        } finally {
            verbindung.autoCommit = true
            st.execute("PRAGMA foreign_keys = ON")
        }
    }

    /** Teil von [migrierenAuf12]: `ignoriert` mit Wurzel-Spalte, alte Zeilen abgebildet. */
    private fun ignoriertNeu(st: java.sql.Statement) {
        st.execute(
            """
            CREATE TABLE ignoriert_neu (
                id INTEGER PRIMARY KEY,
                wurzel INTEGER NOT NULL REFERENCES wurzel(id),
                relpfad TEXT NOT NULL,
                dev INTEGER,
                ino INTEGER,
                groesse INTEGER,
                fingerprint TEXT,
                titel TEXT,
                grund TEXT NOT NULL,
                seit INTEGER NOT NULL,
                UNIQUE (wurzel, relpfad)
            )
            """.trimIndent(),
        )
        val wurzeln = st.executeQuery("SELECT id, pfad FROM wurzel ORDER BY id").use { rs ->
            buildList { while (rs.next()) add(rs.getLong(1) to rs.getString(2)) }
        }
        class Alt(val pfad: String, val dev: Long?, val ino: Long?, val grund: String, val seit: Long)
        val alte = st.executeQuery("SELECT pfad, dev, ino, grund, seit FROM ignoriert ORDER BY rowid").use { rs ->
            buildList {
                while (rs.next()) {
                    add(Alt(rs.getString(1), langOderNull(rs, 2), langOderNull(rs, 3), rs.getString(4), rs.getLong(5)))
                }
            }
        }
        var weg = 0
        verbindung.prepareStatement(
            "INSERT INTO ignoriert_neu (wurzel, relpfad, dev, ino, grund, seit) VALUES (?, ?, ?, ?, ?, ?) " +
                "ON CONFLICT (wurzel, relpfad) DO NOTHING",
        ).use { ps ->
            for (a in alte) {
                val ziele = ignoriertZiele(a.pfad, wurzeln)
                if (ziele.isEmpty()) weg++
                for ((wurzel, rel) in ziele) {
                    ps.setLong(1, wurzel); ps.setString(2, rel)
                    if (a.dev == null) ps.setNull(3, Types.INTEGER) else ps.setLong(3, a.dev)
                    if (a.ino == null) ps.setNull(4, Types.INTEGER) else ps.setLong(4, a.ino)
                    ps.setString(5, a.grund); ps.setLong(6, a.seit)
                    ps.executeUpdate()
                }
            }
        }
        if (weg > 0) log.warn("Schema 12: {} Einträge der Ignorierliste ohne passende Wurzel fallen weg", weg)
        st.execute("DROP TABLE ignoriert")
        st.execute("ALTER TABLE ignoriert_neu RENAME TO ignoriert")
    }

    /**
     * Teil von [migrierenAuf12]: `buch` ohne Tabellen-`UNIQUE (wurzel, relpfad)` neu aufbauen (SQLite «12 Schritte»),
     * Spalten und `nr` gleich; Indizes, Trigger und Teilindex `buch_pfad` neu.
     */
    private fun buchNeuAufbauen(st: java.sql.Statement) {
        st.execute(
            """
            CREATE TABLE buch_neu (
                nr INTEGER PRIMARY KEY,
                id TEXT NOT NULL UNIQUE,
                wurzel INTEGER NOT NULL REFERENCES wurzel(id),
                relpfad TEXT NOT NULL,
                ist_datei INTEGER NOT NULL,
                dev INTEGER,
                ino INTEGER,
                fingerprint TEXT,
                groesse INTEGER,
                format TEXT NOT NULL,
                titel TEXT NOT NULL,
                untertitel TEXT,
                beschreibung_html TEXT,
                beschreibung TEXT,
                isbn TEXT,
                asin TEXT,
                sprache TEXT,
                verlag TEXT,
                jahr TEXT,
                genres TEXT NOT NULL DEFAULT '[]',
                tags TEXT NOT NULL DEFAULT '[]',
                dauer REAL,
                cover TEXT,
                cover_hash TEXT,
                hinzugefuegt INTEGER NOT NULL,
                geaendert INTEGER NOT NULL,
                gescannt INTEGER NOT NULL,
                fehlt_seit INTEGER,
                ungueltig INTEGER NOT NULL DEFAULT 0,
                von_hand TEXT NOT NULL DEFAULT '[]',
                abs_id_offen INTEGER NOT NULL DEFAULT 0,
                erneut_lesen INTEGER NOT NULL DEFAULT 0,
                erneut_versuche INTEGER NOT NULL DEFAULT 0,
                erneut_ab INTEGER
            )
            """.trimIndent(),
        )
        fun spalten(tabelle: String) = st.executeQuery("PRAGMA table_info($tabelle)").use { rs ->
            buildList { while (rs.next()) add(rs.getString("name")) }
        }
        val neu = spalten("buch_neu")
        val alt = spalten("buch")
        // Eine unbekannte Spalte ginge beim Kopieren still verloren: lieber abbrechen (Rollback).
        check(alt.toSet() == neu.toSet()) { "Schema 12: Spalten von buch unerwartet: ${alt - neu.toSet()} / ${neu - alt.toSet()}" }
        val liste = neu.joinToString()
        st.execute("INSERT INTO buch_neu ($liste) SELECT $liste FROM buch")
        // Mit Fremdschlüsseln aus löscht DROP keine Kindzeilen; der Such-Trigger fällt mit der Tabelle.
        st.execute("DROP TABLE buch")
        st.execute("ALTER TABLE buch_neu RENAME TO buch")
        st.execute("CREATE INDEX buch_dev_ino ON buch(dev, ino)")
        st.execute("CREATE INDEX buch_fingerprint ON buch(fingerprint)")
        st.execute("CREATE INDEX buch_fehlt_seit ON buch(fehlt_seit)")
        st.execute("CREATE UNIQUE INDEX buch_pfad ON buch(wurzel, relpfad) WHERE fehlt_seit IS NULL")
        st.execute(
            "CREATE TRIGGER buch_suche_loeschen AFTER DELETE ON buch BEGIN " +
                "DELETE FROM buch_fts WHERE rowid = old.nr; DELETE FROM buch_tri WHERE rowid = old.nr; END",
        )
    }

    private fun langOderNull(rs: ResultSet, spalte: Int): Long? = rs.getLong(spalte).takeUnless { rs.wasNull() }

    @Synchronized
    fun anlegen(
        benutzer: String,
        quelleId: String,
        titel: String,
        autoren: List<String>,
        art: Art,
        shelfmarkId: String?,
        jetzt: Long = System.currentTimeMillis(),
    ): Anfrage {
        val sql = """
            INSERT INTO anfrage (benutzer, quelle_id, titel, autoren_json, art, stand, shelfmark_id, erstellt, aktualisiert)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
        """.trimIndent()
        val id = verbindung.prepareStatement(sql).use { ps ->
            ps.setString(1, benutzer)
            ps.setString(2, quelleId)
            ps.setString(3, titel)
            ps.setString(4, LiberJson.encodeToString(autorenListe, autoren))
            ps.setString(5, art.name)
            ps.setString(6, AnfrageStand.WARTET.name)
            ps.setString(7, shelfmarkId)
            ps.setLong(8, jetzt)
            ps.setLong(9, jetzt)
            ps.executeUpdate()
            ps.generatedKeys.use { rs -> rs.next(); rs.getLong(1) }
        }
        return Anfrage(id, quelleId, titel, autoren, art, AnfrageStand.WARTET, null, null, null, jetzt)
    }

    /**
     * Legt die Anfrage an, ausser [benutzer] hat schon eine offene mit derselben Shelfmark-Aufgabe
     * (Doppeltipp, zweiter Versuch nach Zeitüberschreitung): dann diese.
     */
    @Synchronized
    fun anlegenFallsNeu(
        benutzer: String,
        quelleId: String,
        titel: String,
        autoren: List<String>,
        art: Art,
        shelfmarkId: String,
        jetzt: Long = System.currentTimeMillis(),
    ): Anfrage = offeneMitAufgabe(benutzer, shelfmarkId) ?: anlegen(benutzer, quelleId, titel, autoren, art, shelfmarkId, jetzt)

    /** Offene (wartend, ladend, fertig und noch verfolgt) Anfrage von [benutzer] zu [shelfmarkId]. */
    @Synchronized
    fun offeneMitAufgabe(benutzer: String, shelfmarkId: String): Anfrage? =
        abfragen(
            """
            SELECT * FROM anfrage
            WHERE benutzer = ? AND shelfmark_id = ? AND stand IN ('WARTET', 'LAEDT', 'FERTIG') AND ursache IS NULL
            ORDER BY id DESC
            """.trimIndent(),
            benutzer, shelfmarkId,
        ).firstOrNull()?.anfrage

    /** Alle Anfragen des Benutzers, neueste zuerst. */
    @Synchronized
    fun fuerBenutzer(benutzer: String): List<Anfrage> =
        abfragen("SELECT * FROM anfrage WHERE benutzer = ? ORDER BY erstellt DESC, id DESC", benutzer)
            .map { it.anfrage }

    /** Die Anfrage [id], nur wenn sie [benutzer] gehört. */
    @Synchronized
    fun eigene(benutzer: String, id: Long): Anfrage? =
        abfragen("SELECT * FROM anfrage WHERE benutzer = ? AND id = ?", benutzer, id).firstOrNull()?.anfrage

    /** Die Zeile zu [id] samt Shelfmark-ID, nur wenn sie [benutzer] gehört. */
    @Synchronized
    fun eigeneZeile(benutzer: String, id: Long): AnfrageZeile? =
        abfragen("SELECT * FROM anfrage WHERE benutzer = ? AND id = ?", benutzer, id).firstOrNull()

    /**
     * Was der Abgleich noch verfolgt: wartend oder ladend immer, fertig (noch nicht in der
     * Bibliothek) nur, wenn es nach [seit] fertig wurde. Älteste zuerst.
     */
    @Synchronized
    fun offene(seit: Long): List<AnfrageZeile> =
        abfragen(
            """
            SELECT * FROM anfrage
            WHERE stand IN ('WARTET', 'LAEDT') OR (stand = 'FERTIG' AND ursache IS NULL AND aktualisiert >= ?)
            ORDER BY id
            """.trimIndent(),
            seit,
        )

    /** Fertige Anfragen ohne ABS-Treffer, die vor [grenze] fertig wurden (Suche aufgeben). */
    @Synchronized
    fun fertigeVor(grenze: Long): List<AnfrageZeile> =
        abfragen("SELECT * FROM anfrage WHERE stand = 'FERTIG' AND ursache IS NULL AND aktualisiert < ? ORDER BY id", grenze)

    @Synchronized
    fun aktualisieren(
        id: Long,
        stand: AnfrageStand,
        fortschritt: Double?,
        meldung: String?,
        buchId: String?,
        jetzt: Long = System.currentTimeMillis(),
        ursache: Ursache? = null,
    ) {
        val sql = "UPDATE anfrage SET stand = ?, fortschritt = ?, meldung = ?, buch_id = ?, aktualisiert = ?, ursache = ? WHERE id = ?"
        verbindung.prepareStatement(sql).use { ps ->
            ps.setString(1, stand.name)
            if (fortschritt == null) ps.setNull(2, Types.REAL) else ps.setDouble(2, fortschritt)
            ps.setString(3, meldung?.let(::ohneLinks))
            ps.setString(4, buchId)
            ps.setLong(5, jetzt)
            ps.setString(6, ursache?.name)
            ps.setLong(7, id)
            ps.executeUpdate()
        }
    }

    /** Neueste Anfrage von [benutzer], die auf das ABS-Buch [buchId] zeigt; null = nicht über Liber angefordert. */
    @Synchronized
    fun mitBuch(benutzer: String, buchId: String): AnfrageZeile? =
        abfragen("SELECT * FROM anfrage WHERE benutzer = ? AND buch_id = ? ORDER BY id DESC", benutzer, buchId).firstOrNull()

    /**
     * Das Buch [buchId] ist gelöscht: alle Anfragen von [benutzer] darauf werden fehlgeschlagen mit [meldung],
     * nicht wiederholbar und ohne Buch-Verweis. Liefert die Anzahl betroffener Anfragen.
     */
    @Synchronized
    fun buchGeloescht(benutzer: String, buchId: String, meldung: String, jetzt: Long = System.currentTimeMillis()): Int {
        val sql = "UPDATE anfrage SET stand = ?, fortschritt = NULL, meldung = ?, buch_id = NULL, aktualisiert = ?, ursache = ? " +
            "WHERE benutzer = ? AND buch_id = ?"
        return verbindung.prepareStatement(sql).use { ps ->
            ps.setString(1, AnfrageStand.FEHLGESCHLAGEN.name)
            ps.setString(2, meldung)
            ps.setLong(3, jetzt)
            ps.setString(4, Ursache.GELOESCHT.name)
            ps.setString(5, benutzer)
            ps.setString(6, buchId)
            ps.executeUpdate()
        }
    }

    /** Sperrt für [benutzer] das Release [schluessel] (Shelfmark-`source_id`) des Funds [quelleId]. */
    @Synchronized
    fun sperren(benutzer: String, quelleId: String, schluessel: String, jetzt: Long = System.currentTimeMillis()) {
        verbindung.prepareStatement(
            "INSERT OR IGNORE INTO gesperrt (benutzer, quelle_id, angebot_schluessel, erstellt) VALUES (?, ?, ?, ?)",
        ).use { ps ->
            ps.setString(1, benutzer)
            ps.setString(2, quelleId)
            ps.setString(3, schluessel)
            ps.setLong(4, jetzt)
            ps.executeUpdate()
        }
    }

    /** Für [benutzer] gesperrte Releases (`source_id`) des Funds [quelleId]. */
    @Synchronized
    fun gesperrte(benutzer: String, quelleId: String): Set<String> =
        verbindung.prepareStatement("SELECT angebot_schluessel FROM gesperrt WHERE benutzer = ? AND quelle_id = ?").use { ps ->
            ps.setString(1, benutzer)
            ps.setString(2, quelleId)
            ps.executeQuery().use { rs -> buildSet { while (rs.next()) add(rs.getString(1)) } }
        }

    @Synchronized
    override fun close() = verbindung.close()

    private fun abfragen(sql: String, vararg werte: Any): List<AnfrageZeile> =
        verbindung.prepareStatement(sql).use { ps ->
            werte.forEachIndexed { i, w ->
                when (w) {
                    is String -> ps.setString(i + 1, w)
                    is Long -> ps.setLong(i + 1, w)
                    else -> error("Unbekannter Parametertyp")
                }
            }
            ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.zeile()) } }
        }

    private fun ResultSet.zeile(): AnfrageZeile {
        val fortschritt = getDouble("fortschritt").takeUnless { wasNull() }
        val stand = AnfrageStand.valueOf(getString("stand"))
        val ursache = getString("ursache")?.let { u -> Ursache.entries.firstOrNull { it.name == u } }
        val shelfmarkId = getString("shelfmark_id")
        return AnfrageZeile(
            anfrage = Anfrage(
                id = getLong("id"),
                quelleId = getString("quelle_id"),
                titel = getString("titel"),
                autoren = LiberJson.decodeFromString(autorenListe, getString("autoren_json")),
                art = Art.valueOf(getString("art")),
                stand = stand,
                fortschritt = fortschritt,
                // Auch ältere Zeilen: keine Indexer-URLs nach aussen.
                meldung = getString("meldung")?.let(::ohneLinks),
                buchId = getString("buch_id"),
                erstellt = getLong("erstellt"),
                nochmalsMoeglich = stand == AnfrageStand.FEHLGESCHLAGEN && ursache == Ursache.SHELFMARK_FEHLER && shelfmarkId != null,
            ),
            benutzer = getString("benutzer"),
            shelfmarkId = shelfmarkId,
            aktualisiert = getLong("aktualisiert"),
            ursache = ursache,
        )
    }
}
