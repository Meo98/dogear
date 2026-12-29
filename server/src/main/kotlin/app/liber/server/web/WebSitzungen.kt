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

/** Absolute Obergrenze ab `erstellt`, auch wenn die Sitzung ständig benutzt wird (90 Tage). */
const val HOECHSTENS_MS = 90L * 24 * 60 * 60 * 1000

/** `zuletzt` wird höchstens so oft je Sitzung geschrieben. */
private const val ZULETZT_TAKT_MS = 60L * 60 * 1000

/** So lange bleibt eine aufgelöste Sitzung im Speicher, bevor wieder die Datenbank gefragt wird. */
private const val CACHE_MS = 60_000L

/** Rohe ID: 32 Byte base64url ohne Padding. Alles andere wird gar nicht erst gehasht. */
private val SITZUNG_ID = Regex("[A-Za-z0-9_-]{43}")

/**
 * Was zu einer Web-Sitzung gehört; der Browser hat nur die ID. Unter ABS bleibt das ABS-Token im Server
 * ([absToken]); unter eigenen Konten verweist die Sitzung auf den Token mit sha256-Hex [tokenHash] und
 * [absToken] ist leer (Entscheid 3).
 */
data class WebSitzung(val absToken: String, val benutzer: String, val tokenHash: String? = null)

/**
 * Web-Sitzungen in der Anfrage-Datenbank (Tabelle `web_sitzung` ab `user_version = 6`). Gespeichert
 * wird nur `sha256(id)` als Hex, nie die rohe ID: wer die Datenbank liest, kann damit keine Sitzung
 * übernehmen. Nutzt Verbindung und Sperre der [AnfrageDb]; blockierend, Aufrufer gehen über `Dispatchers.IO`.
 */
class WebSitzungen(
    private val db: AnfrageDb,
    private val uhr: () -> Long = System::currentTimeMillis,
    private val zufall: SecureRandom = SecureRandom(),
    /** Nur für Tests: läuft nach dem Lesen aus der Datenbank, bevor der Cache geschrieben wird. */
    private val nachLaden: () -> Unit = {},
) {
    private class Eintrag(val sitzung: WebSitzung, val erstellt: Long, val zuletzt: Long, val geladen: Long)

    /** Cache je Hash; [beenden] entfernt den Eintrag sofort. */
    private val cache = ConcurrentHashMap<String, Eintrag>()

    /** Bekommt die Hashes der Tokens, die mit ihren Sitzungen gelöscht wurden (eigene Konten: `EigeneKonten.widerrufen`). */
    @Volatile
    private var beiTokenEnde: (Set<String>) -> Unit = {}

    private val verbindung get() = db.verbindung

    /** [hoerer] bekommt nach [beenden] und [aufraeumen] die Hashes der mitgelöschten Tokens (ausserhalb der Sperre). */
    fun beimTokenEnde(hoerer: (Set<String>) -> Unit) {
        beiTokenEnde = hoerer
    }

    /**
     * Legt eine Sitzung an und liefert die rohe ID (nur für das Cookie). Räumt dabei Abgelaufene weg.
     * Mit [tokenHash] (eigene Konten) verweist die Sitzung auf diesen Token, [absToken] wird dann leer gespeichert.
     */
    fun anlegen(absToken: String, benutzer: String, tokenHash: String? = null): String {
        val bytes = ByteArray(32).also(zufall::nextBytes)
        val id = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val jetzt = uhr()
        val weg = synchronized(db) {
            val weg = abgelaufeneLoeschen(jetzt)
            verbindung.prepareStatement(
                "INSERT INTO web_sitzung (hash, abs_token, benutzer, erstellt, zuletzt, token_hash) VALUES (?, ?, ?, ?, ?, ?)",
            ).use { ps ->
                ps.setString(1, hash(id))
                ps.setString(2, if (tokenHash != null) "" else absToken)
                ps.setString(3, benutzer)
                ps.setLong(4, jetzt)
                ps.setLong(5, jetzt)
                ps.setString(6, tokenHash)
                ps.executeUpdate()
            }
            weg
        }
        tokenEnde(weg)
        return id
    }

    /**
     * Die Sitzung zu [id]; null, wenn es sie nicht gibt, sie länger als [GUELTIG_MS] unbenutzt war
     * oder älter als [HOECHSTENS_MS] ist.
     */
    fun aufloesen(id: String): WebSitzung? {
        if (!SITZUNG_ID.matches(id)) return null
        val h = hash(id)
        val jetzt = uhr()
        // Schneller Weg ohne Sperre: frischer Cache-Eintrag, der weder abgelaufen ist noch geschrieben werden muss.
        cache[h]?.let { e ->
            if (jetzt - e.geladen < CACHE_MS && gueltig(e, jetzt) && jetzt - e.zuletzt < ZULETZT_TAKT_MS) return e.sitzung
        }
        // Laden und Cache-Schreiben unter derselben Sperre wie [beenden]: sonst könnte ein Abmelden zwischen
        // Lesen und Schreiben passieren und der Cache die beendete Sitzung wieder aufleben lassen.
        synchronized(db) {
            val gecacht = cache[h]
            val eintrag = if (gecacht != null && jetzt - gecacht.geladen < CACHE_MS) gecacht else laden(h, jetzt).also { nachLaden() }
            if (eintrag == null || !gueltig(eintrag, jetzt)) {
                cache.remove(h)
                return null
            }
            val aktuell = if (jetzt - eintrag.zuletzt >= ZULETZT_TAKT_MS) {
                verbindung.prepareStatement("UPDATE web_sitzung SET zuletzt = ? WHERE hash = ?").use { ps ->
                    ps.setLong(1, jetzt)
                    ps.setString(2, h)
                    ps.executeUpdate()
                }
                Eintrag(eintrag.sitzung, eintrag.erstellt, jetzt, eintrag.geladen)
            } else {
                eintrag
            }
            if (cache.size > 1000) cache.entries.removeIf { jetzt - it.value.geladen >= CACHE_MS }
            cache[h] = aktuell
            return aktuell.sitzung
        }
    }

    /** Beendet die Sitzung [id] sofort (auch im Cache) und löscht den Token, auf den sie verweist. */
    fun beenden(id: String) {
        if (!SITZUNG_ID.matches(id)) return
        val h = hash(id)
        val weg = synchronized(db) {
            cache.remove(h)
            val tokenHash = verbindung.prepareStatement("SELECT token_hash FROM web_sitzung WHERE hash = ?").use { ps ->
                ps.setString(1, h)
                ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
            }
            verbindung.prepareStatement("DELETE FROM web_sitzung WHERE hash = ?").use { ps ->
                ps.setString(1, h)
                ps.executeUpdate()
            }
            setOfNotNull(tokenHash).also(::tokensLoeschen)
        }
        tokenEnde(weg)
    }

    /**
     * Löscht alle Sitzungen, die länger als [GUELTIG_MS] unbenutzt oder älter als [HOECHSTENS_MS] sind,
     * samt den Tokens, auf die sie verweisen.
     */
    fun aufraeumen() {
        val jetzt = uhr()
        val weg = synchronized(db) { abgelaufeneLoeschen(jetzt) }
        tokenEnde(weg)
    }

    /**
     * Vergisst gemerkte Sitzungen, deren Token widerrufen wurde ([hashes] = Token-Hashes). Die Zeilen selbst
     * fallen über die Kaskade von `token` weg; ohne das lieferte der Cache sie bis zu [CACHE_MS] weiter.
     */
    fun tokenWiderrufen(hashes: Set<String>) {
        if (hashes.isEmpty()) return
        // Unter der Sperre wie [aufloesen]: ein gleichzeitiges Laden schreibt sonst den alten Eintrag zurück.
        synchronized(db) { cache.entries.removeIf { it.value.sitzung.tokenHash in hashes } }
    }

    /** Unter der Sperre: löscht abgelaufene Sitzungen und ihre Tokens; liefert die Token-Hashes. */
    private fun abgelaufeneLoeschen(jetzt: Long): Set<String> {
        val grenzeZuletzt = jetzt - GUELTIG_MS
        val grenzeErstellt = jetzt - HOECHSTENS_MS
        val tokens = verbindung.prepareStatement(
            "SELECT token_hash FROM web_sitzung WHERE (zuletzt < ? OR erstellt < ?) AND token_hash IS NOT NULL",
        ).use { ps ->
            ps.setLong(1, grenzeZuletzt)
            ps.setLong(2, grenzeErstellt)
            ps.executeQuery().use { rs -> buildSet { while (rs.next()) add(rs.getString(1)) } }
        }
        verbindung.prepareStatement("DELETE FROM web_sitzung WHERE zuletzt < ? OR erstellt < ?").use { ps ->
            ps.setLong(1, grenzeZuletzt)
            ps.setLong(2, grenzeErstellt)
            ps.executeUpdate()
        }
        tokensLoeschen(tokens)
        cache.entries.removeIf { !gueltig(it.value, jetzt) }
        return tokens
    }

    /** Unter der Sperre: löscht die Tokens [hashes] (eine weitere Sitzung mit demselben Token fiele mit). */
    private fun tokensLoeschen(hashes: Set<String>) {
        if (hashes.isEmpty()) return
        verbindung.prepareStatement("DELETE FROM token WHERE hash = ?").use { ps ->
            for (t in hashes) {
                ps.setString(1, t)
                ps.executeUpdate()
            }
        }
    }

    /** Meldet gelöschte Tokens ausserhalb der Sperre (der Hörer leert Caches und ruft weitere Hörer). */
    private fun tokenEnde(hashes: Set<String>) {
        if (hashes.isNotEmpty()) beiTokenEnde(hashes)
    }

    private fun gueltig(e: Eintrag, jetzt: Long): Boolean =
        jetzt - e.zuletzt <= GUELTIG_MS && jetzt - e.erstellt <= HOECHSTENS_MS

    private fun laden(h: String, jetzt: Long): Eintrag? = synchronized(db) {
        verbindung.prepareStatement("SELECT abs_token, benutzer, erstellt, zuletzt, token_hash FROM web_sitzung WHERE hash = ?").use { ps ->
            ps.setString(1, h)
            ps.executeQuery().use { rs ->
                if (!rs.next()) null else Eintrag(WebSitzung(rs.getString(1), rs.getString(2), rs.getString(5)), rs.getLong(3), rs.getLong(4), jetzt)
            }
        }
    }

    private fun hash(id: String): String =
        MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.US_ASCII))
            .joinToString("") { "%02x".format(it) }
}
