package app.liber.app.verwaltung

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import io.ktor.http.encodeURLParameter
import java.net.URI
import java.net.URISyntaxException

/** Paketname der Audiobookshelf-App; sie öffnet ABS-Links, wenn installiert. */
const val ABS_PAKET = "com.audiobookshelf.app"

/** Nur http(s)-Adressen mit Host gehen an ACTION_VIEW (kein tel:, javascript:, content:, intent: …). */
internal fun istWebAdresse(url: String): Boolean {
    val uri = try {
        URI(url)
    } catch (e: URISyntaxException) {
        return false
    }
    val schema = uri.scheme?.lowercase()
    if (schema != "http" && schema != "https") return false
    // java.net.URI liefert für Hostnamen mit «_» (im Heimnetz üblich) host == null; dann Androids Uri fragen.
    val host = uri.host ?: Uri.parse(url).host
    return !host.isNullOrEmpty()
}

/**
 * Ziel für «In Audiobookshelf öffnen» (gleiche Regel wie `absLink` im Web): mit [buchId] das Buch,
 * sonst die Bibliotheks-Einstellungen (dort startet man den Scan). Abschliessende «/» zählen nicht.
 * null ohne [absWebUrl] oder wenn sie keine http(s)-Adresse mit Host ist; dann gibt es keinen Knopf.
 */
fun absZiel(absWebUrl: String?, buchId: String?): String? {
    if (absWebUrl == null || !istWebAdresse(absWebUrl)) return null
    val basis = absWebUrl.trimEnd('/')
    return if (buchId != null) "$basis/item/${buchId.encodeURLParameter()}" else "$basis/config/libraries"
}

/**
 * Öffnet [url] in der Audiobookshelf-App, falls sie den Link annimmt, sonst im Browser.
 * Ohne passende App erscheint «Kein Browser gefunden». Andere als http(s)-Adressen werden ignoriert.
 */
fun absOeffnen(kontext: Context, url: String) {
    // Zweite Sperre neben absZiel: andere Schemata öffnen nie eine fremde App.
    if (!istWebAdresse(url)) return
    val ansicht = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
    val absApp = Intent(ansicht).setPackage(ABS_PAKET)
    val intent = if (absApp.resolveActivity(kontext.packageManager) != null) absApp else ansicht
    if (kontext !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        kontext.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(kontext, "Kein Browser gefunden", Toast.LENGTH_SHORT).show()
    }
}
