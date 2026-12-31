package app.liber.server

import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap

/**
 * Dateisperre `<STATE_DIR>/liber.sperre` (Entscheid 3): Der Server hält sie, solange er läuft, das Übernahme-Werkzeug
 * nimmt sie für `--echt`, `--zurueck` und `--neu-lesen`. So schreiben nie beide zugleich in `liber.db`.
 * Die Sperre gilt, bis [close] sie freigibt oder der Prozess endet (auch bei einem Absturz).
 */
class Dienstsperre private constructor(
    private val datei: Path,
    private val kanal: FileChannel,
    private val sperre: FileLock,
) : AutoCloseable {

    override fun close() {
        try {
            if (sperre.isValid) sperre.release()
        } finally {
            kanal.close()
            gehalten.remove(datei)
        }
    }

    companion object {
        const val DATEI = "liber.sperre"

        /**
         * Sperrdateien, die dieser Prozess hält. Unter Linux gibt das Schliessen *irgendeines* Kanals auf die Datei
         * alle fcntl-Sperren des Prozesses frei; ein zweites `nehmen` darf darum gar keinen Kanal öffnen.
         */
        private val gehalten: MutableSet<Path> = ConcurrentHashMap.newKeySet()

        /** Nimmt die Sperre in [stateDir]; null, wenn sie besetzt ist (anderer Prozess oder derselbe). */
        fun nehmen(stateDir: Path): Dienstsperre? {
            Files.createDirectories(stateDir)
            val datei = stateDir.resolve(DATEI).toAbsolutePath().normalize()
            if (!gehalten.add(datei)) return null
            try {
                val kanal = FileChannel.open(datei, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
                val sperre = try {
                    kanal.tryLock()
                } catch (e: OverlappingFileLockException) {
                    // Dieselbe JVM hält die Sperre über einen anderen Weg zur Datei (z. B. einen Symlink).
                    null
                } catch (e: Exception) {
                    kanal.close()
                    throw e
                }
                if (sperre == null) {
                    kanal.close()
                    gehalten.remove(datei)
                    return null
                }
                return Dienstsperre(datei, kanal, sperre)
            } catch (e: Exception) {
                gehalten.remove(datei)
                throw e
            }
        }
    }
}
