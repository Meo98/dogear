package app.liber.server.bibliothek.scan

import app.liber.server.bibliothek.BuchZeile
import app.liber.server.bibliothek.Ignoriert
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
 *
 * [eigeneRegeln] (nur unter eigenen Konten, Entscheid 14) schaltet die Ignorierliste nach Wurzel und Grösse und die
 * Pfad-Wiederverwendung ein; ohne gilt die Etappe-1-Regel. [frei] sagt, ob eine Zeile unter eigenen Regeln über ino
 * oder Fingerprint vergeben werden darf, obwohl ihr Pfad existiert (ihre Wurzel ist sicher und vollständig gelistet,
 * E15): eine fehlende Zeile, deren Pfad ein anderes Buch belegt.
 */
class Bestand(
    zeilen: List<BuchZeile>,
    ignoriert: List<Ignoriert>,
    internal val eigeneRegeln: Boolean,
    internal val gesehen: Set<String>,
    private val frei: (BuchZeile) -> Boolean = { true },
    existiert: (BuchZeile) -> Boolean,
) {
    /** Je Ort eine Zeile; stehen dort mehrere (fehlende neben einer vorhandenen), gilt die vorhandene. */
    internal val nachPfad: Map<Pair<Long, String>, BuchZeile> =
        zeilen.sortedBy { if (it.fehltSeit == null) 1 else 0 }.associateBy { it.wurzelId to it.buch.relPfad }

    /** Alle Zeilen je Ort, die vorhandene zuerst, dann die zuletzt gescannten fehlenden. */
    internal val allePfad: Map<Pair<Long, String>, List<BuchZeile>> = zeilen
        .sortedWith(compareBy<BuchZeile> { it.fehltSeit != null }.thenByDescending { it.gescannt })
        .groupBy { it.wurzelId to it.buch.relPfad }

    // Etappe-1-Regel: Pfad in irgendeiner Wurzel oder (dev, ino).
    internal val ignoriertPfade: Set<String> = ignoriert.mapTo(HashSet()) { it.relPfad }
    internal val ignoriertInodes: Set<Pair<Long, Long>> =
        ignoriert.mapNotNullTo(HashSet()) { e -> if (e.dev != null && e.ino != null) e.dev to e.ino else null }

    // Eigene Regeln: Wurzel + relpfad bzw. (dev, ino) mit Grösse.
    internal val ignoriertNachOrt: Map<Pair<Long, String>, Ignoriert> = ignoriert.associateBy { it.wurzelId to it.relPfad }
    internal val ignoriertNachInode: Map<Pair<Long, Long>, List<Ignoriert>> =
        ignoriert.filter { it.dev != null && it.ino != null }.groupBy { it.dev!! to it.ino!! }

    /** Einträge der Ignorierliste, an deren Ort jetzt ein anderes Buch liegt (Grösse und Fingerprint verschieden). */
    internal val veralteteIgnorierte: MutableSet<Long> = HashSet()

    /** Fehlende Zeilen, deren Pfad in diesem Lauf ein anderes Buch belegt hat (neue ID statt Übernahme). */
    internal val wiederverwendet: MutableSet<String> = LinkedHashSet()

    /** Abgewiesene Pfadtreffer, die über ino oder Fingerprint woanders wiedererkannt werden dürfen. */
    internal val abgewiesen: MutableMap<String, BuchZeile> = LinkedHashMap()

    /** Unter eigenen Regeln: fehlende Zeilen, deren Ort eine vorhandene Zeile belegt. */
    private val verdraengt: Set<String> = if (!eigeneRegeln) emptySet() else allePfad.values
        .filter { liste -> liste.any { it.fehltSeit == null } }
        .flatMap { liste -> liste.filter { it.fehltSeit != null } }
        .mapTo(HashSet()) { it.buch.id }

    /**
     * Bücher, deren gespeicherter Pfad nicht mehr existiert. Ein Buch mit `fehlt_seit`, dessen Pfad
     * wieder existiert, gehört nicht dazu: Es holt sich sein eigener Kandidat über den Pfad, und ein
     * anderer Kandidat (Kopie, Hardlink) darf es vorher nicht über ino oder Fingerprint wegnehmen.
     * Unter eigenen Regeln gehört eine fehlende Zeile dazu, deren Ort ein anderes Buch belegt ([frei]).
     */
    internal val fehlende: List<BuchZeile> by lazy {
        zeilen.filter { !existiert(it) || (it.buch.id in verdraengt && frei(it)) }
    }

    /** [fehlende] und die in diesem Lauf am eigenen Pfad abgewiesenen Zeilen. */
    internal fun offen(): List<BuchZeile> {
        if (abgewiesen.isEmpty()) return fehlende
        val schon = fehlende.mapTo(HashSet()) { it.buch.id }
        return fehlende + abgewiesen.values.filter { it.buch.id !in schon && frei(it) }
    }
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
 * 1. Ignorierliste (Pfad oder `(dev, ino)`), dann exakter Pfad (Wurzel + relpfad); unter eigenen Regeln
 *    [ignoriertEigen] und [pfadTrefferEigen].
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
    fun offen(k: Kandidat) = b.offen().filter { it.buch.id !in vergeben && it.istDatei == k.istDatei }

    // 1. Ignorierliste und Pfad.
    kandidaten.forEachIndexed { i, k ->
        if (if (b.eigeneRegeln) ignoriertEigen(k, b, fp) else ignoriertEtappe1(k, b)) {
            ergebnis[i] = Zuordnung.Ignoriert
            return@forEachIndexed
        }
        val z = (if (b.eigeneRegeln) pfadTrefferEigen(k, b, vergeben, fp) else b.nachPfad[k.wurzel.id to k.relPfad])
            ?: return@forEachIndexed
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


/** Etappe-1-Regel (auch `nativ`+`abs`): relpfad in irgendeiner Wurzel, absoluter Pfad oder `(dev, ino)`. */
private fun ignoriertEtappe1(k: Kandidat, b: Bestand): Boolean =
    k.relPfad in b.ignoriertPfade || k.pfad.toString() in b.ignoriertPfade ||
        (k.dev != null && k.ino != null && (k.dev to k.ino) in b.ignoriertInodes)

/** Ob [z] (gespeicherte Grösse bzw. Fingerprint) zum Kandidaten mit Grössensumme [summe] passt; [fp] nur bei Bedarf. */
private fun gleicheGroesseOderInhalt(groesse: Long?, fingerprint: String?, summe: Long, fp: () -> String): Boolean =
    groesse == summe || (fingerprint != null && fingerprintSumme(fingerprint) == summe && fp() == fingerprint)

/**
 * Eigene Regel (Entscheid 14): ignoriert ist ein Kandidat mit gleicher Wurzel und relpfad, wenn der Eintrag keine
 * Grösse kennt oder Grösse bzw. Fingerprint gleich sind, und ebenso bei gleichem `(dev, ino)` mit gleicher Grösse,
 * ausser am Pfad steht schon ein vorhandenes Buch (Hardlink des entfernten Doppelten).
 * Liegt am ignorierten Ort ein anderes Buch (Grösse und Fingerprint verschieden), gilt der Eintrag als veraltet
 * ([Bestand.veralteteIgnorierte]); der Scanner löscht ihn.
 */
private fun ignoriertEigen(k: Kandidat, b: Bestand, fp: (Kandidat) -> String): Boolean {
    val summe = k.dateien.sumOf { it.groesse }
    b.ignoriertNachOrt[k.wurzel.id to k.relPfad]?.let { e ->
        if (e.groesse == null || gleicheGroesseOderInhalt(e.groesse, e.fingerprint, summe) { fp(k) }) return true
        b.veralteteIgnorierte += e.id
    }
    if (k.dev == null || k.ino == null || summe == 0L) return false
    // Ein vorhandenes Buch an seinem eigenen Pfad bleibt: Sonst nähme ein entfernter Hardlink-Doppelter (gleiches
    // dev/ino) den verbliebenen mit. Eine verschobene ignorierte Datei hat am neuen Pfad keine Zeile.
    val amPfad = b.nachPfad[k.wurzel.id to k.relPfad]
    if (amPfad != null && amPfad.fehltSeit == null) return false
    return b.ignoriertNachInode[k.dev to k.ino].orEmpty().any { it.groesse == summe }
}

/**
 * Eigene Regel (Entscheid 14) für den Pfadtreffer: Eine vorhandene Zeile am Ort trifft immer (eine ohne Unterbruch
 * ersetzte Datei behält ihre ID). Von den fehlenden trifft die erste, deren Grösse oder Fingerprint passt (ohne
 * gespeicherte Grösse jede), bei mehreren die mit gleichem Fingerprint. Passt keine, liegt am Ort ein anderes Buch:
 * kein Treffer, die fehlenden Zeilen bleiben samt Fortschritt stehen ([Bestand.wiederverwendet]) und dürfen woanders
 * wiedererkannt werden ([Bestand.abgewiesen]).
 */
private fun pfadTrefferEigen(k: Kandidat, b: Bestand, vergeben: Set<String>, fp: (Kandidat) -> String): BuchZeile? {
    val amOrt = b.allePfad[k.wurzel.id to k.relPfad] ?: return null
    amOrt.firstOrNull { it.fehltSeit == null }?.let { return it }
    val summe = k.dateien.sumOf { it.groesse }
    val offen = amOrt.filter { it.buch.id !in vergeben }
    // Alle schon vergeben (zweimal derselbe Pfad): wie bisher als Fehler des Aufrufers melden (check in zuordnenAlle).
    if (offen.isEmpty()) return amOrt.first()
    val passend = offen.filter { z ->
        val groesse = z.buch.groesse ?: fingerprintSumme(z.fingerprint)
        groesse == null || gleicheGroesseOderInhalt(groesse, z.fingerprint, summe) { fp(k) }
    }
    if (passend.isNotEmpty()) {
        return if (passend.size == 1) passend.single() else passend.firstOrNull { it.fingerprint == fp(k) } ?: passend.first()
    }
    for (z in offen) {
        b.wiederverwendet += z.buch.id
        b.abgewiesen[z.buch.id] = z
    }
    return null
}
