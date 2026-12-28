package app.liber.server.bibliothek

import app.liber.server.bild.UngueltigesBild
import app.liber.server.bild.jpegVerkleinert
import app.liber.server.verwaltung.bildEndung
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/** Gespeichertes Original: Dateiname im Buchordner (`<quelle>.<ext>`) und sha256 (Hex) der Bytes. */
data class CoverInfo(val datei: String, val hash: String)

/**
 * Cover der eigenen Bibliothek (Ruling 16). Originale liegen in `stateDir/cover/<buchId>/<quelle>.<ext>`,
 * JPEG-Vorschauen in `cacheDir/cover/<buchId>/<hash16>-<breite>.jpg`. Ausgeliefert werden nur die neu
 * kodierten Vorschauen (E5), nie das Original. Alle Pfade entstehen aus der geprüften Buch-ID, einer
 * festen Quelle und der Endung aus den Magic Bytes, nie aus Dateiinhalt.
 */
class CoverAblage(stateDir: Path, cacheDir: Path) {

    private val originale = stateDir.resolve("cover")
    private val vorschauen = cacheDir.resolve("cover")
    /** Feste Zahl Sperren, nach Pfad-Hash verteilt (begrenzt, wächst nicht mit der Zahl der Bücher). */
    private val sperren = Array(SPERREN) { Any() }

    /**
     * Speichert [bytes] als Original der Quelle [quelle]. Nur JPEG, PNG, WebP oder GIF nach Magic Bytes
     * und höchstens [MAX_BYTES]; sonst null. Ein älteres Original derselben Quelle mit anderer Endung und
     * Vorschauen eines anderen Originals werden entfernt.
     */
    fun speichern(buchId: String, bytes: ByteArray, quelle: String = "extrahiert"): CoverInfo? {
        pruefeId(buchId)
        require(QUELLE.matches(quelle)) { "Ungültige Cover-Quelle" }
        if (bytes.size > MAX_BYTES) return null
        val endung = endung(bytes) ?: return null
        val hash = sha256(bytes)
        val ordner = originale.resolve(buchId)
        val datei = "$quelle.$endung"
        synchronized(sperre(ordner)) {
            schreibeAtomar(ordner, datei, bytes)
            ordner.listDirectoryEntries("$quelle.*").filter { it.name != datei }.forEach { Files.deleteIfExists(it) }
        }
        val cache = vorschauen.resolve(buchId)
        synchronized(sperre(cache)) {
            if (Files.isDirectory(cache)) {
                // Nur fertige Vorschauen anderer Originale; Temp-Dateien (beginnen mit «.») gehören laufenden Vorschauen.
                cache.listDirectoryEntries("*.jpg")
                    .filter { !it.name.startsWith(".") && !it.name.startsWith(hash.take(16) + "-") }
                    .forEach { Files.deleteIfExists(it) }
            }
        }
        return CoverInfo(datei, hash)
    }

    /**
     * JPEG-Vorschau (q 0.85, höchstens [breite] px breit, nie hochskaliert) des Originals [info]: aus dem
     * Cache, sonst neu erzeugt und atomar abgelegt. Fehlendes oder nicht lesbares Original → [UngueltigesBild].
     */
    fun vorschau(buchId: String, info: CoverInfo, breite: Int = 400): Path {
        pruefeId(buchId)
        require(DATEI.matches(info.datei)) { "Ungültiger Cover-Dateiname" }
        require(HASH.matches(info.hash)) { "Ungültiger Cover-Hash" }
        require(breite in 1..MAX_BREITE) { "Ungültige Breite $breite" }
        val ordner = vorschauen.resolve(buchId)
        val name = "${info.hash.take(16)}-$breite.jpg"
        val ziel = ordner.resolve(name)
        synchronized(sperre(ziel)) {
            if (Files.exists(ziel)) return ziel
            val original = try {
                Files.readAllBytes(originale.resolve(buchId).resolve(info.datei))
            } catch (e: java.nio.file.NoSuchFileException) {
                throw UngueltigesBild("Cover-Original fehlt")
            }
            schreibeAtomar(ordner, name, jpegVerkleinert(original, maxBreite = breite))
        }
        return ziel
    }

    /** Entfernt Originale und Vorschauen des Buchs (fehlt etwas, ist das kein Fehler). */
    fun entfernen(buchId: String) {
        pruefeId(buchId)
        for (ordner in listOf(originale.resolve(buchId), vorschauen.resolve(buchId))) {
            synchronized(sperre(ordner)) { ordner.toFile().deleteRecursively() }
        }
    }

    /**
     * Zieht die Originale von [alt] nach [neu] um (ID-Umschreibung, I1); die Vorschauen von [alt] werden verworfen
     * (sie entstehen neu). Der Aufrufer stellt sicher, dass in der Datenbank noch [alt] gilt. Gibt es unter [neu]
     * schon einen Ordner, ist er verwaist (Rest eines abgebrochenen Laufs) und wird vorher entfernt. Hat [alt] keine
     * Originale, bleibt [neu] unberührt: Nach einem Absturz zwischen Umzug und Commit liegen sie schon dort.
     */
    fun umbenennen(alt: String, neu: String) {
        pruefeId(alt)
        pruefeId(neu)
        val von = originale.resolve(alt)
        val nach = originale.resolve(neu)
        synchronized(sperre(von)) {
            synchronized(sperre(nach)) {
                if (Files.isDirectory(von)) {
                    if (Files.exists(nach, java.nio.file.LinkOption.NOFOLLOW_LINKS)) nach.toFile().deleteRecursively()
                    Files.move(von, nach, StandardCopyOption.ATOMIC_MOVE)
                }
            }
        }
        val cache = vorschauen.resolve(alt)
        synchronized(sperre(cache)) { cache.toFile().deleteRecursively() }
    }

    private fun sperre(pfad: Path): Any = sperren[Math.floorMod(pfad.toString().hashCode(), SPERREN)]

    private fun schreibeAtomar(ordner: Path, name: String, bytes: ByteArray) {
        Files.createDirectories(ordner)
        val temp = Files.createTempFile(ordner, ".cover", ".tmp")
        try {
            Files.write(temp, bytes)
            Files.move(temp, ordner.resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    companion object {
        const val MAX_BYTES = 10 * 1024 * 1024
        private const val MAX_BREITE = 4000
        private const val SPERREN = 64
        private val ID = Regex("[A-Za-z0-9_-]+")
        private val QUELLE = Regex("[a-z]+")
        private val DATEI = Regex("[a-z]+\\.(jpg|png|webp|gif)")
        private val HASH = Regex("[0-9a-f]{64}")

        private fun pruefeId(buchId: String) = require(ID.matches(buchId)) { "Ungültige Buch-ID" }

        /** Endung nach Magic Bytes: JPEG/PNG/WebP über [bildEndung], dazu GIF (E5: Leser nehmen GIF an). */
        private fun endung(bytes: ByteArray): String? = bildEndung(bytes) ?: if (istGif(bytes)) "gif" else null

        private fun istGif(b: ByteArray): Boolean =
            b.size >= 6 && String(b, 0, 6, Charsets.ISO_8859_1).let { it == "GIF87a" || it == "GIF89a" }

        private fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
