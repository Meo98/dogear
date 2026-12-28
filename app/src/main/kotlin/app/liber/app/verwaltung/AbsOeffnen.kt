package app.liber.app.verwaltung

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import io.ktor.http.encodeURLParameter

/** Paketname der Audiobookshelf-App; sie öffnet ABS-Links, wenn installiert. */
const val ABS_PAKET = "com.audiobookshelf.app"

/**
 * Ziel für «In Audiobookshelf öffnen» (gleiche Regel wie `absLink` im Web): mit [buchId] das Buch,
 * sonst die Bibliotheks-Einstellungen (dort startet man den Scan). Abschliessende «/» zählen nicht.
 */
fun absZiel(absWebUrl: String, buchId: String?): String {
    val basis = absWebUrl.trimEnd('/')
    return if (buchId != null) "$basis/item/${buchId.encodeURLParameter()}" else "$basis/config/libraries"
}

/**
 * Öffnet [url] in der Audiobookshelf-App, falls sie den Link annimmt, sonst im Browser.
 * Ohne passende App erscheint «Kein Browser gefunden».
 */
fun absOeffnen(kontext: Context, url: String) {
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
