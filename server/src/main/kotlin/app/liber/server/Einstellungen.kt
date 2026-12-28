package app.liber.server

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
        )
    }
}
