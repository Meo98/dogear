package app.liber.server.lesen

import app.liber.server.Einstellungen
import app.liber.server.abs.AbsClient
import app.liber.server.abs.AbsFehler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths

/** Pfad ausserhalb von `medienDir` (nach Auflösen von `..` und Symlinks). */
class PfadVerboten : Exception("Pfad ausserhalb von medienDir")

/** Dateipfad des Buchs aus ABS; muss real unter `medienDir` liegen (Comics und Web-Publikationen). */
internal suspend fun buchPfad(abs: AbsClient, einst: Einstellungen, token: String, id: String): Path {
    val roh = Paths.get(abs.dateipfad(token, id))
    return withContext(Dispatchers.IO) {
        try {
            val real = roh.toRealPath()
            if (!real.startsWith(einst.medienDir.toRealPath())) throw PfadVerboten()
            real
        } catch (e: NoSuchFileException) {
            throw AbsFehler(404, "Datei fehlt: $roh")
        }
    }
}
