package app.liber.server.bibliothek.scan

import app.liber.server.bibliothek.Wurzel
import app.liber.server.comic.NATUERLICHE_REIHENFOLGE
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** Art einer Datei im Item-Ordner, nach Endung (Ruling 7). */
enum class DateiArt { EBOOK, AUDIO, BILD, BEIGABE, SONST }

/**
 * Eine Datei eines Kandidaten. `relPfad` ist relativ zum Item-Ordner (bei einer Einzeldatei
 * der Dateiname), mit `/` getrennt. `mtime` in Millisekunden.
 */
data class GefundeneDatei(
    val relPfad: String,
    val pfad: Path,
    val art: DateiArt,
    val groesse: Long,
    val mtime: Long,
    val dev: Long?,
    val ino: Long?,
)

/**
 * Ein mögliches Buch: ein Item-Ordner oder eine Einzeldatei direkt in der Wurzel.
 * `relPfad` ist relativ zur Wurzel; `dev`/`ino` gehören zum Item-Pfad selbst.
 */
data class Kandidat(
    val wurzel: Wurzel,
    val relPfad: String,
    val istDatei: Boolean,
    val pfad: Path,
    val dev: Long?,
    val ino: Long?,
    val dateien: List<GefundeneDatei>,
)

private val log = LoggerFactory.getLogger("app.liber.server.bibliothek.scan.Ordnerlauf")

// Endungen wie ABS 2.38.0 (`utils/globals.js`) plus `fb2` aus Ruling 7; ABS-Extras (aif, webma, awb,
// caf, mpg, mpeg) bleiben dabei, damit dieselben Ordner Items werden wie unter ABS.
private val EBOOK_ENDUNGEN = setOf("epub", "pdf", "cbz", "cbr", "mobi", "azw3", "fb2")
private val AUDIO_ENDUNGEN = setOf(
    "mp3", "m4a", "m4b", "mp4", "aac", "flac", "ogg", "oga", "opus", "wav", "webm", "mka", "wma", "aiff",
    "aif", "webma", "awb", "caf", "mpg", "mpeg",
)
private val BILD_ENDUNGEN = setOf("jpg", "jpeg", "png", "webp")
private val BEIGABE_ENDUNGEN = setOf("opf", "nfo")

// Ruling 7 plus die übrigen Endungen, die ABS (`fileUtils.shouldIgnoreFile`) verwirft.
private val TEMP_ENDUNGEN = setOf(
    "part", "tmp", "!qb", "crdownload", "partial~",
    "download", "bak", "old", "temp", "tempfile", "tempfile~",
)

/** CD-/Teil-Ordner, die zum Elternordner gehören (Ruling 7). */
private val CD_ORDNER = Regex("^(cd|disc|disk|teil|part)\\s*\\d+$", RegexOption.IGNORE_CASE)

/** Tiefste Ebene unter der Wurzel, die noch gelaufen wird (Autor/Reihe/Titel/CD/Datei braucht 5). */
internal const val MAX_TIEFE = 16

private fun endung(name: String): String = name.substringAfterLast('.', "").lowercase()

fun dateiArt(name: String): DateiArt {
    val datei = name.substringAfterLast('/')
    if (datei.equals("metadata.json", ignoreCase = true)) return DateiArt.BEIGABE
    return when (endung(datei)) {
        in EBOOK_ENDUNGEN -> DateiArt.EBOOK
        in AUDIO_ENDUNGEN -> DateiArt.AUDIO
        in BILD_ENDUNGEN -> DateiArt.BILD
        in BEIGABE_ENDUNGEN -> DateiArt.BEIGABE
        else -> DateiArt.SONST
    }
}

/**
 * Ob ein Datei- oder Ordnername (oder ein Pfad mit `/`, dann jeder Teil) übergangen wird:
 * Punkt-Namen, `@eaDir`, `__MACOSX` und `_UNPACK_*` in jedem Teil; Endungen halb geladener Dateien
 * nur am letzten Teil und nur, wenn er eine Datei ist ([ordner] false). Wie ABS prüft das die Endung
 * des Dateinamens: Ein Ordner «Notizen.old» ist kein halb geladenes File.
 */
fun istTemporaer(name: String, ordner: Boolean = false): Boolean {
    val teile = name.split('/')
    if (teile.any { teil -> teil.startsWith(".") || teil.contains("@eaDir") || teil == "__MACOSX" || teil.startsWith("_UNPACK_") }) {
        return true
    }
    val letzter = teile.last()
    return !ordner && letzter.contains('.') && endung(letzter) in TEMP_ENDUNGEN
}

private fun istMedium(art: DateiArt) = art == DateiArt.EBOOK || art == DateiArt.AUDIO

/** `unix:dev,ino` ohne Links zu folgen; null, wo das Dateisystem es nicht kennt. */
private fun devIno(p: Path): Pair<Long?, Long?> = try {
    val a = Files.readAttributes(p, "unix:dev,ino", LinkOption.NOFOLLOW_LINKS)
    (a["dev"] as? Long) to (a["ino"] as? Long)
} catch (e: UnsupportedOperationException) {
    null to null
} catch (e: IOException) {
    null to null
}

/** Eine reguläre Datei mit ihren Pfadteilen relativ zur Wurzel. */
private class Fund(val teile: List<String>, val groesse: Long, val mtime: Long)

/**
 * Ergebnis eines Ordnerlaufs. [lesbar] ist false, wenn die Wurzel selbst kein lesbarer Ordner ist
 * (offline, Ruling 13). [vollstaendig] ist false, wenn unterwegs etwas nicht lesbar war (Unterordner
 * ohne Rechte, Lauf abgebrochen) oder der Teilbaum ungültig ist: Dann fehlen womöglich Kandidaten,
 * und der Scanner darf daraus nichts als fehlend markieren (E11).
 */
data class Ordnerlauf(val kandidaten: List<Kandidat>, val lesbar: Boolean, val vollstaendig: Boolean)

/**
 * Läuft eine Wurzel (oder nur den Teilbaum `teilbaum`, den obersten Eintrag darunter) ab und
 * bestimmt die Item-Grenzen wie ABS 2.38.0 (Ruling 7). Symlinks unter der Wurzel werden nie
 * verfolgt und übersprungen; die Tiefe ist auf [MAX_TIEFE] begrenzt. Eine fehlende oder
 * unlesbare Wurzel ergibt eine leere Liste (die Entscheidung «offline» trifft der Scanner).
 */
fun ordnerLaufen(wurzel: Wurzel, teilbaum: String? = null): List<Kandidat> = ordnerLauf(wurzel, teilbaum).kandidaten

/** Wie [ordnerLaufen], meldet aber zusätzlich, ob die Wurzel lesbar und der Lauf vollständig war. */
fun ordnerLauf(wurzel: Wurzel, teilbaum: String? = null): Ordnerlauf {
    if (teilbaum != null && !gueltigerTeilbaum(teilbaum)) return Ordnerlauf(emptyList(), lesbar = true, vollstaendig = false)
    val echt = try {
        wurzel.pfad.toRealPath()
    } catch (e: IOException) {
        log.warn("Wurzel {} nicht lesbar: {}", wurzel.pfad, e.message)
        return Ordnerlauf(emptyList(), lesbar = false, vollstaendig = false)
    }
    if (!Files.isDirectory(echt, LinkOption.NOFOLLOW_LINKS) || !Files.isReadable(echt)) {
        return Ordnerlauf(emptyList(), lesbar = false, vollstaendig = false)
    }

    val funde = mutableListOf<Fund>()
    val start = if (teilbaum == null) echt else echt.resolve(teilbaum)
    // Ein verschwundener Teilbaum ist vollständig gelaufen: Seine Bücher fehlen wirklich.
    if (teilbaum != null && !Files.exists(start, LinkOption.NOFOLLOW_LINKS)) return Ordnerlauf(emptyList(), lesbar = true, vollstaendig = true)
    val tiefe = if (teilbaum == null) MAX_TIEFE else MAX_TIEFE - 1
    val sammler = Sammler(echt, funde)
    try {
        Files.walkFileTree(start, emptySet<FileVisitOption>(), tiefe, sammler)
    } catch (e: IOException) {
        log.warn("Ordnerlauf in {} abgebrochen: {}", start, e.message)
        return Ordnerlauf(emptyList(), lesbar = true, vollstaendig = false)
    }
    return Ordnerlauf(gruppieren(wurzel, echt, funde), lesbar = true, vollstaendig = !sammler.fehler)
}

private fun gueltigerTeilbaum(t: String): Boolean =
    t.isNotEmpty() && t != "." && t != ".." && '/' !in t && '\u0000' !in t

/** Sammelt reguläre Dateien; übergeht temporäre Namen, Symlinks und Ordner mit `.ignore`. */
private class Sammler(private val echt: Path, private val funde: MutableList<Fund>) : SimpleFileVisitor<Path>() {
    /** Ob ein Eintrag nicht lesbar war; dann ist der Lauf unvollständig. */
    var fehler = false
        private set

    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
        if (dir == echt) return FileVisitResult.CONTINUE
        if (attrs.isSymbolicLink) return FileVisitResult.SKIP_SUBTREE
        if (istTemporaer(dir.fileName.toString(), ordner = true)) return FileVisitResult.SKIP_SUBTREE
        // Wie ABS: `.ignore` blendet den Ordner samt Unterordnern aus, aber nicht in der Wurzel.
        if (Files.exists(dir.resolve(".ignore"), LinkOption.NOFOLLOW_LINKS)) {
            log.debug("Ordner mit .ignore übergangen: {}", dir)
            return FileVisitResult.SKIP_SUBTREE
        }
        return FileVisitResult.CONTINUE
    }

    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
        // Ordner auf der Tiefengrenze kommen hier an; Symlinks und Sonderdateien ebenso.
        if (!attrs.isRegularFile || attrs.isSymbolicLink) {
            if (attrs.isDirectory) log.debug("Zu tief, übergangen: {}", file)
            return FileVisitResult.CONTINUE
        }
        val name = file.fileName.toString()
        if (istTemporaer(name)) return FileVisitResult.CONTINUE
        val teile = echt.relativize(file).map { it.toString() }
        funde += Fund(teile, attrs.size(), attrs.lastModifiedTime().toMillis())
        return FileVisitResult.CONTINUE
    }

    override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
        log.warn("Nicht lesbar, übergangen: {} ({})", file, exc.message)
        fehler = true
        return FileVisitResult.CONTINUE
    }
}

/**
 * Bestimmt die Item-Ordner: Medien direkt in der Wurzel sind je ein Einzeldatei-Item; sonst ist
 * der Ordner mit der Mediendatei ein Item, ein CD-Ordner zählt zum Eltern, und ein Item unter einem
 * anderen Item gehört zum oberen. Alle übrigen Dateien unter einem Item-Ordner gehören dazu.
 */
private fun gruppieren(wurzel: Wurzel, echt: Path, funde: List<Fund>): List<Kandidat> {
    val itemOrdner = mutableSetOf<List<String>>()
    for (f in funde) {
        if (f.teile.size < 2 || !istMedium(dateiArt(f.teile.last()))) continue
        var ordner = f.teile.dropLast(1)
        if (ordner.size >= 2 && CD_ORDNER.matches(ordner.last())) ordner = ordner.dropLast(1)
        itemOrdner += ordner
    }
    // Verschachtelte Item-Ordner in den obersten falten.
    val oberste = itemOrdner.filter { o -> (1 until o.size).none { o.take(it) in itemOrdner } }.toSet()

    val zuItem = mutableMapOf<List<String>, MutableList<Fund>>()
    val einzeln = mutableListOf<Fund>()
    for (f in funde) {
        if (f.teile.size == 1) {
            if (istMedium(dateiArt(f.teile[0]))) einzeln += f
            continue
        }
        val ordner = (1 until f.teile.size).map { f.teile.take(it) }.firstOrNull { it in oberste } ?: continue
        zuItem.getOrPut(ordner) { mutableListOf() } += f
    }

    val kandidaten = mutableListOf<Kandidat>()
    for (f in einzeln) {
        val name = f.teile[0]
        val pfad = wurzel.pfad.resolve(name)
        val (dev, ino) = devIno(echt.resolve(name))
        val datei = GefundeneDatei(name, pfad, dateiArt(name), f.groesse, f.mtime, dev, ino)
        kandidaten += Kandidat(wurzel, name, true, pfad, dev, ino, listOf(datei))
    }
    for ((ordner, liste) in zuItem) {
        val rel = ordner.joinToString("/")
        val pfad = wurzel.pfad.resolve(rel)
        val (dev, ino) = devIno(echt.resolve(rel))
        val dateien = liste.map { f ->
            val innen = f.teile.drop(ordner.size).joinToString("/")
            val (fDev, fIno) = devIno(echt.resolve(f.teile.joinToString("/")))
            GefundeneDatei(innen, pfad.resolve(innen), dateiArt(innen), f.groesse, f.mtime, fDev, fIno)
        }.sortedWith(compareBy(NATUERLICHE_REIHENFOLGE) { it.relPfad })
        kandidaten += Kandidat(wurzel, rel, false, pfad, dev, ino, dateien)
    }
    return kandidaten.sortedWith(compareBy(NATUERLICHE_REIHENFOLGE) { it.relPfad })
}
