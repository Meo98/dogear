package app.dogear.server.quelle

import app.dogear.server.anfrage.AnfrageDb

/** Cover-Zuordnungen älter als das werden beim Start entfernt (Auflösungen gelten 30 Tage). */
private const val COVER_HALTEN_MS = 60L * 24 * 3600 * 1000

/**
 * [CoverSpeicher] in der Anfrage-Datenbank (Tabelle `cover`, ab `user_version = 5`).
 * Nutzt deren Verbindung und Sperre; räumt beim Erzeugen lange nicht gebrauchte Einträge weg.
 */
class CoverDb(
    private val db: AnfrageDb,
    private val uhr: () -> Long = System::currentTimeMillis,
) : CoverSpeicher {

    init {
        synchronized(db) {
            db.verbindung.prepareStatement("DELETE FROM cover WHERE zuletzt < ?").use { ps ->
                ps.setLong(1, uhr() - COVER_HALTEN_MS)
                ps.executeUpdate()
            }
        }
    }

    override fun pfad(id: String): String? = synchronized(db) {
        db.verbindung.prepareStatement("SELECT pfad FROM cover WHERE id = ?").use { ps ->
            ps.setString(1, id)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
        }
    }

    override fun merken(id: String, pfad: String) = synchronized(db) {
        db.verbindung.prepareStatement("INSERT OR REPLACE INTO cover (id, pfad, zuletzt) VALUES (?, ?, ?)").use { ps ->
            ps.setString(1, id)
            ps.setString(2, pfad)
            ps.setLong(3, uhr())
            ps.executeUpdate()
        }
        Unit
    }
}
