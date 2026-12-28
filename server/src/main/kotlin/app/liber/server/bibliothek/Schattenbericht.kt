package app.liber.server.bibliothek

import app.liber.server.abs.AbsClient
import app.liber.server.abs.AbsFehler
import app.liber.server.abs.AbsItem
import app.liber.server.abs.zuBuch
import app.liber.server.backend.pfadSchluessel
import app.liber.server.bibliothek.scan.Scanner
import app.liber.shared.BuchFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Locale
import kotlin.math.abs

/**
 * Eine Abweichung zwischen ABS und der eigenen Bibliothek an einem Buch. [relPfad] ist «Ordnername/relpfad»
 * (nie absolut). [erwartet] nennt die bekannte Regel, nach der Liber bewusst anders entscheidet als ABS (E12);
 * null = echte Abweichung.
 */
@Serializable
data class SchattenAbweichung(
    val relPfad: String,
    val feld: String,
    val abs: String?,
    val nativ: String?,
    val erwartet: String? = null,
)

/** Ein Buch, das nur auf einer Seite vorkommt: Pfad und Titel, sonst nichts. */
@Serializable
data class SchattenEintrag(val relPfad: String, val titel: String, val erwartet: String? = null)

/** Je Wurzel: wie viele eigene Bücher die ABS-ID übernommen haben (E19) und wie viele eine eigene ID tragen. */
@Serializable
data class SchattenWurzel(val name: String, val buecher: Int, val absIdUebernommen: Int, val neueId: Int)

/**
 * Schattenbericht (Ruling 20): ABS gegen die eigene Bibliothek, je Pfad. [gleich] zählt die Paare ohne jede
 * Abweichung. Enthält nur Pfade relativ zu den Ordnern und Buchtitel, keine Tokens, keine absoluten Pfade.
 */
@Serializable
data class SchattenBericht(
    val erstellt: Long,
    val buecherAbs: Int,
    val buecherNativ: Int,
    val gleich: Int,
    val abweichungen: List<SchattenAbweichung>,
    val nurAbs: List<SchattenEintrag>,
    val nurNativ: List<SchattenEintrag>,
    val scanLaeuft: Boolean,
    val wurzeln: List<SchattenWurzel> = emptyList(),
)

/** Höchstens so viele `GET /api/items/{id}` laufen gleichzeitig. */
internal const val MAX_ITEM_ABRUFE = 4

/** Toleranz für Dauern und Kapitelstarts in Sekunden. */
private const val TOLERANZ_S = 0.5

/** Bekannte Regelabweichungen (E12); der Text steht so im Bericht. */
internal object Erwartet {
    const val TEIL_ORDNER = "Teil/Part-Ordner gehören zum Elternordner"
    const val BEIGABE = "Beigabe-Rangfolge (eingebettet vor Beigabe)"
    const val READER_TXT = "desc.txt/reader.txt"
    const val TAG_VORRANG = "Tag-Vorrang bei Hörbüchern"
    const val ORDNERNAME = "Ordnername-Regel (Jahr/Reihe im Namen)"
    const val DISC = "Spurreihenfolge nach Disc/Track"
    const val DUPLIKATE = "ABS entfernt doppelte Spuren"
    const val KAPITEL_JE_DATEI = "Kapitel je Datei"
    const val PDF_COVER = "PDF-Cover (Liber nimmt Seite 1, ABS keins)"
}

private val TEIL = Regex("^(teil|part)\\s*\\d+$", RegexOption.IGNORE_CASE)
private val REIHE_IM_NAMEN = Regex(" \\d+(?:[.,]\\d+)? - ")
private val META_FELDER = setOf("titel", "untertitel", "autor", "sprecher", "reihe")

/**
 * Vergleicht ABS (nur lesend, mit dem Token des Aufrufers) mit der eigenen Bibliothek in [db] über den
 * absoluten Pfad (Ruling 5/20). [scanner] null = kein Scanner (dann `scanLaeuft = false`).
 */
class SchattenVergleich(
    private val abs: AbsClient,
    private val db: BibliothekDb,
    private val wurzeln: List<Wurzel>,
    private val scanner: Scanner?,
    private val uhr: () -> Long = System::currentTimeMillis,
) {

    private class Paar(val wurzel: Wurzel, val zeile: BuchZeile, val item: AbsItem)

    suspend fun bericht(token: String): SchattenBericht {
        val laeuft = scanner?.laeuft?.value ?: false
        val ordner = abs.bibliotheken(token).filter { it.mediaType == "book" }
            .flatMap { it.folders }.mapNotNull { pfadOderNull(it.fullPath) }
        val items = abs.itemsRoh(token)
        val nativ = withContext(Dispatchers.IO) { wurzeln.flatMap { w -> db.zeilen(w.id).map { w to it } } }

        // ABS nach Pfadschlüssel (lexikalisch und real); bei gleichem Pfad gewinnt das erste Item.
        val absNach = HashMap<String, AbsItem>()
        for (item in items) {
            val p = pfadOderNull(item.path) ?: continue
            for (k in schluessel(p)) absNach.putIfAbsent(k, item)
        }
        val verwendet = HashSet<String>()
        val paare = mutableListOf<Paar>()
        val nurNativ = mutableListOf<Pair<Wurzel, BuchZeile>>()
        for ((w, z) in nativ) {
            val item = schluessel(w.pfad.resolve(z.buch.relPfad))
                .firstNotNullOfOrNull { absNach[it] }?.takeIf { it.id !in verwendet }
            if (item == null) nurNativ += w to z else {
                verwendet += item.id
                paare += Paar(w, z, item)
            }
        }
        val nurAbs = items.filter { it.id !in verwendet }

        val sperre = Semaphore(MAX_ITEM_ABRUFE)
        val jePaar = coroutineScope {
            paare.map { p -> async { vergleichen(p, token, sperre) } }.awaitAll()
        }

        val absIds = items.mapTo(HashSet()) { it.id }
        val nurAbsEintraege = nurAbs.map { SchattenEintrag(absRel(it, ordner), it.zuBuch().zuKurz(null).titel) }
        val nurNativEintraege = nurNativ.map { (w, z) -> SchattenEintrag(nativRel(w, z), z.buch.zuKurz(null).titel) }
        return SchattenBericht(
            erstellt = uhr(),
            buecherAbs = items.size,
            buecherNativ = nativ.size,
            gleich = jePaar.count { it.isEmpty() },
            abweichungen = jePaar.flatten(),
            nurAbs = teilOrdnerMarkieren(nurAbsEintraege, nurNativEintraege, kind = true),
            nurNativ = teilOrdnerMarkieren(nurNativEintraege, nurAbsEintraege, kind = false),
            scanLaeuft = laeuft,
            wurzeln = wurzeln.map { w ->
                val eigene = nativ.filter { it.first.id == w.id }
                val uebernommen = eigene.count { it.second.buch.id in absIds }
                SchattenWurzel(w.pfad.fileName?.toString().orEmpty(), eigene.size, uebernommen, eigene.size - uebernommen)
            },
        )
    }

    /** Alle Felder nach Ruling 20 für ein Paar; Spuren und Kapitel nur bei Büchern mit Audio. */
    private suspend fun vergleichen(p: Paar, token: String, sperre: Semaphore): List<SchattenAbweichung> {
        val rel = nativRel(p.wurzel, p.zeile)
        val a = p.item
        val n = p.zeile.buch
        val ak = a.zuBuch().zuKurz(null)
        val nk = n.zuKurz(null)
        val meta = a.media.metadata
        val roh = mutableListOf<Triple<String, String?, String?>>()
        fun feld(name: String, av: String?, nv: String?) {
            val x = av?.takeIf { it.isNotBlank() }
            val y = nv?.takeIf { it.isNotBlank() }
            if (x != y) roh += Triple(name, x, y)
        }
        feld("id", a.id, n.id)
        feld("titel", ak.titel, nk.titel)
        feld("untertitel", meta.subtitle, n.untertitel)
        feld("autor", ak.autor, nk.autor)
        feld("sprecher", meta.narratorName, n.sprecher.joinToString(", "))
        feld("reihe", ak.reihe, nk.reihe)
        feld("format", ak.format.name, nk.format.name)
        val ad = a.media.duration?.takeIf { it > 0 }
        val nd = n.dauer?.takeIf { it > 0 }
        if ((ad == null) != (nd == null) || (ad != null && nd != null && abs(ad - nd) > TOLERANZ_S)) {
            roh += Triple("dauer", ad?.let(::sek), nd?.let(::sek))
        }
        feld("cover", jaNein(a.media.coverPath != null), jaNein(p.zeile.cover != null))
        feld("fehlt", jaNein(a.isMissing), jaNein(n.fehlt))
        feld("ungueltig", jaNein(a.isInvalid), jaNein(n.ungueltig))

        val (spuren, kapitel) = withContext(Dispatchers.IO) { db.spuren(n.id) to db.kapitel(n.id) }
        val mitAudio = a.media.numAudioFiles > 0 || a.media.numTracks > 0 || spuren.isNotEmpty()
        val dateien by lazy { db.dateien(n.id) }
        val erwartetSpuren = HashMap<String, String>()
        // Ein Item, das ABS gerade nicht liefert, kostet nur seine Zeile; 401 (Token weg) bricht den Bericht ab.
        val detail = if (!mitAudio) null else try {
            sperre.withPermit { abs.itemRoh(token, a.id) }.media
        } catch (e: AbsFehler) {
            if (e.status == 401) throw e
            roh += Triple("abruf", "ABS ${e.status}", null)
            null
        }
        if (detail != null) {
            val dat = withContext(Dispatchers.IO) { dateien }
            val inoZuName = dat.filter { it.ino != null }.associate { it.ino.toString() to it.relPfad }
            val nachPfad = dat.associateBy { it.relPfad }
            val aIno = detail.tracks.map { it.contentUrl.substringBefore('?').substringAfterLast('/') }
            val nIno = spuren.map { nachPfad[it.datei]?.ino?.toString() }
            fun namen(inos: List<String?>) = inos.joinToString(", ") { i -> i?.let { inoZuName[it] ?: "ino $it" } ?: "?" }
            if (aIno.size != nIno.size) {
                roh += Triple("spuren", aIno.size.toString(), nIno.size.toString())
                if (aIno.size < nIno.size && nIno.containsAll(aIno)) erwartetSpuren["spuren"] = Erwartet.DUPLIKATE
            } else {
                if (nIno.none { it == null } && aIno != nIno) {
                    roh += Triple("spurfolge", namen(aIno), namen(nIno))
                    // Spuren aus mehreren Ordnern (CD 1, CD 2 …): Disc vor Track entscheidet anders als ABS.
                    if (spuren.map { it.datei.substringBeforeLast('/', "") }.distinct().size > 1) {
                        erwartetSpuren["spurfolge"] = Erwartet.DISC
                    }
                }
                detail.tracks.forEachIndexed { i, t ->
                    if (abs(t.duration - spuren[i].dauer) > TOLERANZ_S) roh += Triple("spurdauer[$i]", sek(t.duration), sek(spuren[i].dauer))
                }
            }
            // Kapitel so, wie die Clients sie sehen: eigene Kapitel, sonst eine je Spur.
            val aStarts = if (detail.chapters.isNotEmpty()) detail.chapters.map { it.start } else detail.tracks.map { it.startOffset }
            val nStarts = if (kapitel.isNotEmpty()) kapitel.map { it.start } else spuren.map { it.start }
            if (aStarts.size != nStarts.size) {
                roh += Triple("kapitel", aStarts.size.toString(), nStarts.size.toString())
            } else {
                aStarts.indices.forEach { i ->
                    if (abs(aStarts[i] - nStarts[i]) > TOLERANZ_S) roh += Triple("kapitelstart[$i]", sek(aStarts[i]), sek(nStarts[i]))
                }
            }
        }
        if (roh.isEmpty()) return emptyList()
        val alleDateien = withContext(Dispatchers.IO) { dateien }
        val namen = alleDateien.map { it.relPfad.substringAfterLast('/').lowercase() }
        val beigabe = alleDateien.any { it.art == "beigabe" }
        return roh.map { (feld, av, nv) ->
            val grund = when {
                feld in erwartetSpuren -> erwartetSpuren[feld]
                feld.startsWith("kapitel") && spuren.size > 1 -> Erwartet.KAPITEL_JE_DATEI
                feld == "cover" && av == "nein" && n.format == BuchFormat.PDF -> Erwartet.PDF_COVER
                feld !in META_FELDER -> null
                feld == "sprecher" && "reader.txt" in namen -> Erwartet.READER_TXT
                beigabe -> Erwartet.BEIGABE
                feld == "titel" && av != null && nv != null && av.endsWith(nv) -> Erwartet.ORDNERNAME
                feld == "reihe" && av == null && REIHE_IM_NAMEN.containsMatchIn(n.relPfad.substringAfterLast('/')) -> Erwartet.ORDNERNAME
                n.format == BuchFormat.HOERBUCH -> Erwartet.TAG_VORRANG
                else -> null
            }
            SchattenAbweichung(rel, feld, av, nv, grund)
        }
    }

    /**
     * Teil/Part-Ordner: ABS führt «Titel/Teil 1» als eigenes Buch, Liber hängt ihn an «Titel». Ein Eintrag ist
     * erwartet, wenn er ([kind]) unter einem Teil-Ordner liegt, dessen Elternordner auf der anderen Seite steht,
     * bzw. (nicht [kind]) selbst dieser Elternordner ist.
     */
    private fun teilOrdnerMarkieren(liste: List<SchattenEintrag>, andere: List<SchattenEintrag>, kind: Boolean): List<SchattenEintrag> {
        fun eltern(rel: String): String? {
            val teile = rel.split('/')
            val i = teile.indexOfFirst { TEIL.matches(it) }
            return if (i > 0) teile.take(i).joinToString("/") else null
        }
        val andereEltern = if (kind) andere.mapTo(HashSet()) { it.relPfad } else andere.mapNotNullTo(HashSet()) { eltern(it.relPfad) }
        return liste.map { e ->
            val treffer = if (kind) eltern(e.relPfad)?.let { it in andereEltern } == true else e.relPfad in andereEltern
            if (treffer) e.copy(erwartet = Erwartet.TEIL_ORDNER) else e
        }
    }

    private fun nativRel(w: Wurzel, z: BuchZeile): String = "${w.pfad.fileName}/${z.buch.relPfad}"

    /** Relativ zu einer Wurzel, sonst zu einem ABS-Ordner, sonst ABS-`relPath`; nie absolut. */
    private fun absRel(item: AbsItem, ordner: List<Path>): String {
        val p = pfadOderNull(item.path)
        if (p != null) {
            for (basis in wurzeln.map { it.pfad } + ordner) {
                if (p.startsWith(basis) && p != basis) return "${basis.fileName}/${basis.relativize(p)}"
            }
        }
        return item.relPath.trimStart('/').ifEmpty { "(ohne Pfad)" }
    }
}

private fun pfadOderNull(text: String): Path? = try {
    Paths.get(text).takeIf { text.isNotBlank() && it.isAbsolute }?.normalize()
} catch (e: InvalidPathException) {
    null
}

/** Lexikalischer und real aufgelöster Schlüssel (wie [app.liber.server.backend.AbsIdIndex]). */
private fun schluessel(p: Path): Set<String> =
    setOfNotNull(pfadSchluessel(p), runCatching { p.toRealPath() }.getOrNull()?.let(::pfadSchluessel))

private fun sek(s: Double): String = String.format(Locale.ROOT, "%.1f", s)

private fun jaNein(b: Boolean) = if (b) "ja" else "nein"
