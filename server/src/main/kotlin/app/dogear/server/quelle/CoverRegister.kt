package app.dogear.server.quelle

import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Erlaubte Cover-ID in der Dogear-Route: genau das, was [CoverRegister.merken] erzeugt. */
val COVER_ID = Regex("[A-Za-z0-9_-]{1,64}")

/** Datei im STATE_DIR mit dem HMAC-Schlüssel für Cover-IDs (nur für den Dienst lesbar). */
const val COVER_SCHLUESSEL_DATEI = "cover-schluessel"

private const val SCHLUESSEL_BYTES = 32

/** Ein Tag: so oft wird der Zeitstempel eines schon gemerkten Covers im [CoverSpeicher] erneuert. */
private const val ERNEUERN_MS = 24L * 3600 * 1000

/** Dauerhafte Zuordnung Cover-ID → Shelfmark-Pfad (übersteht Neustarts). */
interface CoverSpeicher {
    fun pfad(id: String): String?

    fun merken(id: String, pfad: String)
}

/**
 * Merkt sich Shelfmark-Cover-Pfade (`/api/covers/<id>?url=…`) aus der Suche und gibt dafür
 * undurchsichtige IDs heraus. Shelfmark holt die URL im `url`-Parameter selbst; der Client darf
 * sie daher nie wählen (sonst SSRF über Shelfmark). Nur Pfade, die Shelfmark selbst geliefert hat,
 * lassen sich abrufen. Im Speicher begrenzt (LRU); mit [speicher] auch dauerhaft, damit Cover-URLs
 * aus gecachten Vorschlägen und Auflösungen nach einem Neustart weiter funktionieren.
 */
class CoverRegister(
    /** HMAC-Schlüssel; mit [coverSchluessel] stabil über Neustarts (gleicher Pfad → gleiche ID). */
    private val schluessel: ByteArray = ByteArray(SCHLUESSEL_BYTES).also { SecureRandom().nextBytes(it) },
    private val speicher: CoverSpeicher? = null,
    private val groesse: Int = 2000,
    private val uhr: () -> Long = System::currentTimeMillis,
) {

    /** Pfad und Zeitpunkt des letzten Schreibens in den [speicher]. */
    private class Eintrag(val pfad: String, val geschrieben: Long)

    // ID = HMAC über den Pfad: stabil (App-Cache), nicht erratbar.
    private val eintraege = object : LinkedHashMap<String, Eintrag>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Eintrag>) = size > groesse
    }

    /** ID für einen Shelfmark-Cover-Pfad; null für alles andere (z. B. externe URLs). */
    @Synchronized
    fun merken(pfad: String): String? {
        if (!pfad.startsWith("/api/covers/")) return null
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(schluessel, "HmacSHA256")) }
        val id = Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(pfad.toByteArray()).copyOf(18))
        val jetzt = uhr()
        val alt = eintraege[id]
        // Nicht bei jedem Suchtreffer schreiben: nur neu oder seit einem Tag nicht erneuert.
        if (alt == null || jetzt - alt.geschrieben >= ERNEUERN_MS) {
            speicherSchreiben(id, pfad)
            eintraege[id] = Eintrag(pfad, jetzt)
        }
        return id
    }

    @Synchronized
    fun pfad(id: String): String? {
        eintraege[id]?.let { return it.pfad }
        val pfad = runCatching { speicher?.pfad(id) }
            .onFailure { log.warn("Cover-Speicher nicht lesbar: {}", it.message) }
            .getOrNull() ?: return null
        // Nur Shelfmark-Pfade zurückgeben, auch wenn die Datenbank etwas anderes enthielte.
        if (!pfad.startsWith("/api/covers/")) return null
        eintraege[id] = Eintrag(pfad, uhr())
        return pfad
    }

    private fun speicherSchreiben(id: String, pfad: String) {
        runCatching { speicher?.merken(id, pfad) }
            .onFailure { log.warn("Cover-Speicher nicht schreibbar: {}", it.message) }
    }

    private companion object {
        val log = LoggerFactory.getLogger(CoverRegister::class.java)
    }
}

/**
 * HMAC-Schlüssel für Cover-IDs aus `[stateDir]/cover-schluessel`; fehlt die Datei oder ist sie kaputt,
 * wird sie mit Rechten 600 neu erzeugt. Geht das nicht, gibt es einen Schlüssel nur für diesen Prozess.
 */
fun coverSchluessel(stateDir: Path): ByteArray {
    val log = LoggerFactory.getLogger("app.dogear.server.quelle.CoverRegister")
    val datei = stateDir.resolve(COVER_SCHLUESSEL_DATEI)
    runCatching { Files.readAllBytes(datei) }.getOrNull()?.takeIf { it.size == SCHLUESSEL_BYTES }?.let { return it }
    val neu = ByteArray(SCHLUESSEL_BYTES).also { SecureRandom().nextBytes(it) }
    try {
        Files.createDirectories(stateDir)
        // Erst eine Temp-Datei mit 600 anlegen, dann ersetzen: die Datei ist nie für andere lesbar.
        val tmp = Files.createTempFile(stateDir, ".cover-schluessel", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        Files.write(tmp, neu)
        Files.move(tmp, datei, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (e: Exception) {
        log.warn("Cover-Schlüssel nicht speicherbar ({}): {}; Cover-IDs gelten nur bis zum Neustart", datei, e.message)
    }
    return neu
}
