package app.liber.server.bibliothek

import app.liber.server.backend.NichtGefunden
import app.liber.server.backend.NichtVerfuegbar
import app.liber.server.lesen.PfadVerboten
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.DirectoryStream
import java.nio.file.FileSystemException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes

/** Ordnername des Papierkorbs direkt unter jeder Wurzel; als Punkt-Name übergehen ihn Scanner und Watcher. */
const val PAPIERKORB = ".liber-papierkorb"

internal const val SCHREIBGESCHUETZT = "Medienordner schreibgeschützt – Löschen nicht möglich"

private val log = LoggerFactory.getLogger("app.liber.server.bibliothek.Loeschen")

private val NOFOLLOW = LinkOption.NOFOLLOW_LINKS

/**
 * Verschiebt das Buch unter [buchPfad] (Datei oder Ordner) atomar nach `<wurzel>/.liber-papierkorb/<buchId>-<zeit>`
 * und gibt den neuen Pfad zurück (Entscheid 16, P19). Vorher wird geprüft:
 * - [buchPfad] selbst ist kein Symlink (`NOFOLLOW_LINKS`): ein Link fiele sonst samt seinem Ziel, das ein anderes
 *   Buch oder etwas ausserhalb sein kann;
 * - der real aufgelöste Pfad liegt unter der realen [wurzel], ist nicht die Wurzel und nicht im Papierkorb;
 * - der Papierkorb ist ein echter Ordner (kein Symlink hinaus).
 * Verschoben wird der reale Pfad. Wirft [PfadVerboten], [NichtGefunden] oder [NichtVerfuegbar] mit
 * [SCHREIBGESCHUETZT], wenn der Papierkorb nicht anzulegen oder das Verschieben nicht möglich ist; dann ist
 * nichts verändert (höchstens ein leerer Papierkorb-Ordner angelegt).
 */
internal fun inPapierkorb(wurzel: Path, buchPfad: Path, buchId: String): Path = verschieben(wurzel, buchPfad, buchId).nach

/** Ein Buch im Papierkorb: [von] ist der reale Pfad vorher, [nach] der Eintrag im Papierkorb. */
internal data class Verschoben(val von: Path, val nach: Path)

/** Wie [inPapierkorb], gibt aber auch den realen Pfad vorher (für das Zurückverschieben). */
internal fun verschieben(wurzel: Path, buchPfad: Path, buchId: String): Verschoben {
    val realeWurzel = try {
        wurzel.toRealPath()
    } catch (e: IOException) {
        throw NichtGefunden("Wurzel fehlt")
    }
    val real = try {
        if (Files.isSymbolicLink(buchPfad)) throw PfadVerboten()
        buchPfad.toRealPath()
    } catch (e: NoSuchFileException) {
        throw NichtGefunden("Datei fehlt")
    } catch (e: NotDirectoryException) {
        throw NichtGefunden("Datei fehlt")
    } catch (e: FileSystemException) {
        throw PfadVerboten() // kein Zugriff, Symlink-Schleife u. ä.
    }
    val korb = realeWurzel.resolve(PAPIERKORB)
    if (!real.startsWith(realeWurzel) || real == realeWurzel || real.startsWith(korb)) throw PfadVerboten()

    if (Files.isSymbolicLink(korb)) throw PfadVerboten()
    try {
        if (!Files.isDirectory(korb, NOFOLLOW)) Files.createDirectory(korb)
    } catch (e: IOException) {
        // Gleichzeitig angelegt ist kein Fehler; sonst ist die Wurzel nicht beschreibbar.
        if (!Files.isDirectory(korb, NOFOLLOW)) throw NichtVerfuegbar(SCHREIBGESCHUETZT)
    }

    // Ein freier Name: ATOMIC_MOVE ersetzt unter Linux ein vorhandenes Ziel kommentarlos.
    val zeit = System.currentTimeMillis()
    var ziel = korb.resolve("$buchId-$zeit")
    var n = 1
    while (Files.exists(ziel, NOFOLLOW)) ziel = korb.resolve("$buchId-$zeit-${n++}")
    try {
        Files.move(real, ziel, StandardCopyOption.ATOMIC_MOVE)
    } catch (e: NoSuchFileException) {
        if (!Files.exists(real, NOFOLLOW)) throw NichtGefunden("Datei fehlt")
        throw NichtVerfuegbar(SCHREIBGESCHUETZT)
    } catch (e: IOException) {
        // Schreibschutz (EACCES, EROFS), anderes Dateisystem (kein atomares Verschieben) u. ä.
        log.warn("Löschen: {} nicht in den Papierkorb verschoben: {}", real, e.toString())
        throw NichtVerfuegbar(SCHREIBGESCHUETZT)
    }
    return Verschoben(real, ziel)
}

/**
 * Holt [v] aus dem Papierkorb an seinen alten Ort zurück (atomar, ohne zu ersetzen). Gibt false, wenn das misslingt;
 * dann WARN ohne Pfad, der Eintrag bleibt im Papierkorb (der nächste Start räumt ihn auf).
 */
internal fun zurueckVerschieben(v: Verschoben): Boolean = try {
    Files.move(v.nach, v.von, StandardCopyOption.ATOMIC_MOVE)
    true
} catch (e: Exception) {
    log.warn("Löschen: Buch nicht aus dem Papierkorb zurückgeholt: {}", e.javaClass.simpleName)
    false
}

/**
 * Löscht [eintrag] (einen Eintrag im Papierkorb) samt Inhalt, ohne je einem Symlink zu folgen: ein Link fällt als
 * Link, sein Ziel bleibt. Mit [sicher] über `SecureDirectoryStream` (relativ zum geöffneten Ordner, also auch gegen
 * ausgetauschte Ordner), sonst oder wenn das Dateisystem ihn nicht bietet über `walkFileTree` ohne `FOLLOW_LINKS`.
 */
internal fun papierkorbLeeren(eintrag: Path, sicher: Boolean = true) {
    val eltern = eintrag.parent
    val name = eintrag.fileName
    if (Files.isSymbolicLink(eltern)) throw PfadVerboten()
    if (sicher) {
        Files.newDirectoryStream(eltern).use { ds ->
            if (ds is SecureDirectoryStream<Path>) return sicherLoeschen(ds, name)
        }
    }
    baumLoeschen(eintrag)
}

/** Löscht [name] in [ds]: Ordner (ohne Link zu folgen) erst leeren, dann entfernen; alles andere als Datei. */
private fun sicherLoeschen(ds: SecureDirectoryStream<Path>, name: Path) {
    val attr = ds.getFileAttributeView(name, BasicFileAttributeView::class.java, NOFOLLOW).readAttributes()
    if (attr.isDirectory && !attr.isSymbolicLink) {
        ds.newDirectoryStream(name, NOFOLLOW).use { kind ->
            // Erst die Namen sammeln, dann löschen: nicht während des Lesens am Ordner ändern.
            val namen = kind.map { it.fileName }
            for (n in namen) sicherLoeschen(kind, n)
        }
        ds.deleteDirectory(name)
    } else {
        ds.deleteFile(name)
    }
}

/** Ersatzweg: `walkFileTree` ohne `FOLLOW_LINKS` besucht einen Link als Datei und löscht nur ihn. */
private fun baumLoeschen(eintrag: Path) {
    Files.walkFileTree(
        eintrag,
        object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        },
    )
}

/**
 * Räumt beim Start Reste in den Papierkörben aller [wurzeln] auf (ein Löschen, das nach dem Verschieben abbrach).
 * Fehler nur als WARN; ein Papierkorb, der ein Symlink ist, wird nicht angefasst.
 */
fun papierkorbAufraeumen(wurzeln: List<Wurzel>) {
    for (w in wurzeln) {
        val korb = w.pfad.resolve(PAPIERKORB)
        if (Files.isSymbolicLink(korb)) {
            log.warn("Papierkorb {} ist ein Symlink: nicht aufgeräumt", korb)
            continue
        }
        if (!Files.isDirectory(korb, NOFOLLOW)) continue
        val reste = try {
            Files.newDirectoryStream(korb).use { ds: DirectoryStream<Path> -> ds.toList() }
        } catch (e: IOException) {
            log.warn("Papierkorb {} nicht lesbar: {}", korb, e.toString())
            continue
        }
        for (r in reste) {
            try {
                papierkorbLeeren(r)
                log.info("Papierkorb: Rest {} entfernt", r)
            } catch (e: Exception) {
                log.warn("Papierkorb: Rest {} nicht entfernt: {}", r, e.toString())
            }
        }
    }
}
