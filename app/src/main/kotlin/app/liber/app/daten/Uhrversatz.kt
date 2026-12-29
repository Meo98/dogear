package app.liber.app.daten

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** Grösser ist kein Uhrversatz mehr, sondern ein kaputter Header oder Proxy-Cache: verwerfen. */
private const val MAX_VERSATZ_MS = 24 * 3_600_000L

/**
 * Versatz Serveruhr minus Geräteuhr je Server-Adresse, nur im Speicher (eine Instanz je App).
 * Gemerkt wird aus dem `Date`-Header jeder erfolgreichen Antwort; unbekannt = 0. Der Abgleich
 * rechnet ihn in «ausdrückliche Aktion jünger als Serverstand» ein ([app.liber.app.daten.sync.syncEntscheid]).
 */
class Uhrversatz {
    private val werte = ConcurrentHashMap<String, Long>()

    /** [dateHeader] im Format RFC 1123; fehlt er, ist er kaputt oder über 24 h daneben, bleibt der alte Wert. */
    fun merken(serverUrl: String, dateHeader: String?, geraetJetzt: Long) {
        if (dateHeader == null) return
        val serverJetzt = try {
            ZonedDateTime.parse(dateHeader.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        } catch (e: DateTimeParseException) {
            return
        }
        val versatz = serverJetzt - geraetJetzt
        if (abs(versatz) > MAX_VERSATZ_MS) return
        werte[schluessel(serverUrl)] = versatz
    }

    fun ms(serverUrl: String): Long = werte[schluessel(serverUrl)] ?: 0L

    /** Gleiche Adresse mit oder ohne Schrägstrich am Ende ist derselbe Server. */
    private fun schluessel(url: String) = url.trim().trimEnd('/')
}
