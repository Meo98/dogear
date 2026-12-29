package app.liber.server.bibliothek

import app.liber.server.abs.AbsClient
import app.liber.server.abs.AbsFehler
import app.liber.server.abs.AbsItem
import app.liber.server.abs.AbsMedia
import app.liber.server.abs.zuBuch
import app.liber.server.backend.pfadSchluessel
import app.liber.server.bibliothek.lesen.AudioLeser
import app.liber.server.bibliothek.lesen.sprecherAusNarratorErklaert
import app.liber.server.bibliothek.scan.Scanner
import app.liber.shared.BuchFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.math.BigDecimal
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Locale
import kotlin.math.abs

/**
 * Eine Abweichung zwischen ABS und der eigenen Bibliothek an einem Buch. [relPfad] ist «Wurzelname/relpfad»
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

/**
 * Ein Buch, das nur auf einer Seite vorkommt: Pfad und Titel, sonst nichts. [mehrdeutig]: Mehrere ABS-Items
 * haben denselben Pfad, darum ist keins davon zugeordnet.
 */
@Serializable
data class SchattenEintrag(
    val relPfad: String,
    val titel: String,
    val erwartet: String? = null,
    val mehrdeutig: Boolean = false,
)

/**
 * Je Wurzel: wie viele eigene Bücher es gibt, wie viele davon die ABS-ID des Items am selben Pfad tragen
 * (E19) und wie viele nicht (eigene ID, kein oder ein anderes ABS-Gegenstück).
 */
@Serializable
data class SchattenWurzel(val name: String, val buecher: Int, val absIdUebernommen: Int, val neueId: Int)

/** Zeilen eines Felds: echte und erwartete Abweichungen. */
@Serializable
data class SchattenZaehler(val echt: Int, val erwartet: Int)

/**
 * Schattenbericht (Ruling 20): ABS gegen die eigene Bibliothek, je Pfad. [gleich] zählt die Paare ohne jede
 * Abweichung. [felder] zählt je Feld (ohne Index, z. B. `spurdauer`) über alle Zeilen, auch die gekürzten.
 * Höchstens [MAX_ZEILEN] Zeilen je Liste; dann ist [gekuerzt] gesetzt. Enthält nur Pfade relativ zu den
 * Wurzeln und Buchtitel, keine Tokens, keine absoluten Pfade.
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
    val felder: Map<String, SchattenZaehler> = emptyMap(),
    val gekuerzt: Boolean = false,
)

/** Ein Bericht läuft schon; die Route antwortet 429. */
class SchattenBerichtLaeuft : Exception("Schattenbericht läuft schon")

/** Höchstens so viele `GET /api/items/{id}` laufen gleichzeitig. */
internal const val MAX_ITEM_ABRUFE = 4

/** Höchstens so viele ffprobe-Aufrufe gleichzeitig im Bericht (je bis 30 s). */
internal const val MAX_FFPROBE = 2

/** Höchstens so viele Zeilen je Liste im Bericht. */
internal const val MAX_ZEILEN = 5000

/** Toleranz für Dauern und Kapitelstarts in Sekunden. */
private const val TOLERANZ_S = 0.5

/** Bekannte Regelabweichungen (E12); der Text steht so im Bericht. */
internal object Erwartet {
    const val TEIL_ORDNER = "Teil/Part-Ordner gehören zum Elternordner"
    const val BEIGABE = "Beigabe-Rangfolge (eingebettet vor Beigabe)"
    const val READER_TXT = "desc.txt/reader.txt"
    /** Nur Sprecher: Liber nimmt den `narrator`-Tag vor `composer`, ABS kennt nur `composer`. */
    const val TAG_VORRANG = "Sprecher aus narrator-Tag (ABS: composer)"
    const val ORDNERNAME = "Ordnername-Regel (Jahr/Reihe im Namen)"
    const val DISC = "Spurreihenfolge nach Disc/Track"
    const val DUPLIKATE = "ABS entfernt doppelte Spuren"
    const val KAPITEL_JE_DATEI = "Kapitel je Datei"
    const val PDF_COVER = "PDF-Cover (Liber nimmt Seite 1, ABS keins)"
}

private val TEIL = Regex("^(teil|part)\\s*\\d+$", RegexOption.IGNORE_CASE)

/** Ordnernamen, die Liber anders zerlegt als ABS (wie `Ordnername.kt`): Jahr vorn und «Reihe NN - Titel». */
private val JAHR_STRICH = Regex("^ *\\(?([0-9]{4})\\)? * - *(.+)$")
private val JAHR_KLAMMER = Regex("^ *\\(([0-9]{4})\\) +(.+)$")
private val LIBER_MUSTER = Regex("^(.+?) (\\d+(?:[.,]\\d+)?) - (.+)$")

/** Felder, bei denen Beigabe- und Tag-Rangfolge erklären können, warum ABS anders liegt (nie `titel`). */
private val RANGFOLGE_FELDER = setOf("untertitel", "autor", "sprecher", "reihe")

/**
 * Vergleicht ABS (nur lesend, mit dem Token des Aufrufers) mit der eigenen Bibliothek in [db] über den
 * absoluten Pfad (Ruling 5/20). [scanner] null = kein Scanner (dann `scanLaeuft = false`). Es läuft höchstens
 * ein Bericht gleichzeitig, ein zweiter wirft [SchattenBerichtLaeuft].
 */
class SchattenVergleich(
    private val abs: AbsClient,
    private val db: BibliothekDb,
    private val wurzeln: List<Wurzel>,
    private val scanner: Scanner?,
    /** Zum Nachprüfen, ob ein Sprecher wirklich aus dem `narrator`-Tag kommt; null = nie [Erwartet.TAG_VORRANG]. */
    private val audio: AudioLeser? = null,
    private val uhr: () -> Long = System::currentTimeMillis,
    private val maxZeilen: Int = MAX_ZEILEN,
) {

    private class Paar(val wurzel: Wurzel, val zeile: BuchZeile, val item: AbsItem)

    private val laufend = Mutex()
    private val ffprobeSperre = Semaphore(MAX_FFPROBE)

    /** Eindeutige Anzeigenamen der Wurzeln (gleicher Ordnername: mit `~<id>`). */
    private val wurzelNamen: Map<Long, String> = run {
        val doppelt = wurzeln.groupBy { it.pfad.fileName?.toString().orEmpty() }.filterValues { it.size > 1 }.keys
        wurzeln.associate { w ->
            val name = w.pfad.fileName?.toString().orEmpty()
            w.id to if (name in doppelt || name.isEmpty()) "$name~${w.id}" else name
        }
    }

    suspend fun bericht(token: String): SchattenBericht {
        if (!laufend.tryLock()) throw SchattenBerichtLaeuft()
        try {
            return erstellen(token)
        } finally {
            laufend.unlock()
        }
    }

    private suspend fun erstellen(token: String): SchattenBericht {
        val laeuft = scanner?.laeuft?.value ?: false
        val ordner = abs.bibliotheken(token).filter { it.mediaType == "book" }
            .flatMap { it.folders }.mapNotNull { pfadOderNull(it.fullPath) }
        val items = abs.itemsRoh(token)
        val nativ = withContext(Dispatchers.IO) { wurzeln.flatMap { w -> db.zeilen(w.id).map { w to it } } }

        // ABS nach Pfadschlüssel (lexikalisch und real). Mehrere Items an einem Pfad: mehrdeutig, wie AbsIdIndex.
        val absNach = HashMap<String, MutableSet<AbsItem>>()
        for (item in items) {
            val p = pfadOderNull(item.path) ?: continue
            for (k in schluessel(p)) absNach.getOrPut(k) { LinkedHashSet() } += item
        }
        val mehrdeutig = absNach.values.filter { it.size > 1 }.flatMapTo(HashSet()) { s -> s.map { it.id } }
        val verwendet = HashSet<String>()
        val paare = mutableListOf<Paar>()
        val nurNativ = mutableListOf<Pair<Wurzel, BuchZeile>>()
        val zeilen = mutableListOf<SchattenAbweichung>()
        for ((w, z) in nativ) {
            val kandidaten = schluessel(w.pfad.resolve(z.buch.relPfad)).flatMapTo(LinkedHashSet()) { absNach[it].orEmpty() }
            val item = kandidaten.singleOrNull()?.takeIf { it.id !in verwendet && it.id !in mehrdeutig }
            when {
                item != null -> {
                    verwendet += item.id
                    paare += Paar(w, z, item)
                }
                kandidaten.size > 1 || kandidaten.any { it.id in mehrdeutig } ->
                    zeilen += SchattenAbweichung(nativRel(w, z), "mehrdeutig", "${kandidaten.size} ABS-Items", null)
                else -> nurNativ += w to z
            }
        }
        val nurAbs = items.filter { it.id !in verwendet }

        val sperre = Semaphore(MAX_ITEM_ABRUFE)
        val jePaar = coroutineScope {
            paare.map { p -> async { vergleichen(p, token, sperre) } }.awaitAll()
        }
        zeilen += jePaar.flatten()

        val basen = wurzeln.map { it.pfad to wurzelNamen.getValue(it.id) } + ordnerNamen(ordner)
        val nurAbsEintraege = nurAbs.map {
            SchattenEintrag(absRel(it, basen), it.zuBuch().zuKurz(null).titel, mehrdeutig = it.id in mehrdeutig)
        }
        val nurNativEintraege = nurNativ.map { (w, z) -> SchattenEintrag(nativRel(w, z), z.buch.zuKurz(null).titel) }
        val felder = zeilen.groupBy { it.feld.substringBefore('[') }.mapValues { (_, l) ->
            SchattenZaehler(echt = l.count { it.erwartet == null }, erwartet = l.count { it.erwartet != null })
        }.toSortedMap()
        val gekuerzt = zeilen.size > maxZeilen || nurAbsEintraege.size > maxZeilen || nurNativEintraege.size > maxZeilen
        return SchattenBericht(
            erstellt = uhr(),
            buecherAbs = items.size,
            buecherNativ = nativ.size,
            gleich = jePaar.count { it.isEmpty() },
            // Echte zuerst, damit beim Kürzen keine echte Abweichung hinter erwarteten verschwindet.
            abweichungen = zeilen.sortedBy { it.erwartet != null }.take(maxZeilen),
            // Auch hier echte vor erwarteten, bevor gekürzt wird.
            nurAbs = teilOrdnerMarkieren(nurAbsEintraege, nurNativEintraege, kind = true).sortedBy { it.erwartet != null }.take(maxZeilen),
            nurNativ = teilOrdnerMarkieren(nurNativEintraege, nurAbsEintraege, kind = false).sortedBy { it.erwartet != null }.take(maxZeilen),
            scanLaeuft = laeuft,
            wurzeln = wurzeln.map { w ->
                val eigene = nativ.count { it.first.id == w.id }
                // Nur eine richtige Zuordnung zählt: dieselbe ID wie das ABS-Item am selben Pfad.
                val uebernommen = paare.count { it.wurzel.id == w.id && it.item.id == it.zeile.buch.id }
                SchattenWurzel(wurzelNamen.getValue(w.id), eigene, uebernommen, eigene - uebernommen)
            },
            felder = felder,
            gekuerzt = gekuerzt,
        )
    }

    /** Alle Felder nach Ruling 20 für ein Paar; Spuren und Kapitel nur bei Büchern mit Audio. */
    private suspend fun vergleichen(p: Paar, token: String, sperre: Semaphore): List<SchattenAbweichung> {
        val a = p.item
        val n = p.zeile.buch
        val ak = a.zuBuch().zuKurz(null)
        val nk = n.zuKurz(null)
        val meta = a.media.metadata
        val roh = mutableListOf<Roh>()
        fun feld(name: String, av: String?, nv: String?) {
            val x = av?.takeIf { it.isNotBlank() }
            val y = nv?.takeIf { it.isNotBlank() }
            if (x != y) roh += Roh(name, x, y)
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
            roh += Roh("dauer", ad?.let(::sek), nd?.let(::sek))
        }
        feld("cover", jaNein(a.media.coverPath != null), jaNein(p.zeile.cover != null))
        feld("fehlt", jaNein(a.isMissing), jaNein(n.fehlt))
        feld("ungueltig", jaNein(a.isInvalid), jaNein(n.ungueltig))

        val (spuren, kapitel) = withContext(Dispatchers.IO) { db.spuren(n.id) to db.kapitel(n.id) }
        val dateien by lazy { db.dateien(n.id) }
        val mitAudio = a.media.numAudioFiles > 0 || a.media.numTracks > 0 || spuren.isNotEmpty()
        // Ein Item, das ABS gerade nicht liefert, kostet nur seine Zeile; 401 (Token weg) bricht den Bericht ab.
        val detail: AbsMedia? = if (!mitAudio) null else try {
            sperre.withPermit { abs.itemRoh(token, a.id) }.media
        } catch (e: CancellationException) {
            throw e
        } catch (e: AbsFehler) {
            if (e.status == 401) throw e
            roh += Roh("abruf", "ABS ${e.status}", null)
            null
        } catch (e: Exception) {
            roh += Roh("abruf", e.javaClass.simpleName, null)
            null
        }
        if (detail != null) {
            roh += spurenVergleichen(detail, spuren, withContext(Dispatchers.IO) { dateien })
            roh += kapitelVergleichen(detail, spuren, kapitel)
        }
        if (roh.isEmpty()) return emptyList()
        val alleDateien = withContext(Dispatchers.IO) { dateien }
        val namen = alleDateien.map { it.relPfad.substringAfterLast('/').lowercase() }
        val beigabe = alleDateien.any { it.art == "beigabe" }
        val rel = nativRel(p.wurzel, p.zeile)
        val ordnerName = n.relPfad.substringAfterLast('/').let { if (p.zeile.istDatei) it.substringBeforeLast('.') else it }
        // Tags der ersten Spur, nur wenn eine Sprecher-Abweichung noch durch die Tag-Rangfolge erklärt werden könnte.
        // ffprobe-Fehler: keine Tags, also nie erwartet.
        val ersteSpurTags: Map<String, String>? =
            if (audio == null || n.format != BuchFormat.HOERBUCH || beigabe || "reader.txt" in namen ||
                roh.none { it.feld == "sprecher" } || spuren.isEmpty()
            ) {
                null
            } else {
                val buchPfad = p.wurzel.pfad.resolve(n.relPfad)
                val pfad = if (p.zeile.istDatei) buchPfad else buchPfad.resolve(spuren.first().datei)
                ffprobeSperre.withPermit {
                    withContext(Dispatchers.IO) {
                        try {
                            audio.proben(pfad).tags
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        }
                    }
                }
            }
        return roh.map { r ->
            val grund = r.erwartet ?: when {
                r.feld == "cover" && r.abs == "nein" && n.format == BuchFormat.PDF -> Erwartet.PDF_COVER
                r.feld == "titel" -> Erwartet.ORDNERNAME.takeIf { titelNachOrdnername(ordnerName, r.abs, r.nativ) }
                r.feld == "reihe" && reiheNachOrdnername(ordnerName, r.abs, r.nativ) -> Erwartet.ORDNERNAME
                r.feld !in RANGFOLGE_FELDER -> null
                r.feld == "sprecher" && "reader.txt" in namen -> Erwartet.READER_TXT
                beigabe -> Erwartet.BEIGABE
                r.feld == "sprecher" && ersteSpurTags != null && sprecherAusNarratorErklaert(ersteSpurTags, r.abs, r.nativ) ->
                    Erwartet.TAG_VORRANG
                else -> null
            }
            SchattenAbweichung(rel, r.feld, r.abs, r.nativ, grund)
        }
    }

    /** Eine Zeile vor der Einordnung; [erwartet] nur, wenn der Vergleich selbst den Grund schon kennt. */
    private data class Roh(val feld: String, val abs: String?, val nativ: String?, val erwartet: String? = null)

    /**
     * Spuren je Datei: Schlüssel ist die ino (ABS `contentUrl`). Fehlt eine native ino, der Pfad im Item-Ordner
     * (ABS `metadata.relPath`), damit «CD1/01.mp3» und «CD2/01.mp3» verschieden bleiben; nur wenn ABS den nicht
     * liefert, der Dateiname (ABS-`title`). Verglichen werden Anzahl, Reihenfolge und Dauer der gemeinsamen Spuren.
     */
    private fun spurenVergleichen(detail: AbsMedia, spuren: List<SpurZeile>, dateien: List<DateiZeile>): List<Roh> {
        val aus = mutableListOf<Roh>()
        val nachPfad = dateien.associateBy { it.relPfad }
        val nachIno = spuren.all { nachPfad[it.datei]?.ino != null }
        val aRel = detail.tracks.map { t -> t.metadata?.relPath?.trimStart('/')?.takeIf { it.isNotBlank() } }
        val nachRelPfad = !nachIno && aRel.all { it != null }
        val nSchl = spuren.map { s ->
            when {
                nachIno -> nachPfad.getValue(s.datei).ino.toString()
                nachRelPfad -> s.datei
                else -> s.datei.substringAfterLast('/')
            }
        }
        val aSchl = detail.tracks.mapIndexed { i, t ->
            when {
                nachIno -> t.contentUrl.substringBefore('?').substringAfterLast('/')
                nachRelPfad -> aRel[i]!!
                else -> t.title.substringAfterLast('/')
            }
        }
        val nameVon = spuren.indices.associate { nSchl[it] to spuren[it].datei }
        fun namen(l: List<String>) = l.joinToString(", ") { k -> nameVon[k] ?: if (nachIno) "ino $k" else k }
        if (aSchl.size != nSchl.size) {
            val dup = aSchl.size < nSchl.size && nSchl.containsAll(aSchl)
            aus += Roh("spuren", aSchl.size.toString(), nSchl.size.toString(), Erwartet.DUPLIKATE.takeIf { dup })
        }
        // Reihenfolge der gemeinsamen Spuren.
        val gemeinsam = aSchl.toSet() intersect nSchl.toSet()
        val aFolge = aSchl.filter { it in gemeinsam }.distinct()
        val nFolge = nSchl.filter { it in gemeinsam }.distinct()
        if (aFolge != nFolge) {
            // Erwartet nur, wenn sich allein die Ordner-Reihenfolge unterscheidet (CD 2 vor CD 1), nie innerhalb eines Ordners.
            val ordnerVon = { k: String -> nameVon[k]?.substringBeforeLast('/', "") ?: "" }
            val nurOrdner = nFolge.map(ordnerVon).distinct().size > 1 &&
                nFolge.groupBy(ordnerVon) == aFolge.groupBy(ordnerVon) &&
                aFolge.map(ordnerVon).zipWithNext().count { (x, y) -> x != y } == nFolge.map(ordnerVon).distinct().size - 1
            // Ohne ino (Dateisystem ohne Inode) wird nach Dateiname verglichen; das steht in der Zeile.
            val hinweis = when {
                nachIno -> ""
                nachRelPfad -> " (ino fehlt, nach Pfad im Ordner)"
                else -> " (ino fehlt, nach Dateiname)"
            }
            aus += Roh("spurfolge", namen(aSchl), namen(nSchl) + hinweis, Erwartet.DISC.takeIf { nurOrdner })
        }
        // Dauer je gemeinsamer Spur, mit dem nativen Index.
        val aDauer = detail.tracks.indices.associate { aSchl[it] to detail.tracks[it].duration }
        spuren.forEachIndexed { i, s ->
            val d = aDauer[nSchl[i]] ?: return@forEachIndexed
            if (abs(d - s.dauer) > TOLERANZ_S) aus += Roh("spurdauer[$i]", sek(d), sek(s.dauer))
        }
        return aus
    }

    /**
     * Kapitel, wie die Clients sie sehen (eigene Kapitel, sonst eines je Spur). Gleiche Anzahl: Start je Index.
     * Sonst eine Zeile `kapitel` (bei mehreren Dateien erwartet) und je ABS-Start ohne nativen Start in der Nähe
     * eine echte Zeile `kapitelstart[i]`.
     */
    private fun kapitelVergleichen(detail: AbsMedia, spuren: List<SpurZeile>, kapitel: List<KapitelZeile>): List<Roh> {
        val aus = mutableListOf<Roh>()
        val aStarts = if (detail.chapters.isNotEmpty()) detail.chapters.map { it.start } else detail.tracks.map { it.startOffset }
        val nStarts = if (kapitel.isNotEmpty()) kapitel.map { it.start } else spuren.map { it.start }
        if (aStarts.size == nStarts.size) {
            aStarts.indices.forEach { i ->
                if (abs(aStarts[i] - nStarts[i]) > TOLERANZ_S) aus += Roh("kapitelstart[$i]", sek(aStarts[i]), sek(nStarts[i]))
            }
        } else {
            aus += Roh("kapitel", aStarts.size.toString(), nStarts.size.toString(), Erwartet.KAPITEL_JE_DATEI.takeIf { spuren.size > 1 })
            aStarts.forEachIndexed { i, s ->
                if (nStarts.none { abs(it - s) <= TOLERANZ_S }) aus += Roh("kapitelstart[$i]", sek(s), null)
            }
        }
        return aus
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

    private fun nativRel(w: Wurzel, z: BuchZeile): String = "${wurzelNamen.getValue(w.id)}/${z.buch.relPfad}"

    /** ABS-Ordner, die keine Wurzel sind, mit eindeutigen Namen (nicht gleich einem Wurzelnamen). */
    private fun ordnerNamen(ordner: List<Path>): List<Pair<Path, String>> {
        val belegt = wurzelNamen.values.toMutableSet()
        return ordner.filter { o -> wurzeln.none { it.pfad == o } }.distinct().mapIndexed { i, o ->
            val name = o.fileName?.toString().orEmpty()
            val eindeutig = if (name.isEmpty() || name in belegt) "$name~abs${i + 1}" else name
            belegt += eindeutig
            o to eindeutig
        }
    }

    /** Relativ zu einer Wurzel, sonst zu einem ABS-Ordner, sonst ABS-`relPath`; nie absolut. */
    private fun absRel(item: AbsItem, basen: List<Pair<Path, String>>): String {
        val p = pfadOderNull(item.path)
        if (p != null) {
            for ((basis, name) in basen) {
                if (p.startsWith(basis) && p != basis) return "$name/${basis.relativize(p)}"
            }
        }
        return item.relPath.trimStart('/').ifEmpty { "(ohne Pfad)" }
    }
}

/**
 * ABS behält den ganzen Ordnernamen, Liber nimmt Jahr bzw. «Reihe NN - » heraus: nur genau diese Formen, und nur,
 * wenn der ABS-Titel der tatsächliche [ordnerName] ist und der native Titel dessen Rest. Ein ABS-Titel, der bloss
 * wie «2019 - Titel» aussieht, während der Ordner anders heisst, bleibt eine echte Abweichung.
 */
private fun titelNachOrdnername(ordnerName: String, av: String?, nv: String?): Boolean {
    if (av == null || nv == null) return false
    if (av != ordnerName && av != anzeigeTitel(ordnerName)) return false
    fun rest(r: String) = r == nv || anzeigeTitel(r) == nv
    JAHR_STRICH.matchEntire(ordnerName)?.let { if (rest(it.groupValues[2])) return true }
    JAHR_KLAMMER.matchEntire(ordnerName)?.let { if (rest(it.groupValues[2])) return true }
    LIBER_MUSTER.matchEntire(ordnerName)?.let { if (rest(it.groupValues[3])) return true }
    return false
}

/** Nur nativ eine Reihe, und zwar genau die aus «Reihe NN - Titel» im Ordnernamen. */
private fun reiheNachOrdnername(ordnerName: String, av: String?, nv: String?): Boolean {
    if (av != null || nv == null) return false
    val m = LIBER_MUSTER.matchEntire(ordnerName) ?: return false
    val folge = runCatching { BigDecimal(m.groupValues[2].replace(',', '.')).stripTrailingZeros().toPlainString() }
        .getOrDefault(m.groupValues[2])
    return nv == "${m.groupValues[1]} #$folge"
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
