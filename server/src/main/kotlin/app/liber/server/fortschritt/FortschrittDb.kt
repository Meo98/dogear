package app.liber.server.fortschritt

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.bibliothek.Lesestand
import org.slf4j.LoggerFactory
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

/**
 * Libers eigener Fortschritt in `liber.db` (Tabelle `fortschritt`, Schema 12, Entscheid 10): eine Zeile je
 * (Benutzer, Buch). Nutzt Verbindung und Sperre der [AnfrageDb]; blockierend, Aufrufer aus Coroutinen gehen über
 * `Dispatchers.IO`.
 */
class FortschrittDb(private val db: AnfrageDb) {
    private val log = LoggerFactory.getLogger(FortschrittDb::class.java)
    private val verbindung get() = db.verbindung

    fun von(benutzer: String, buch: String): Lesestand? = synchronized(db) {
        liste("SELECT * FROM fortschritt WHERE benutzer = ? AND buch = ?", benutzer, buch).firstOrNull()
    }

    /** Alle Stände von [benutzer], zuletzt geänderte zuerst. */
    fun alle(benutzer: String): List<Lesestand> = synchronized(db) {
        liste("SELECT * FROM fortschritt WHERE benutzer = ? ORDER BY aktualisiert DESC, buch", benutzer)
    }

    /**
     * Liest den Stand von [benutzer] für [buch], bildet mit [neu] den nächsten und schreibt ihn, in einer Transaktion
     * unter der Sperre: Gleichzeitiges Setzen verliert nichts. `begonnen` wird nur beim ersten Schreiben gesetzt
     * (= `aktualisiert`), [dauer] null lässt die gespeicherte Dauer stehen. Wirft [neu], wird nichts geschrieben.
     */
    fun aendern(benutzer: String, buch: String, dauer: Double?, neu: (Lesestand?) -> Lesestand): Lesestand = synchronized(db) {
        transaktion {
            val l = neu(von(benutzer, buch))
            require(l.buchId == buch) { "Lesestand für ein anderes Buch" }
            verbindung.prepareStatement(
                "INSERT INTO fortschritt (benutzer, buch, sekunden, dauer, anteil, locator, fertig, fertig_am, begonnen, aktualisiert) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (benutzer, buch) DO UPDATE SET " +
                    "sekunden = excluded.sekunden, dauer = COALESCE(excluded.dauer, fortschritt.dauer), " +
                    "anteil = excluded.anteil, locator = excluded.locator, fertig = excluded.fertig, " +
                    "fertig_am = excluded.fertig_am, aktualisiert = excluded.aktualisiert",
            ).use { ps ->
                ps.setString(1, benutzer)
                ps.setString(2, buch)
                ps.zahlOderNull(3, l.sekunden)
                ps.zahlOderNull(4, dauer?.takeIf { it.isFinite() && it > 0 })
                ps.setDouble(5, l.anteil)
                if (l.locator == null) ps.setNull(6, Types.VARCHAR) else ps.setString(6, l.locator)
                ps.setInt(7, if (l.fertig) 1 else 0)
                if (l.fertigAm == null) ps.setNull(8, Types.INTEGER) else ps.setLong(8, l.fertigAm)
                ps.setLong(9, l.aktualisiert)
                ps.setLong(10, l.aktualisiert)
                ps.executeUpdate()
            }
            l
        }
    }

    /**
     * Übernahme aus ABS (Etappe 3, Entscheid 11): schreibt [z] für [benutzer] und [buch] nur, wenn noch keine Zeile
     * steht oder `z.aktualisiert >= vorhanden.aktualisiert` (Gleichstand: ABS gewinnt). Bei Gleichstand ohne
     * Unterschied in einem Wert wird nichts geschrieben (F14). [dauer] null oder ≤ 0 lässt die gespeicherte Dauer
     * stehen; `begonnen` ist der ABS-Wert. true, wenn sich die Zeile geändert hat.
     */
    fun uebernehmen(benutzer: String, buch: String, z: Lesestand, dauer: Double?, begonnen: Long): Boolean = synchronized(db) {
        require(z.buchId == buch) { "Lesestand für ein anderes Buch" }
        val d = dauer?.takeIf { it.isFinite() && it > 0 }
        transaktion {
            val alt = verbindung.prepareStatement(
                "SELECT sekunden, dauer, anteil, locator, fertig, fertig_am, begonnen, aktualisiert FROM fortschritt " +
                    "WHERE benutzer = ? AND buch = ?",
            ).use { ps ->
                ps.setString(1, benutzer)
                ps.setString(2, buch)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) {
                        null
                    } else {
                        listOf(
                            rs.getDouble(1).takeUnless { rs.wasNull() }, rs.getDouble(2).takeUnless { rs.wasNull() },
                            rs.getDouble(3), rs.getString(4), rs.getInt(5) != 0, rs.getLong(6).takeUnless { rs.wasNull() },
                            rs.getLong(7), rs.getLong(8),
                        )
                    }
                }
            }
            if (alt != null) {
                val altAktualisiert = alt[7] as Long
                if (z.aktualisiert < altAktualisiert) return@transaktion false
                val neu = listOf(z.sekunden, d ?: alt[1], z.anteil, z.locator, z.fertig, z.fertigAm, begonnen, z.aktualisiert)
                if (neu == alt) return@transaktion false
            }
            verbindung.prepareStatement(
                "INSERT INTO fortschritt (benutzer, buch, sekunden, dauer, anteil, locator, fertig, fertig_am, begonnen, aktualisiert) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (benutzer, buch) DO UPDATE SET " +
                    "sekunden = excluded.sekunden, dauer = COALESCE(excluded.dauer, fortschritt.dauer), " +
                    "anteil = excluded.anteil, locator = excluded.locator, fertig = excluded.fertig, " +
                    "fertig_am = excluded.fertig_am, begonnen = excluded.begonnen, aktualisiert = excluded.aktualisiert",
            ).use { ps ->
                ps.setString(1, benutzer)
                ps.setString(2, buch)
                ps.zahlOderNull(3, z.sekunden)
                ps.zahlOderNull(4, d)
                ps.setDouble(5, z.anteil)
                if (z.locator == null) ps.setNull(6, Types.VARCHAR) else ps.setString(6, z.locator)
                ps.setInt(7, if (z.fertig) 1 else 0)
                if (z.fertigAm == null) ps.setNull(8, Types.INTEGER) else ps.setLong(8, z.fertigAm)
                ps.setLong(9, begonnen)
                ps.setLong(10, z.aktualisiert)
                ps.executeUpdate()
            }
            true
        }
    }

    /**
     * Entscheid 10 (W6, P10): kopiert `fortschritt_lokal` (Hybrid, ABS-Benutzer-ID) nach `fortschritt`, nur für
     * Benutzer in `benutzer` und Bücher in `buch`, und nur, wo die lokale Zeile neuer ist oder noch keine eigene steht.
     * `begonnen` einer neuen Zeile = `aktualisiert` der lokalen; eine bestehende behält ihr `begonnen` und ihre Dauer.
     * Die Quelle bleibt unverändert (Rückfall auf den Hybrid bis Etappe 3), ein zweiter Lauf ändert nichts.
     * Übergangene Zeilen stehen einmal als WARN im Log, nur mit ihrer Anzahl. Gibt die Zahl kopierter Zeilen zurück.
     */
    fun lokaleNachtragen(): Int = synchronized(db) {
        transaktion {
            val kopiert = verbindung.prepareStatement(
                """
                INSERT INTO fortschritt (benutzer, buch, sekunden, dauer, anteil, locator, fertig, fertig_am, begonnen, aktualisiert)
                SELECT l.benutzer, l.buch, l.sekunden, NULL, l.anteil, l.locator, l.fertig, l.fertig_am, l.aktualisiert, l.aktualisiert
                FROM fortschritt_lokal l
                JOIN benutzer k ON k.id = l.benutzer
                JOIN buch b ON b.id = l.buch
                WHERE true
                ON CONFLICT (benutzer, buch) DO UPDATE SET
                    sekunden = excluded.sekunden, anteil = excluded.anteil, locator = excluded.locator,
                    fertig = excluded.fertig, fertig_am = excluded.fertig_am, aktualisiert = excluded.aktualisiert
                WHERE excluded.aktualisiert > fortschritt.aktualisiert
                """.trimIndent(),
            ).use { it.executeUpdate() }
            val uebergangen = verbindung.prepareStatement(
                "SELECT count(*) FROM fortschritt_lokal l WHERE NOT EXISTS (SELECT 1 FROM benutzer k WHERE k.id = l.benutzer) " +
                    "OR NOT EXISTS (SELECT 1 FROM buch b WHERE b.id = l.buch)",
            ).use { ps -> ps.executeQuery().use { rs -> rs.next(); rs.getInt(1) } }
            if (uebergangen > 0) {
                log.warn("{} lokale Fortschritte ohne passendes Konto oder Buch nicht übernommen (bleiben in fortschritt_lokal)", uebergangen)
            }
            if (kopiert > 0) log.info("{} lokale Fortschritte in den eigenen Fortschritt übernommen", kopiert)
            kopiert
        }
    }

    private inline fun <T> transaktion(block: () -> T): T {
        verbindung.autoCommit = false
        try {
            val r = block()
            verbindung.commit()
            return r
        } catch (e: Exception) {
            verbindung.rollback()
            throw e
        } finally {
            verbindung.autoCommit = true
        }
    }

    private fun liste(sql: String, vararg werte: String): List<Lesestand> =
        verbindung.prepareStatement(sql).use { ps ->
            werte.forEachIndexed { i, w -> ps.setString(i + 1, w) }
            ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.lesestand()) } }
        }

    private fun ResultSet.lesestand(): Lesestand = Lesestand(
        buchId = getString("buch"),
        anteil = getDouble("anteil"),
        locator = getString("locator"),
        fertig = getInt("fertig") != 0,
        fertigAm = getLong("fertig_am").takeUnless { wasNull() },
        sekunden = getDouble("sekunden").takeUnless { wasNull() },
        aktualisiert = getLong("aktualisiert"),
    )

    private fun PreparedStatement.zahlOderNull(i: Int, wert: Double?) {
        if (wert == null) setNull(i, Types.REAL) else setDouble(i, wert)
    }
}
