package ch.buecherei.server

import java.nio.file.Path
import java.nio.file.Paths

/** Laufzeit-Einstellungen des Servers, aus Umgebungsvariablen gelesen. */
data class Einstellungen(
    val port: Int,
    val absUrl: String,
    val medienDir: Path,
    val cacheDir: Path,
) {
    companion object {
        fun ausUmgebung(env: Map<String, String>): Einstellungen = Einstellungen(
            port = env["BUECHEREI_PORT"]?.toIntOrNull() ?: 8095,
            absUrl = env["ABS_URL"] ?: "http://127.0.0.1:13378",
            medienDir = Paths.get(env["MEDIEN_DIR"] ?: "/srv/medien"),
            cacheDir = Paths.get(env["CACHE_DIR"] ?: "/var/cache/buecherei"),
        )
    }
}
