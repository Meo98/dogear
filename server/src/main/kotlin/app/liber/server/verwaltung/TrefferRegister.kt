package app.liber.server.verwaltung

import java.security.SecureRandom
import java.util.Base64

/**
 * Suchtreffer der Metadaten-Anbieter, serverseitig gemerkt (Ruling 7): Clients sehen nur die zufällige ID,
 * nie die Cover-URL. Jeder Eintrag gehört einem ABS-Benutzer und einem Buch und gilt [ttlMs] lang.
 * Je Benutzer höchstens [maxProBenutzer] Einträge; beim Überlauf fallen die ältesten weg.
 */
class TrefferRegister(
    private val uhr: () -> Long = System::currentTimeMillis,
    private val zufall: SecureRandom = SecureRandom(),
    private val ttlMs: Long = 30 * 60_000,
    private val maxProBenutzer: Int = 200,
) {
    private class Eintrag(val buchId: String, val treffer: AbsTreffer, val bis: Long)

    /** Je Benutzer die Einträge in Ablage-Reihenfolge (LinkedHashMap: der erste ist der älteste). */
    private val jeBenutzer = HashMap<String, LinkedHashMap<String, Eintrag>>()

    /** Legt [t] für [benutzerId] und [buchId] ab und gibt die neue ID (16 Zufallsbytes, base64url, 22 Zeichen). */
    fun ablegen(benutzerId: String, buchId: String, t: AbsTreffer): String {
        val bytes = ByteArray(16).also { zufall.nextBytes(it) }
        val id = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val jetzt = uhr()
        synchronized(this) {
            aufraeumen(jetzt)
            val eintraege = jeBenutzer.getOrPut(benutzerId) { LinkedHashMap() }
            eintraege[id] = Eintrag(buchId, t, jetzt + ttlMs)
            while (eintraege.size > maxProBenutzer) eintraege.remove(eintraege.keys.first())
        }
        return id
    }

    /**
     * Der Treffer [trefferId] von [benutzerId], solange er gilt; null bei fremdem Benutzer, anderem Buch
     * oder abgelaufen. Bei [buchId] == null wird das Buch nicht verglichen (Vorschau).
     */
    fun holen(benutzerId: String, buchId: String?, trefferId: String): AbsTreffer? {
        val jetzt = uhr()
        val e = synchronized(this) { jeBenutzer[benutzerId]?.get(trefferId) } ?: return null
        if (e.bis <= jetzt) return null
        if (buchId != null && e.buchId != buchId) return null
        return e.treffer
    }

    /** Entfernt abgelaufene Einträge und leere Benutzer, damit das Register nicht wächst. Nur unter Sperre. */
    private fun aufraeumen(jetzt: Long) {
        val it = jeBenutzer.values.iterator()
        while (it.hasNext()) {
            val eintraege = it.next()
            eintraege.values.removeIf { e -> e.bis <= jetzt }
            if (eintraege.isEmpty()) it.remove()
        }
    }
}
