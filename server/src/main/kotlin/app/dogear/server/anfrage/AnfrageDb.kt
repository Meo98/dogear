package app.dogear.server.anfrage

import app.dogear.shared.Anfrage
import app.dogear.shared.AnfrageStand
import app.dogear.shared.Art
import app.dogear.shared.DogearJson
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.Types

/** Eine Zeile mit den Feldern, die nur der Server braucht (Besitzer, Shelfmark-Aufgabe). */
data class AnfrageZeile(
    val anfrage: Anfrage,
    val benutzer: String,
    val shelfmarkId: String?,
    val aktualisiert: Long,
)

/**
 * Anfragen je ABS-Benutzer in SQLite (`STATE_DIR/dogear.db`). Eine Verbindung, alle Zugriffe
 * synchronisiert; Aufrufer aus Coroutinen gehen über `Dispatchers.IO`.
 */
class AnfrageDb(pfad: Path) : Closeable {

    private val autorenListe = ListSerializer(String.serializer())
    private val verbindung: Connection

    init {
        pfad.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        verbindung = DriverManager.getConnection("jdbc:sqlite:${pfad.toAbsolutePath()}")
        verbindung.createStatement().use { st ->
            st.execute("PRAGMA journal_mode = WAL")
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
            st.execute("PRAGMA user_version = 1")
        }
    }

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
            ps.setString(4, DogearJson.encodeToString(autorenListe, autoren))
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
            WHERE stand IN ('WARTET', 'LAEDT') OR (stand = 'FERTIG' AND aktualisiert >= ?)
            ORDER BY id
            """.trimIndent(),
            seit,
        )

    /** Fertige Anfragen ohne ABS-Treffer, die vor [grenze] fertig wurden (Suche aufgeben). */
    @Synchronized
    fun fertigeVor(grenze: Long): List<AnfrageZeile> =
        abfragen("SELECT * FROM anfrage WHERE stand = 'FERTIG' AND aktualisiert < ? ORDER BY id", grenze)

    @Synchronized
    fun aktualisieren(
        id: Long,
        stand: AnfrageStand,
        fortschritt: Double?,
        meldung: String?,
        buchId: String?,
        jetzt: Long = System.currentTimeMillis(),
    ) {
        val sql = "UPDATE anfrage SET stand = ?, fortschritt = ?, meldung = ?, buch_id = ?, aktualisiert = ? WHERE id = ?"
        verbindung.prepareStatement(sql).use { ps ->
            ps.setString(1, stand.name)
            if (fortschritt == null) ps.setNull(2, Types.REAL) else ps.setDouble(2, fortschritt)
            ps.setString(3, meldung)
            ps.setString(4, buchId)
            ps.setLong(5, jetzt)
            ps.setLong(6, id)
            ps.executeUpdate()
        }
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
        return AnfrageZeile(
            anfrage = Anfrage(
                id = getLong("id"),
                quelleId = getString("quelle_id"),
                titel = getString("titel"),
                autoren = DogearJson.decodeFromString(autorenListe, getString("autoren_json")),
                art = Art.valueOf(getString("art")),
                stand = AnfrageStand.valueOf(getString("stand")),
                fortschritt = fortschritt,
                meldung = getString("meldung"),
                buchId = getString("buch_id"),
                erstellt = getLong("erstellt"),
            ),
            benutzer = getString("benutzer"),
            shelfmarkId = getString("shelfmark_id"),
            aktualisiert = getLong("aktualisiert"),
        )
    }
}
