package app.liber.server.web

import app.liber.server.anfrage.AnfrageDb
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/** Name des Sitzungs-Cookies; `__Host-` zwingt Browser zu Secure, Path=/ und ohne Domain. */
const val SITZUNG_COOKIE = "__Host-liber_sitzung"

/** Eine Web-Sitzung ist gültig, solange sie in diesem Zeitraum benutzt wurde. */
const val GUELTIG_MS = 30L * 24 * 60 * 60 * 1000

/** `zuletzt` wird höchstens so oft je Sitzung geschrieben. */
private const val ZULETZT_TAKT_MS = 60L * 60 * 1000

/** So lange bleibt eine aufgelöste Sitzung im Speicher, bevor wieder die Datenbank gefragt wird. */
private const val CACHE_MS = 60_000L

/** Rohe ID: 32 Byte base64url ohne Padding. Alles andere wird gar nicht erst gehasht. */
private val SITZUNG_ID = Regex("[A-Za-z0-9_-]{43}")

/** Was zu einer Web-Sitzung gehört: das ABS-Token bleibt im Server, der Browser hat nur die ID. */
data class WebSitzung(val absToken: String, val benutzer: String)

/**
 * Web-Sitzungen in der Anfrage-Datenbank (Tabelle `web_sitzung` ab `user_version = 6`). Gespeichert
 * wird nur `sha256(id)` als Hex, nie die rohe ID: wer die Datenbank liest, kann damit keine Sitzung
 * übernehmen. Nutzt Verbindung und Sperre der [AnfrageDb]; blockierend, Aufrufer gehen über `Dispatchers.IO`.
 */
class WebSitzungen(
    private val db: AnfrageDb,
    private val uhr: () -> Long = System::currentTimeMillis,
    private val zufall: SecureRandom = SecureRandom(),
) {
    private class Eintrag(val sitzung: WebSitzung, val zuletzt: Long, val geladen: Long)

    /** Cache je Hash; [beenden] entfernt den Eintrag sofort. */
    private val cache = ConcurrentHashMap<String, Eintrag>()

    private val verbindung get() = db.verbindung

    /** Legt eine Sitzung an und liefert die rohe ID (nur für das Cookie). Räumt dabei Abgelaufene weg. */
    fun anlegen(absToken: String, benutzer: String): String {
        val bytes = ByteArray(32).also(zufall::nextBytes)
        val id = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val jetzt = uhr()
        synchronized(db) {
            aufraeumen()
            verbindung.prepareStatement(
                "INSERT INTO web_sitzung (hash, abs_token, benutzer, erstellt, zuletzt) VALUES (?, ?, ?, ?, ?)",
            ).use { ps ->
                ps.setString(1, hash(id))
                ps.setString(2, absToken)
                ps.setString(3, benutzer)
                ps.setLong(4, jetzt)
                ps.setLong(5, jetzt)
                ps.executeUpdate()
            }
        }
        return id
    }

    /** Die Sitzung zu [id]; null, wenn es sie nicht gibt oder sie länger als [GUELTIG_MS] unbenutzt war. */
    fun aufloesen(id: String): WebSitzung? {
        if (!SITZUNG_ID.matches(id)) return null
        val h = hash(id)
        val jetzt = uhr()
        val gecacht = cache[h]
        val eintrag = if (gecacht != null && jetzt - gecacht.geladen < CACHE_MS) gecacht else laden(h, jetzt)
        if (eintrag == null || jetzt - eintrag.zuletzt > GUELTIG_MS) {
            cache.remove(h)
            return null
        }
        val aktuell = if (jetzt - eintrag.zuletzt >= ZULETZT_TAKT_MS) {
            synchronized(db) {
                verbindung.prepareStatement("UPDATE web_sitzung SET zuletzt = ? WHERE hash = ?").use { ps ->
                    ps.setLong(1, jetzt)
                    ps.setString(2, h)
                    ps.executeUpdate()
                }
            }
            Eintrag(eintrag.sitzung, jetzt, eintrag.geladen)
        } else {
            eintrag
        }
        if (cache.size > 1000) cache.entries.removeIf { jetzt - it.value.geladen >= CACHE_MS }
        cache[h] = aktuell
        return aktuell.sitzung
    }

    /** Beendet die Sitzung [id] sofort (auch im Cache). */
    fun beenden(id: String) {
        if (!SITZUNG_ID.matches(id)) return
        val h = hash(id)
        cache.remove(h)
        synchronized(db) {
            verbindung.prepareStatement("DELETE FROM web_sitzung WHERE hash = ?").use { ps ->
                ps.setString(1, h)
                ps.executeUpdate()
            }
        }
    }

    /** Löscht alle Sitzungen, die länger als [GUELTIG_MS] unbenutzt sind. */
    fun aufraeumen() {
        val grenze = uhr() - GUELTIG_MS
        synchronized(db) {
            verbindung.prepareStatement("DELETE FROM web_sitzung WHERE zuletzt < ?").use { ps ->
                ps.setLong(1, grenze)
                ps.executeUpdate()
            }
        }
        cache.entries.removeIf { it.value.zuletzt < grenze }
    }

    private fun laden(h: String, jetzt: Long): Eintrag? = synchronized(db) {
        verbindung.prepareStatement("SELECT abs_token, benutzer, zuletzt FROM web_sitzung WHERE hash = ?").use { ps ->
            ps.setString(1, h)
            ps.executeQuery().use { rs ->
                if (!rs.next()) null else Eintrag(WebSitzung(rs.getString(1), rs.getString(2)), rs.getLong(3), jetzt)
            }
        }
    }

    private fun hash(id: String): String =
        MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.US_ASCII))
            .joinToString("") { "%02x".format(it) }
}
