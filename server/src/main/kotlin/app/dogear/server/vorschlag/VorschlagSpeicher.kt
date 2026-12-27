package app.dogear.server.vorschlag

import app.dogear.server.anfrage.AnfrageDb
import app.dogear.shared.DogearJson
import app.dogear.shared.Fund
import app.dogear.shared.Vorschlaege
import java.sql.Types

/**
 * Lieblingsgenres und Vorschlags-Cache je ABS-Benutzer sowie gemerkte Auflösungen (für alle gleich),
 * in der Anfrage-Datenbank (Tabellen ab `user_version = 3`). Nutzt deren Verbindung und Sperre.
 */
class VorschlagSpeicher(
    private val db: AnfrageDb,
    private val uhr: () -> Long = System::currentTimeMillis,
) : AufloesungsCache {

    private val verbindung get() = db.verbindung

    /** Lieblingsgenres (Katalog-Schlüssel) in Rangfolge. */
    fun genres(benutzer: String): List<String> = synchronized(db) {
        verbindung.prepareStatement("SELECT schluessel FROM lieblingsgenre WHERE benutzer = ? ORDER BY rang").use { ps ->
            ps.setString(1, benutzer)
            ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } }
        }
    }

    /** Ersetzt die Lieblingsgenres von [benutzer] und leert dessen Vorschlags-Cache. */
    fun genresSetzen(benutzer: String, liste: List<String>) = synchronized(db) {
        val c = verbindung
        c.autoCommit = false
        try {
            c.prepareStatement("DELETE FROM lieblingsgenre WHERE benutzer = ?").use { it.setString(1, benutzer); it.executeUpdate() }
            c.prepareStatement("INSERT INTO lieblingsgenre (benutzer, schluessel, rang) VALUES (?, ?, ?)").use { ps ->
                liste.distinct().forEachIndexed { rang, schluessel ->
                    ps.setString(1, benutzer)
                    ps.setString(2, schluessel)
                    ps.setInt(3, rang)
                    ps.executeUpdate()
                }
            }
            c.prepareStatement("DELETE FROM vorschlag_cache WHERE benutzer = ?").use { it.setString(1, benutzer); it.executeUpdate() }
            c.commit()
        } catch (e: Exception) {
            c.rollback()
            throw e
        } finally {
            c.autoCommit = true
        }
    }

    /** Gecachte Vorschläge von [benutzer] samt Zeitpunkt; null, wenn keine (oder unlesbare) da sind. */
    fun cache(benutzer: String): Pair<Vorschlaege, Long>? = synchronized(db) {
        verbindung.prepareStatement("SELECT json, erstellt FROM vorschlag_cache WHERE benutzer = ?").use { ps ->
            ps.setString(1, benutzer)
            ps.executeQuery().use { rs ->
                if (!rs.next()) return@use null
                val v = runCatching { DogearJson.decodeFromString(Vorschlaege.serializer(), rs.getString(1)) }.getOrNull()
                v?.let { it to rs.getLong(2) }
            }
        }
    }

    /** Markiert den Vorschlags-Cache von [benutzer] als veraltet (bleibt lesbar, wird neu berechnet). */
    fun cacheVeraltet(benutzer: String) = synchronized(db) {
        verbindung.prepareStatement("UPDATE vorschlag_cache SET erstellt = 0 WHERE benutzer = ?").use { ps ->
            ps.setString(1, benutzer)
            ps.executeUpdate()
        }
        Unit
    }

    fun cacheSetzen(benutzer: String, v: Vorschlaege) = synchronized(db) {
        verbindung.prepareStatement("INSERT OR REPLACE INTO vorschlag_cache (benutzer, json, erstellt) VALUES (?, ?, ?)").use { ps ->
            ps.setString(1, benutzer)
            ps.setString(2, DogearJson.encodeToString(Vorschlaege.serializer(), v))
            ps.setLong(3, v.erstellt)
            ps.executeUpdate()
        }
        Unit
    }

    override fun holen(schluessel: String): Pair<Fund?, Long>? = synchronized(db) {
        verbindung.prepareStatement("SELECT fund_json, erstellt FROM aufloesung WHERE schluessel = ?").use { ps ->
            ps.setString(1, schluessel)
            ps.executeQuery().use { rs ->
                if (!rs.next()) return@use null
                val json = rs.getString(1)
                val erstellt = rs.getLong(2)
                if (json == null) {
                    null to erstellt
                } else {
                    // Unlesbar (älteres Format): wie nicht gemerkt behandeln.
                    runCatching { DogearJson.decodeFromString(Fund.serializer(), json) }.getOrNull()?.let { it to erstellt }
                }
            }
        }
    }

    override fun merken(schluessel: String, fund: Fund?) = synchronized(db) {
        verbindung.prepareStatement("INSERT OR REPLACE INTO aufloesung (schluessel, fund_json, erstellt) VALUES (?, ?, ?)").use { ps ->
            ps.setString(1, schluessel)
            if (fund == null) ps.setNull(2, Types.VARCHAR) else ps.setString(2, DogearJson.encodeToString(Fund.serializer(), fund))
            ps.setLong(3, uhr())
            ps.executeUpdate()
        }
        Unit
    }
}

/** Auflösungen nur im Speicher (ohne Datenbank), höchstens 2000 Einträge. */
class FluechtigerAufloesungsCache(private val uhr: () -> Long = System::currentTimeMillis) : AufloesungsCache {
    private val karte = object : LinkedHashMap<String, Pair<Fund?, Long>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Fund?, Long>>) = size > 2000
    }

    @Synchronized
    override fun holen(schluessel: String): Pair<Fund?, Long>? = karte[schluessel]

    @Synchronized
    override fun merken(schluessel: String, fund: Fund?) {
        karte[schluessel] = fund to uhr()
    }
}
