package app.liber.server.bibliothek.scan

import app.liber.server.bibliothek.BuchZeile
import app.liber.server.bibliothek.IgnoriertEintrag
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

/** Woran ein Kandidat als schon bekanntes Buch erkannt wurde (Ruling 11). */
enum class Treffer { PFAD, INODE, FINGERPRINT }

sealed interface Zuordnung {
    data class Bekannt(val id: String, val wie: Treffer) : Zuordnung
    data object Neu : Zuordnung
    data object Ignoriert : Zuordnung
}

/** Bytes am Anfang und am Ende der grössten Datei, die in den Fingerprint eingehen. */
private const val RAND = 64 * 1024

/**
 * Fingerprint eines Items (Ruling 11): `"<Summe der Dateigrössen>:<sha256-hex>"`. Gehasht werden die
 * ersten und letzten 64 KiB der grössten Datei, eine Datei bis 128 KiB ganz. Namen gehen nicht ein,
 * Umbenennen ändert den Fingerprint also nicht. Sind mehrere Dateien gleich gross, gilt der kleinste
 * Hash unter ihnen; so hängt das Ergebnis weder von der Reihenfolge noch von den Namen ab.
 * Leere Liste → `"0:"`. Wirft eine IOException, wenn die Datei nicht lesbar ist.
 */
fun fingerprint(dateien: List<GefundeneDatei>): String {
    if (dateien.isEmpty()) return "0:"
    val summe = dateien.sumOf { it.groesse }
    val max = dateien.maxOf { it.groesse }
    val hash = dateien.filter { it.groesse == max }.minOf { randHash(it) }
    return "$summe:$hash"
}

private fun randHash(datei: GefundeneDatei): String {
    val sha = MessageDigest.getInstance("SHA-256")
    FileChannel.open(datei.pfad, StandardOpenOption.READ).use { kanal ->
        val laenge = kanal.size()
        if (laenge <= 2L * RAND) {
            lesen(kanal, 0, laenge.toInt(), sha)
        } else {
            lesen(kanal, 0, RAND, sha)
            lesen(kanal, laenge - RAND, RAND, sha)
        }
    }
    return sha.digest().joinToString("") { "%02x".format(it) }
}

/** Liest genau [anzahl] Bytes ab [ab] in [sha]; endet die Datei früher (gerade gekürzt), nur bis dort. */
private fun lesen(kanal: FileChannel, ab: Long, anzahl: Int, sha: MessageDigest) {
    val puffer = ByteBuffer.allocate(anzahl)
    var pos = ab
    while (puffer.hasRemaining()) {
        val n = kanal.read(puffer, pos)
        if (n < 0) break
        pos += n
    }
    puffer.flip()
    sha.update(puffer)
}

/** Grössensumme aus einem gespeicherten Fingerprint, null wenn keiner oder unlesbar. */
private fun fingerprintSumme(fp: String?): Long? = fp?.substringBefore(':', "")?.toLongOrNull()

/**
 * Der gespeicherte Bestand für einen Scanlauf. [gesehen] sind die in diesem Lauf schon zugeordneten
 * IDs; es wird bei jedem [zuordnen] neu gelesen, darf also eine mitwachsende Menge sein.
 * [existiert] prüft den gespeicherten Pfad einer Zeile; es wird je Zeile höchstens einmal und erst bei
 * Bedarf aufgerufen.
 */
class Bestand(
    zeilen: List<BuchZeile>,
    ignoriert: List<IgnoriertEintrag>,
    internal val gesehen: Set<String>,
    existiert: (BuchZeile) -> Boolean,
) {
    internal val nachPfad: Map<Pair<Long, String>, BuchZeile> = zeilen.associateBy { it.wurzelId to it.buch.relPfad }
    internal val ignoriertPfade: Set<String> = ignoriert.mapTo(HashSet()) { it.pfad }
    internal val ignoriertInodes: Set<Pair<Long, Long>> =
        ignoriert.mapNotNullTo(HashSet()) { e -> if (e.dev != null && e.ino != null) e.dev to e.ino else null }

    /**
     * Bücher, deren gespeicherter Pfad nicht mehr existiert. Ein Buch mit `fehlt_seit`, dessen Pfad
     * wieder existiert, gehört nicht dazu: Es holt sich sein eigener Kandidat über den Pfad, und ein
     * anderer Kandidat (Kopie, Hardlink) darf es vorher nicht über ino oder Fingerprint wegnehmen.
     */
    internal val fehlende: List<BuchZeile> by lazy { zeilen.filter { !existiert(it) } }
}

/**
 * Ordnet einen einzelnen Kandidaten zu, siehe [zuordnenAlle]. Für einen ganzen Scanlauf nicht
 * einzeln aufrufen: Dann könnte eine Kopie über den Fingerprint eine ID nehmen, die ein später
 * gelaufener Kandidat über die ino bekommen hätte.
 */
fun zuordnen(k: Kandidat, b: Bestand, fp: () -> String): Zuordnung = zuordnenAlle(listOf(k), b) { fp() }.single()

/**
 * Ordnet alle [kandidaten] eines Laufs gespeicherten Büchern zu (Ruling 11/12); Ergebnis in derselben
 * Reihenfolge. Drei Durchgänge, damit ein stärkerer Treffer nie einem schwächeren weichen muss:
 * 1. Ignorierliste (Pfad oder `(dev, ino)`), dann exakter Pfad (Wurzel + relpfad).
 * 2. Unter den fehlenden, noch nicht vergebenen Büchern eindeutig `(dev, ino)`.
 * 3. Für den Rest eindeutig der Fingerprint, sonst [Zuordnung.Neu].
 *
 * Vergeben gilt eine ID, wenn sie in [Bestand.gesehen] steht oder in einem früheren Durchgang oder
 * für einen früheren Kandidaten zugeordnet wurde. [fp] wird je Kandidat höchstens einmal und nur
 * aufgerufen, wenn ein offenes fehlendes Buch mit gleicher Grössensumme ihn braucht.
 *
 * Schutz gegen falsches Zusammenlegen: Ordner und Einzeldatei werden nie verwechselt; ein Kandidat
 * ohne Bytes (keine Dateien oder nur leere) trifft nie über ino oder Fingerprint; ein ino-Treffer
 * zählt nur, wenn die Grössensumme zum gespeicherten Fingerprint passt (ersatzweise zu
 * `buch.groesse`, ohne beides kein ino-Treffer). Sonst hätte das Dateisystem die ino einer
 * gelöschten Datei an eine fremde vergeben.
 *
 * Wirft IllegalStateException, wenn ein Pfadtreffer eine schon vergebene ID trifft (zweimal derselbe
 * Pfad in einem Lauf: Fehler des Aufrufers).
 */
fun zuordnenAlle(kandidaten: List<Kandidat>, b: Bestand, fp: (Kandidat) -> String): List<Zuordnung> {
    val ergebnis = arrayOfNulls<Zuordnung>(kandidaten.size)
    val vergeben = HashSet(b.gesehen)
    fun offen(k: Kandidat) = b.fehlende.filter { it.buch.id !in vergeben && it.istDatei == k.istDatei }

    // 1. Ignorierliste und Pfad.
    kandidaten.forEachIndexed { i, k ->
        // Pfad relativ zur Wurzel oder absolut; die Pflege der Liste (Etappe 2) legt die Form fest.
        if (k.relPfad in b.ignoriertPfade || k.pfad.toString() in b.ignoriertPfade ||
            (k.dev != null && k.ino != null && (k.dev to k.ino) in b.ignoriertInodes)
        ) {
            ergebnis[i] = Zuordnung.Ignoriert
            return@forEachIndexed
        }
        val z = b.nachPfad[k.wurzel.id to k.relPfad] ?: return@forEachIndexed
        check(vergeben.add(z.buch.id)) { "Buch ${z.buch.id} in diesem Lauf schon vergeben (Pfad ${k.relPfad})" }
        ergebnis[i] = Zuordnung.Bekannt(z.buch.id, Treffer.PFAD)
    }

    // 2. (dev, ino) unter den fehlenden.
    kandidaten.forEachIndexed { i, k ->
        if (ergebnis[i] != null || k.dev == null || k.ino == null) return@forEachIndexed
        val summe = k.dateien.sumOf { it.groesse }
        if (summe == 0L) return@forEachIndexed
        val treffer = offen(k).filter { z ->
            z.dev == k.dev && z.ino == k.ino && (fingerprintSumme(z.fingerprint) ?: z.buch.groesse) == summe
        }.singleOrNull() ?: return@forEachIndexed
        vergeben += treffer.buch.id
        ergebnis[i] = Zuordnung.Bekannt(treffer.buch.id, Treffer.INODE)
    }

    // 3. Fingerprint für den Rest.
    kandidaten.forEachIndexed { i, k ->
        if (ergebnis[i] != null) return@forEachIndexed
        ergebnis[i] = Zuordnung.Neu
        val summe = k.dateien.sumOf { it.groesse }
        // Ohne Bytes gibt es keinen Inhalt zum Vergleichen; "0:" darf nie zwei Items verbinden.
        if (summe == 0L) return@forEachIndexed
        val gleicheGroesse = offen(k).filter { fingerprintSumme(it.fingerprint) == summe }
        if (gleicheGroesse.isEmpty()) return@forEachIndexed
        val eigener = fp(k)
        val treffer = gleicheGroesse.filter { it.fingerprint == eigener }.singleOrNull() ?: return@forEachIndexed
        vergeben += treffer.buch.id
        ergebnis[i] = Zuordnung.Bekannt(treffer.buch.id, Treffer.FINGERPRINT)
    }

    return ergebnis.map { it!! }
}
