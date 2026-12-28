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
 * Ordnet [k] einem gespeicherten Buch zu (Ruling 11/12): Ignorierliste (Pfad oder `(dev, ino)`), dann
 * exakter Pfad, dann unter den fehlenden und in diesem Lauf noch nicht gesehenen Büchern eindeutig
 * `(dev, ino)`, sonst eindeutig der Fingerprint, sonst neu. [fp] (Fingerprint von [k]) wird nur
 * aufgerufen, wenn ein fehlendes Buch mit gleicher Grössensumme ihn braucht.
 *
 * Schutz gegen falsches Zusammenlegen: Ordner und Einzeldatei werden nie verwechselt, und ein
 * ino-Treffer zählt nur, wenn die Grössensumme zum gespeicherten Fingerprint passt (sonst hat das
 * Dateisystem die ino einer gelöschten Datei an eine fremde vergeben).
 */
fun zuordnen(k: Kandidat, b: Bestand, fp: () -> String): Zuordnung {
    // Pfad relativ zur Wurzel oder absolut; die Pflege der Liste (Etappe 2) legt die Form fest.
    if (k.relPfad in b.ignoriertPfade || k.pfad.toString() in b.ignoriertPfade) return Zuordnung.Ignoriert
    if (k.dev != null && k.ino != null && (k.dev to k.ino) in b.ignoriertInodes) return Zuordnung.Ignoriert

    b.nachPfad[k.wurzel.id to k.relPfad]?.let { return Zuordnung.Bekannt(it.buch.id, Treffer.PFAD) }

    val summe = k.dateien.sumOf { it.groesse }
    val offen = b.fehlende.filter { it.buch.id !in b.gesehen && it.istDatei == k.istDatei }

    if (k.dev != null && k.ino != null) {
        val perInode = offen.filter { z ->
            z.dev == k.dev && z.ino == k.ino && fingerprintSumme(z.fingerprint).let { it == null || it == summe }
        }
        perInode.singleOrNull()?.let { return Zuordnung.Bekannt(it.buch.id, Treffer.INODE) }
    }

    // Ohne Dateien gibt es keinen Inhalt zum Vergleichen; "0:" darf nie zwei Items verbinden.
    if (k.dateien.isEmpty()) return Zuordnung.Neu
    val gleicheGroesse = offen.filter { fingerprintSumme(it.fingerprint) == summe }
    if (gleicheGroesse.isEmpty()) return Zuordnung.Neu
    val eigener = fp()
    return gleicheGroesse.filter { it.fingerprint == eigener }.singleOrNull()
        ?.let { Zuordnung.Bekannt(it.buch.id, Treffer.FINGERPRINT) }
        ?: Zuordnung.Neu
}
