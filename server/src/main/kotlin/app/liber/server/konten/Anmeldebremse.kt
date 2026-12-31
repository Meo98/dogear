package app.liber.server.konten

import app.liber.server.backend.ZuVieleVersuche
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Rate-Limit für Anmeldung und unbekannte Tokens (Entscheid 7), nur im Speicher.
 *
 * Drei getrennte Zähler, jeder auf [maxSchluessel] Schlüssel begrenzt (voll = am längsten unbenutzter fällt heraus):
 * - je Name ([nameKlein]): [maxJeName] Fehlversuche im Fenster sperren die Anmeldung bis Fensterende; Erfolg löscht.
 * - je IP für die Anmeldung: [maxJeIp] Fehlversuche im Fenster (Erfolg zählt nicht).
 * - je IP für unbekannte Tokens: [maxTokensJeIp] **verschiedene** Token-Hashes im gleitenden Fenster.
 *
 * Das Fenster der Anmeldezähler beginnt mit dem ersten Versuch des Schlüssels und läuft [fensterMs]; danach
 * beginnt der Schlüssel von vorn. Alles läuft unter einer Sperre, damit [versuchen] Prüfen und Reservieren atomar tut.
 */
class Anmeldebremse(
    private val uhr: () -> Long = System::currentTimeMillis,
    private val maxJeName: Int = 5,
    private val maxJeIp: Int = 20,
    private val maxTokensJeIp: Int = 20,
    private val fensterMs: Long = 15 * 60_000L,
    private val maxSchluessel: Int = 10_000,
) {
    /** Zähler eines Schlüssels: [fehler] gezählte Fehlschläge, [offen] reservierte, noch nicht gemeldete Versuche. */
    internal class Zaehler(val start: Long) {
        var fehler = 0
        var offen = 0
    }

    private val sperre = Any()
    private val namen = BegrenzteMap<String, Zaehler>(maxSchluessel)
    private val ips = BegrenzteMap<String, Zaehler>(maxSchluessel)

    /** Je IP die unbekannten Token-Hashes mit dem Zeitpunkt ihres ersten Auftretens (Einfügereihenfolge = Zeit). */
    private val tokenIps = BegrenzteMap<String, LinkedHashMap<String, Long>>(maxSchluessel)

    /** Ein reservierter Anmeldeversuch; genau eine der Meldungen zählt, weitere Aufrufe sind ohne Wirkung. */
    inner class Versuch internal constructor(
        private val name: String,
        private val ip: String,
        private val nameZaehler: Zaehler,
        private val ipZaehler: Zaehler,
    ) {
        private var erledigt = false

        /** Anmeldung gelungen: Namenszähler weg, die IP-Reservierung frei (zählt nicht als Fehlschlag). */
        fun erfolg() = synchronized(sperre) {
            if (erledigt) return
            erledigt = true
            namen.remove(name)
            if (ips[ip] === ipZaehler) ipZaehler.offen--
        }

        /** Anmeldung abgelehnt: zählt für Name und IP. */
        fun fehlschlag() = synchronized(sperre) {
            if (erledigt) return
            erledigt = true
            val jetzt = uhr()
            zaehlen(namen, name, nameZaehler, jetzt)
            zaehlen(ips, ip, ipZaehler, jetzt)
        }
    }

    /**
     * Reserviert atomar einen Anmeldeversuch für [name] von [ip] oder wirft [ZuVieleVersuche] (dann wird nichts
     * gezählt). Offene Reservierungen zählen wie Fehlschläge, damit parallele Anfragen die Grenze nicht überholen.
     */
    fun versuchen(name: String, ip: String): Versuch = synchronized(sperre) {
        val jetzt = uhr()
        val klein = nameKlein(name)
        val n = aktuell(namen, klein, jetzt)
        val i = aktuell(ips, ip, jetzt)
        val bis = listOfNotNull(gesperrtBis(n, maxJeName), gesperrtBis(i, maxJeIp)).maxOrNull()
        if (bis != null) throw ZuVieleVersuche(bis)
        val nz = n ?: Zaehler(jetzt).also { namen[klein] = it }
        val iz = i ?: Zaehler(jetzt).also { ips[ip] = it }
        nz.offen++
        iz.offen++
        Versuch(klein, ip, nz, iz)
    }

    /** Ende der Token-Sperre für [ip] oder null; gesperrt sind dann nur weitere unbekannte Tokens. */
    fun tokenGesperrtBis(ip: String): Long? = synchronized(sperre) {
        val hashes = tokenIps[ip] ?: return null
        aufraeumen(hashes, uhr())
        if (hashes.size >= maxTokensJeIp) hashes.values.first() + fensterMs else null
    }

    /** Meldet einen unbekannten Token-Hash von [ip]; derselbe Hash zählt im Fenster nur einmal. */
    fun tokenUnbekannt(ip: String, hash: String): Unit = synchronized(sperre) {
        val jetzt = uhr()
        val hashes = tokenIps[ip] ?: LinkedHashMap<String, Long>().also { tokenIps[ip] = it }
        aufraeumen(hashes, jetzt)
        // Mehr als die Grenze braucht es nicht zu merken; so bleibt der Speicher je IP klein.
        if (hash !in hashes && hashes.size < maxTokensJeIp) hashes[hash] = jetzt
    }

    /** Jetzt nach der Uhr der Bremse; daraus rechnet `Retry-After` die Sekunden bis [ZuVieleVersuche.bisMs]. */
    fun jetzt(): Long = uhr()

    internal fun anzahlNamen(): Int = synchronized(sperre) { namen.size }

    internal fun anzahlIps(): Int = synchronized(sperre) { ips.size }

    internal fun anzahlTokenIps(): Int = synchronized(sperre) { tokenIps.size }

    /** Zähler im laufenden Fenster oder null (abgelaufene werden entfernt). */
    private fun aktuell(map: BegrenzteMap<String, Zaehler>, schluessel: String, jetzt: Long): Zaehler? {
        val z = map[schluessel] ?: return null
        if (jetzt < z.start + fensterMs) return z
        map.remove(schluessel)
        return null
    }

    private fun gesperrtBis(z: Zaehler?, max: Int): Long? =
        if (z != null && z.fehler + z.offen >= max) z.start + fensterMs else null

    /**
     * Zählt einen Fehlschlag. Ist der reservierende Zähler inzwischen ersetzt (Fenster abgelaufen, verdrängt oder
     * nach Erfolg gelöscht), zählt der Fehlschlag im aktuellen bzw. einem neuen Zähler, ohne fremde Reservierungen
     * freizugeben.
     */
    private fun zaehlen(map: BegrenzteMap<String, Zaehler>, schluessel: String, reserviert: Zaehler, jetzt: Long) {
        if (map[schluessel] === reserviert) {
            reserviert.offen--
            reserviert.fehler++
            return
        }
        val z = aktuell(map, schluessel, jetzt) ?: Zaehler(jetzt).also { map[schluessel] = it }
        z.fehler++
    }

    private fun aufraeumen(hashes: LinkedHashMap<String, Long>, jetzt: Long) {
        val it = hashes.values.iterator()
        while (it.hasNext() && it.next() + fensterMs <= jetzt) it.remove()
    }
}

/** LinkedHashMap in Zugriffsreihenfolge, die über [max] Einträgen den am längsten unbenutzten verwirft. */
private class BegrenzteMap<K, V>(private val max: Int) : LinkedHashMap<K, V>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > max
}

/** IPv4 in Punktschreibweise als vier Bytes, sonst null (keine Kurzformen, kein DNS). */
private fun ipv4(s: String): IntArray? {
    val teile = s.split('.')
    if (teile.size != 4) return null
    val bytes = IntArray(4)
    for ((i, t) in teile.withIndex()) {
        if (t.length !in 1..3 || !t.all { it in '0'..'9' }) return null
        bytes[i] = t.toInt().takeIf { it <= 255 } ?: return null
    }
    return bytes
}

/** IPv6-Literal (mit `::` und eingebettetem IPv4 am Ende) als acht 16-Bit-Gruppen, sonst null. */
private fun ipv6(s: String): IntArray? {
    val haelften = s.split("::")
    if (haelften.size > 2) return null

    fun gruppen(t: String, v4Erlaubt: Boolean): List<Int>? {
        if (t.isEmpty()) return emptyList()
        val teile = t.split(':')
        val g = mutableListOf<Int>()
        for ((i, p) in teile.withIndex()) {
            if ('.' in p) {
                if (!v4Erlaubt || i != teile.lastIndex) return null
                val b = ipv4(p) ?: return null
                g += (b[0] shl 8) or b[1]
                g += (b[2] shl 8) or b[3]
            } else {
                if (p.length !in 1..4) return null
                g += p.toIntOrNull(16) ?: return null
            }
        }
        return g
    }

    val links = gruppen(haelften[0], v4Erlaubt = haelften.size == 1) ?: return null
    if (haelften.size == 1) return if (links.size == 8) links.toIntArray() else null
    val rechts = gruppen(haelften[1], v4Erlaubt = true) ?: return null
    if (links.size + rechts.size > 7) return null
    return (links + List(8 - links.size - rechts.size) { 0 } + rechts).toIntArray()
}

/**
 * Ist [adresse] ein Loopback-Literal: `127.0.0.0/8`, `::1` oder IPv4-gemappt `::ffff:127.x.x.x`? Nur die
 * Schreibweise zählt, nie eine Namensauflösung (`localhost` ist kein Loopback in diesem Sinn).
 */
fun istLoopback(adresse: String): Boolean {
    var a = adresse.trim()
    if (a.startsWith('[') && a.endsWith(']')) a = a.substring(1, a.length - 1)
    if (':' !in a) return ipv4(a)?.get(0) == 127
    a = a.substringBefore('%')
    val g = ipv6(a) ?: return false
    val loopback = (0..6).all { g[it] == 0 } && g[7] == 1
    val gemappt = (0..4).all { g[it] == 0 } && g[5] == 0xffff && (g[6] shr 8) == 127
    return loopback || gemappt
}

/** Ein Zählschlüssel aus `X-Forwarded-For` wird auf so viele Zeichen gekürzt (IPv6 mit Zone passt hinein). */
private const val MAX_IP = 64

/** Zeichen einer IPv6-Zone (`%eth0`): nur ASCII-Buchstaben, Ziffern und `._-`. */
private fun zonenZeichen(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "._-"

/**
 * Ist [s] ein IP-Literal: IPv4 mit vier Oktetten 0–255 oder IPv6 nur aus Hex und `:` (mit `::`), optional mit
 * nicht leerer `%zone`? Kein DNS, keine Klammern, kein eingebettetes IPv4 (`::ffff:192.0.2.5` gilt nicht; Tailscale
 * Serve liefert reine Literale).
 */
internal fun istIpLiteral(s: String): Boolean {
    if (':' !in s) return ipv4(s) != null
    val adresse = s.substringBefore('%')
    if ('%' in s && s.substringAfter('%').let { it.isEmpty() || !it.all(::zonenZeichen) }) return false
    if (!adresse.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' }) return false
    return ipv6(adresse) != null
}

/** Letzter nicht leerer Eintrag aller `X-Forwarded-For`-Header ([forwardedFor] in Reihenfolge), sonst null. */
private fun letzterEintrag(forwardedFor: List<String>): String? =
    forwardedFor.flatMap { it.split(',') }.map { it.trim() }.lastOrNull { it.isNotEmpty() }

/**
 * IP des Clients: [gegenstelle], ausser sie ist Loopback (Tailscale Serve), dann der letzte Eintrag aus
 * [forwardedFor] (alle `X-Forwarded-For`-Header in Reihenfolge), aber nur, wenn er ein IP-Literal ist
 * ([istIpLiteral]); sonst gilt wieder die [gegenstelle]. Ein direkter Client kann so keine fremde IP
 * vortäuschen; der letzte Eintrag ist der, den der Proxy selbst angehängt hat. Er dient nur als Zählschlüssel und
 * wird auf [MAX_IP] Zeichen gekürzt (lange Zonen).
 */
fun clientIp(gegenstelle: String, forwardedFor: List<String>): String {
    if (!istLoopback(gegenstelle)) return gegenstelle
    val letzter = letzterEintrag(forwardedFor) ?: return gegenstelle
    return if (istIpLiteral(letzter)) letzter.take(MAX_IP) else gegenstelle
}

/** INFO beim ersten Aufruf über den Proxy mit brauchbarem `X-Forwarded-For` (Prüfliste nach dem Umschalten). */
const val IP_AUS_XFF = "IP aus X-Forwarded-For"

/** WARN beim ersten Aufruf über Loopback ohne brauchbares `X-Forwarded-For`: die Bremse zählt alle als eine IP. */
const val LOOPBACK_OHNE_XFF = "Loopback ohne X-Forwarded-For: alle Anfragen teilen einen IP-Zähler"

/**
 * Meldet einmal, woher [clientIp] die IP nimmt (Entscheid 19): beim ersten Aufruf von einer Loopback-Gegenstelle
 * INFO [IP_AUS_XFF] oder WARN [LOOPBACK_OHNE_XFF] (auch wenn der letzte Eintrag kein IP-Literal ist). Direkte
 * Gegenstellen melden nichts und verbrauchen die Meldung nicht. Eine Instanz je Prozess ([ipQuelleMelden]); Tests
 * nehmen eine eigene, damit die Reihenfolge der Tests nichts ausmacht.
 */
class IpQuelleMelder(private val log: Logger = LoggerFactory.getLogger(IpQuelleMelder::class.java)) {
    private val gemeldet = AtomicBoolean(false)

    fun melden(gegenstelle: String, forwardedFor: List<String>) {
        if (gemeldet.get() || !istLoopback(gegenstelle)) return
        val ausXff = letzterEintrag(forwardedFor)?.let(::istIpLiteral) == true
        if (!gemeldet.compareAndSet(false, true)) return
        if (ausXff) log.info(IP_AUS_XFF) else log.warn(LOOPBACK_OHNE_XFF)
    }
}

/** Der Melder dieses Prozesses: einmal je Start. */
private val prozessMelder = IpQuelleMelder()

/** Meldet die IP-Quelle einmal je Prozess (oder einmal je [melder]); siehe [IpQuelleMelder]. */
internal fun ipQuelleMelden(gegenstelle: String, forwardedFor: List<String>, melder: IpQuelleMelder = prozessMelder) =
    melder.melden(gegenstelle, forwardedFor)

/** [clientIp] für diesen Aufruf, aus `request.local.remoteAddress` (ohne DNS) und `X-Forwarded-For`. */
fun ApplicationCall.clientIp(): String {
    val gegenstelle = request.local.remoteAddress
    val forwardedFor = request.headers.getAll(HttpHeaders.XForwardedFor) ?: emptyList()
    ipQuelleMelden(gegenstelle, forwardedFor)
    return clientIp(gegenstelle, forwardedFor)
}
