package app.liber.server.bibliothek.lesen

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Obergrenze für Stdout eines Kindprozesses (ffprobe-JSON, Cover-Bild). */
internal const val MAX_AUSGABE_BYTES = 16 * 1024 * 1024

/**
 * Startet [befehl] als Kindprozess ohne Shell (Argumentliste, Pfade gehören hinter `--`),
 * mit `LC_ALL=C.UTF-8`, geschlossenem Stdin und verworfenem Stderr. Stdout wird ganz gelesen,
 * aber höchstens [maxBytes].
 *
 * Läuft der Prozess länger als [zeitlimitMs], wird er samt Kindprozessen mit `destroyForcibly()`
 * beendet. Zeitablauf, zu viel Ausgabe, ein Exit-Code ungleich 0 oder ein Startfehler werfen
 * [UngueltigeDatei]; Zeitablauf und Unterbrechung als vorübergehend (der Scanner liest begrenzt neu).
 */
internal fun ausfuehren(befehl: List<String>, zeitlimitMs: Long, maxBytes: Int = MAX_AUSGABE_BYTES): ByteArray {
    val name = befehl.firstOrNull() ?: throw IllegalArgumentException("Leerer Befehl")
    val pb = ProcessBuilder(befehl)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null")))
    pb.environment()["LC_ALL"] = "C.UTF-8"
    val prozess = try {
        pb.start()
    } catch (e: IOException) {
        throw UngueltigeDatei("$name nicht startbar: ${e.message}", e)
    }
    val frist = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(zeitlimitMs)

    // Stdout in einem eigenen Thread lesen, damit ein voller Pipe-Puffer den Prozess nicht
    // blockiert und das Zeitlimit trotzdem greift.
    var ausgabe: ByteArray? = null
    var lesefehler: IOException? = null
    val leser = thread(name = "liber-kindprozess", isDaemon = true) {
        try {
            val gelesen = prozess.inputStream.use { it.readNBytes(maxBytes + 1) }
            ausgabe = gelesen
            // Zu viel: nicht warten, bis der Prozess am vollen Puffer hängen bleibt.
            if (gelesen.size > maxBytes) beenden(prozess)
        } catch (e: IOException) {
            lesefehler = e
        }
    }

    try {
        val fertig = prozess.waitFor(zeitlimitMs, TimeUnit.MILLISECONDS)
        if (!fertig) throw UngueltigeDatei("$name: Zeitlimit von $zeitlimitMs ms überschritten", voruebergehend = true)
        // Ein Enkelprozess könnte Stdout noch offen halten; auch dafür gilt die Frist.
        leser.join(maxOf(1L, TimeUnit.NANOSECONDS.toMillis(frist - System.nanoTime())))
        if (leser.isAlive) throw UngueltigeDatei("$name: Zeitlimit von $zeitlimitMs ms überschritten", voruebergehend = true)
        lesefehler?.let { throw UngueltigeDatei("$name: Ausgabe nicht lesbar: ${it.message}", it) }
        val daten = ausgabe ?: ByteArray(0)
        // Vor dem Exit-Code prüfen: ein wegen zu viel Ausgabe beendeter Prozess endet nicht mit 0.
        if (daten.size > maxBytes) throw UngueltigeDatei("$name: Ausgabe grösser als $maxBytes Bytes")
        val code = prozess.exitValue()
        if (code != 0) throw UngueltigeDatei("$name endete mit Code $code")
        return daten
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw UngueltigeDatei("$name abgebrochen", e, voruebergehend = true)
    } finally {
        beenden(prozess)
    }
}

/** Beendet [prozess] und alle seine Nachkommen (ein Skript, das `sleep` startet, hält sonst die Pipe offen). */
private fun beenden(prozess: Process) {
    val nachkommen = try {
        prozess.descendants().toList()
    } catch (e: Exception) {
        emptyList()
    }
    nachkommen.forEach { it.destroyForcibly() }
    if (prozess.isAlive) {
        prozess.destroyForcibly()
        prozess.waitFor(2, TimeUnit.SECONDS)
    }
}
