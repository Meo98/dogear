package app.liber.server.verwaltung.anbieter

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.anfrage.normalisiert
import app.liber.shared.LiberJson
import kotlinx.serialization.builtins.ListSerializer

/** So lange gilt eine gecachte Antwort. */
internal const val ANBIETER_CACHE_MS = 30L * 24 * 3600 * 1000

private val TREFFER_LISTE = ListSerializer(AnbieterTreffer.serializer())

/**
 * Antworten der Anbieter für 30 Tage in `anbieter_cache` (Schema 12), je Anbieter und normalisierter Suche.
 * Nutzt Verbindung und Sperre der Anfrage-Datenbank.
 */
class AnbieterCache(
    private val db: AnfrageDb,
    private val uhr: () -> Long = System::currentTimeMillis,
) {
    /** Gecachte Treffer, nur wenn jünger als 30 Tage und lesbar; sonst null. */
    fun holen(anbieter: String, schluessel: String): List<AnbieterTreffer>? = synchronized(db) {
        db.verbindung.prepareStatement("SELECT json, geholt_am FROM anbieter_cache WHERE anbieter = ? AND schluessel = ?").use { ps ->
            ps.setString(1, anbieter)
            ps.setString(2, schluessel)
            ps.executeQuery().use { rs ->
                if (!rs.next() || uhr() - rs.getLong(2) >= ANBIETER_CACHE_MS) return@use null
                runCatching { LiberJson.decodeFromString(TREFFER_LISTE, rs.getString(1)) }.getOrNull()
            }
        }
    }

    fun ablegen(anbieter: String, schluessel: String, treffer: List<AnbieterTreffer>) = synchronized(db) {
        db.verbindung.prepareStatement(
            "INSERT OR REPLACE INTO anbieter_cache (anbieter, schluessel, json, geholt_am) VALUES (?, ?, ?, ?)",
        ).use { ps ->
            ps.setString(1, anbieter)
            ps.setString(2, schluessel)
            ps.setString(3, LiberJson.encodeToString(TREFFER_LISTE, treffer))
            ps.setLong(4, uhr())
            ps.executeUpdate()
        }
        Unit
    }

    /** Löscht abgelaufene Antworten; gibt ihre Anzahl zurück. */
    fun aufraeumen(): Int = synchronized(db) {
        db.verbindung.prepareStatement("DELETE FROM anbieter_cache WHERE geholt_am <= ?").use { ps ->
            ps.setLong(1, uhr() - ANBIETER_CACHE_MS)
            ps.executeUpdate()
        }
    }

    companion object {
        /** Längste Eingabe, die in einen Schlüssel eingeht (die Routen begrenzen schon auf 300). */
        private const val MAX_EINGABE = 1000

        /** Schlüssel einer Suche: gleiche Suche, anders geschrieben, trifft denselben Eintrag. */
        fun schluessel(titel: String, autor: String): String =
            normalisiert(titel.take(MAX_EINGABE)) + "\u0000" + normalisiert(autor.take(MAX_EINGABE))
    }
}
