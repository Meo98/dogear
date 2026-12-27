package app.dogear.server

import java.nio.file.Path
import java.nio.file.Paths

/** Laufzeit-Einstellungen des Servers, aus Umgebungsvariablen gelesen. */
data class Einstellungen(
    val port: Int,
    val absUrl: String,
    val medienDir: Path,
    val cacheDir: Path,
    val shelfmarkUrl: String = "http://127.0.0.1:8084",
    /** Hier liegt die Anfragen-DB `dogear.db` (systemd StateDirectory). */
    val stateDir: Path = Paths.get("/var/lib/dogear"),
    /** Datei mit dem ABS-Admin-Token für Bibliotheks-Scans; null = auf den ABS-Ordner-Watcher verlassen. */
    val absAdminTokenDatei: Path? = null,
    /** Quellen für «Beliebt in <Genre>»; die Reihenfolge ist die Rangfolge (`openlibrary`, `shelfmark`). */
    val vorschlagQuellen: List<String> = listOf("openlibrary", "shelfmark"),
    val openLibraryUrl: String = "https://openlibrary.org",
    /** Open-Library-Sprachcode, deren Treffer zuerst kommen; null = keine Bevorzugung. */
    val vorschlagSprache: String? = "ger",
) {
    companion object {
        fun ausUmgebung(env: Map<String, String>): Einstellungen = Einstellungen(
            port = env["DOGEAR_PORT"]?.toIntOrNull() ?: 8095,
            absUrl = env["ABS_URL"] ?: "http://127.0.0.1:13378",
            medienDir = Paths.get(env["MEDIEN_DIR"] ?: "/srv/medien"),
            cacheDir = Paths.get(env["CACHE_DIR"] ?: "/var/cache/dogear"),
            shelfmarkUrl = env["SHELFMARK_URL"] ?: "http://127.0.0.1:8084",
            stateDir = Paths.get(env["STATE_DIR"] ?: "/var/lib/dogear"),
            absAdminTokenDatei = env["ABS_ADMIN_TOKEN_FILE"]?.takeIf { it.isNotBlank() }?.let { Paths.get(it) },
            vorschlagQuellen = env["VORSCHLAG_QUELLEN"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
                ?: listOf("openlibrary", "shelfmark"),
            openLibraryUrl = env["OPENLIBRARY_URL"] ?: "https://openlibrary.org",
            vorschlagSprache = (env["VORSCHLAG_SPRACHE"] ?: "ger").trim().takeIf { it.isNotEmpty() },
        )
    }
}
