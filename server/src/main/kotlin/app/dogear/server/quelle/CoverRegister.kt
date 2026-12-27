package app.dogear.server.quelle

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Erlaubte Cover-ID in der Dogear-Route: genau das, was [CoverRegister.merken] erzeugt. */
val COVER_ID = Regex("[A-Za-z0-9_-]{1,64}")

/**
 * Merkt sich Shelfmark-Cover-Pfade (`/api/covers/<id>?url=…`) aus der Suche und gibt dafür
 * undurchsichtige IDs heraus. Shelfmark holt die URL im `url`-Parameter selbst; der Client darf
 * sie daher nie wählen (sonst SSRF über Shelfmark). Nur Pfade, die Shelfmark selbst geliefert hat,
 * lassen sich abrufen. Begrenzt (LRU), nur im Speicher dieses Prozesses.
 */
class CoverRegister(private val groesse: Int = 2000) {

    // ID = HMAC über den Pfad mit einem Schlüssel pro Prozess: stabil (App-Cache), nicht erratbar.
    private val schluessel = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private val eintraege = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > groesse
    }

    /** ID für einen Shelfmark-Cover-Pfad; null für alles andere (z. B. externe URLs). */
    @Synchronized
    fun merken(pfad: String): String? {
        if (!pfad.startsWith("/api/covers/")) return null
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(schluessel, "HmacSHA256")) }
        val id = Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(pfad.toByteArray()).copyOf(18))
        eintraege[id] = pfad
        return id
    }

    @Synchronized
    fun pfad(id: String): String? = eintraege[id]
}
