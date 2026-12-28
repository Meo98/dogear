package app.liber.server.bibliothek

import java.util.concurrent.TimeUnit

/**
 * Externe Programme der eigenen Bibliothek. Pfade aus `FFPROBE`/`FFMPEG`
 * (der Nix-Wrapper setzt sie), sonst wird im PATH gesucht.
 */
object Werkzeuge {
    val ffprobe: String = System.getenv("FFPROBE") ?: "ffprobe"
    val ffmpeg: String = System.getenv("FFMPEG") ?: "ffmpeg"

    /** Startet `programm -version` (ohne Shell) und meldet, ob es innert 5 s sauber endet. */
    fun vorhanden(programm: String): Boolean = try {
        val prozess = ProcessBuilder(programm, "-version")
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start()
        if (prozess.waitFor(5, TimeUnit.SECONDS)) {
            prozess.exitValue() == 0
        } else {
            prozess.destroyForcibly()
            false
        }
    } catch (e: java.io.IOException) {
        false
    }
}
