package app.liber.server

import org.slf4j.LoggerFactory
import java.net.URI
import java.nio.file.Path
import java.nio.file.Paths

/** Laufzeit-Einstellungen des Servers, aus Umgebungsvariablen gelesen. */
data class Einstellungen(
    val port: Int,
    val absUrl: String,
    val medienDir: Path,
    val cacheDir: Path,
    val shelfmarkUrl: String = "http://127.0.0.1:8084",
    /** Hier liegt die Anfragen-DB `liber.db` (systemd StateDirectory); eine alte `dogear.db` wird beim Start übernommen. */
    val stateDir: Path = Paths.get("/var/lib/liber"),
    /** Datei mit dem ABS-Admin-Token für Bibliotheks-Scans; null = auf den ABS-Ordner-Watcher verlassen. */
    val absAdminTokenDatei: Path? = null,
    /** Quellen für «Beliebt in <Genre>»; die Reihenfolge ist die Rangfolge (`openlibrary`, `shelfmark`). */
    val vorschlagQuellen: List<String> = listOf("openlibrary", "shelfmark"),
    val openLibraryUrl: String = "https://openlibrary.org",
    /** Open-Library-Sprachcode, deren Treffer zuerst kommen; null = keine Bevorzugung. */
    val vorschlagSprache: String? = "ger",
    /** Ordner mit dem Web-Build (`index.html`, `assets/`, `pdfjs/`); null = keine Web-Oberfläche. */
    val webDir: Path? = null,
    /** Pfad zum `readium`-Programm (EPUB fürs Web); null = kein EPUB im Browser (PDF läuft über PDF.js). */
    val readium: String? = null,
    /**
     * Zusätzlich erlaubte `Origin`-Werte (LIBER_ORIGIN, Komma-Liste exakter Origins wie
     * `https://liber.example:8924`), für Proxys, die den `Host`-Header umschreiben. Leer = nur Host-Vergleich.
     */
    val webOrigins: Set<String> = emptySet(),
    /**
     * Adresse der ABS-Weboberfläche (ABS_WEB_URL, z. B. `https://<host>:8922/audiobookshelf`) für den Knopf
     * «In Audiobookshelf öffnen»; null = kein Knopf. Siehe [absWebUrlPruefen].
     */
    val absWebUrl: String? = null,
    /** Prüfmodus (VERWALTUNG_NUR_LESEN=1): ändernde Verwaltungsrouten sowie Löschen und «Falsches Buch» antworten 503, ohne ABS aufzurufen. */
    val verwaltungNurLesen: Boolean = false,
) {
    companion object {
        fun ausUmgebung(env: Map<String, String>): Einstellungen = Einstellungen(
            // DOGEAR_PORT: alter Name (bis 0.6.0), wird weiter gelesen, wenn LIBER_PORT fehlt.
            port = (env["LIBER_PORT"] ?: env["DOGEAR_PORT"])?.toIntOrNull() ?: 8095,
            absUrl = env["ABS_URL"] ?: "http://127.0.0.1:13378",
            medienDir = Paths.get(env["MEDIEN_DIR"] ?: "/srv/medien"),
            cacheDir = Paths.get(env["CACHE_DIR"] ?: "/var/cache/liber"),
            shelfmarkUrl = env["SHELFMARK_URL"] ?: "http://127.0.0.1:8084",
            stateDir = Paths.get(env["STATE_DIR"] ?: "/var/lib/liber"),
            absAdminTokenDatei = env["ABS_ADMIN_TOKEN_FILE"]?.takeIf { it.isNotBlank() }?.let { Paths.get(it) },
            vorschlagQuellen = env["VORSCHLAG_QUELLEN"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
                ?: listOf("openlibrary", "shelfmark"),
            openLibraryUrl = env["OPENLIBRARY_URL"] ?: "https://openlibrary.org",
            vorschlagSprache = (env["VORSCHLAG_SPRACHE"] ?: "ger").trim().takeIf { it.isNotEmpty() },
            webDir = env["LIBER_WEB_DIR"]?.takeIf { it.isNotBlank() }?.let { Paths.get(it) },
            readium = env["READIUM"]?.takeIf { it.isNotBlank() },
            webOrigins = env["LIBER_ORIGIN"].orEmpty().split(',')
                .map { it.trim().removeSuffix("/") }.filter { it.isNotEmpty() }.toSet(),
            absWebUrl = absWebUrlPruefen(env["ABS_WEB_URL"]),
            verwaltungNurLesen = env["VERWALTUNG_NUR_LESEN"] == "1",
        )

        /**
         * Nur absolute `https://`-URLs, `http://` nur für `localhost`/`127.0.0.1`; ohne Zugangsdaten, Query und
         * Fragment. Abschliessende `/` fallen weg. Ungültig = null mit Warnung (der Wert selbst kommt nicht ins Log).
         */
        internal fun absWebUrlPruefen(wert: String?): String? {
            val text = wert?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val uri = try {
                URI(text)
            } catch (e: Exception) {
                null
            }
            val schema = uri?.scheme?.lowercase()
            val host = uri?.host?.lowercase()
            val gueltig = uri != null && uri.isAbsolute && !uri.isOpaque && !host.isNullOrEmpty() &&
                uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
                (schema == "https" || (schema == "http" && host in setOf("localhost", "127.0.0.1")))
            if (!gueltig) {
                LoggerFactory.getLogger("app.liber.server.Einstellungen").warn(
                    "ABS_WEB_URL ungültig (nur https, http nur für localhost; ohne Query und Fragment): kein Knopf «In Audiobookshelf öffnen»",
                )
                return null
            }
            return text.trimEnd('/')
        }
    }
}
