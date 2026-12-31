package app.liber.server.uebernahme

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.Path

/**
 * Fester Ort der ABS-Kopie (Entscheid 2): `<STATE_DIR>/uebernahme/absdatabase.sqlite`, daneben die Cover-Kopie.
 * Das Werkzeug nimmt keinen Pfad als Argument; so liest es nie die Live-DB von ABS oder einen Syncthing-Ordner.
 */
class UebernahmeOrt(stateDir: Path) {
    val ordner: Path = stateDir.resolve("uebernahme")
    val kopie: Path = ordner.resolve("absdatabase.sqlite")
    val coverKopie: Path = ordner.resolve("cover")

    /**
     * Prüft den Ort, ohne Links zu folgen, und gibt den Pfad der Kopie zurück. Wirft [UebernahmeFehler] mit
     * [KOPIE_FEHLT], wenn Ordner oder Kopie fehlen, sonst mit [KOPIE_UNSICHER], wenn
     * - der Ordner ein Symlink ist, nicht 0700 ist oder nicht dem aufrufenden Benutzer gehört,
     * - er unter einem Pfad aus [verboten] liegt (wörtlich oder nach Auflösen der Vorfahren),
     * - er selbst oder ein Vorfahr `.stfolder` enthält (Syncthing),
     * - die Kopie keine gewöhnliche Datei ist (Symlink, Ordner).
     * Die Meldungen nennen nur den festen Ort, nie das Ziel eines Links (F17).
     */
    fun pruefen(verboten: List<Path> = listOf(Path("/home"), Path("/var/lib/audiobookshelf"))): Path {
        if (!Files.exists(ordner, LinkOption.NOFOLLOW_LINKS)) throw UebernahmeFehler(KOPIE_FEHLT.format(kopie))
        if (Files.isSymbolicLink(ordner)) unsicher("$ordner ist ein Symlink")
        if (!Files.isDirectory(ordner, LinkOption.NOFOLLOW_LINKS)) unsicher("$ordner ist kein Ordner")
        val rechte = Files.getPosixFilePermissions(ordner, LinkOption.NOFOLLOW_LINKS)
        if (rechte != NUR_BESITZER) unsicher("$ordner muss 0700 sein (ist ${PosixFilePermissions.toString(rechte)})")
        val besitzer = Files.getOwner(ordner, LinkOption.NOFOLLOW_LINKS).name
        val ich = System.getProperty("user.name")
        if (besitzer != ich) unsicher("$ordner gehört $besitzer, nicht $ich")

        // Wörtlicher Pfad und der Pfad mit aufgelösten Vorfahren: Ein Symlink weiter oben darf nicht helfen.
        val wege = listOf(ordner.toAbsolutePath().normalize(), ordner.parent.toRealPath().resolve(ordner.fileName))
        val verbotenAbs = verboten.map { it.toAbsolutePath().normalize() }
        for (weg in wege) {
            if (verbotenAbs.any { weg.startsWith(it) }) unsicher("$ordner liegt unter einem verbotenen Pfad")
            var vorfahr: Path? = weg
            while (vorfahr != null) {
                if (Files.exists(vorfahr.resolve(".stfolder"), LinkOption.NOFOLLOW_LINKS)) {
                    unsicher("$ordner liegt in einem Syncthing-Ordner")
                }
                vorfahr = vorfahr.parent
            }
        }

        if (!Files.exists(kopie, LinkOption.NOFOLLOW_LINKS)) throw UebernahmeFehler(KOPIE_FEHLT.format(kopie))
        if (!Files.isRegularFile(kopie, LinkOption.NOFOLLOW_LINKS)) unsicher("$kopie ist keine gewöhnliche Datei")
        return kopie
    }

    private fun unsicher(grund: String): Nothing = throw UebernahmeFehler(KOPIE_UNSICHER.format(grund))

    private companion object {
        val NUR_BESITZER = setOf(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE,
        )
    }
}
