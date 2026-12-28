package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.scan.DateiArt
import app.liber.server.bibliothek.scan.GefundeneDatei
import app.liber.server.bibliothek.scan.Kandidat
import app.liber.server.bild.istRasterbild
import app.liber.shared.BuchFormat
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

private val log = LoggerFactory.getLogger("app.liber.server.bibliothek.lesen.Extraktion")

/** Höchstgrösse eines Covers aus dem Item-Ordner (Ruling 16). */
internal const val MAX_ORDNERBILD_BYTES = 10 * 1024 * 1024

/** Titel, wenn weder Dateien noch Pfad einen brauchbaren hergeben. */
internal const val UNBENANNT = "Unbenannt"

/** Höchstgrösse eines eingebetteten Covers, das weitergegeben wird (Ruling 16). */
internal const val MAX_COVER_BYTES = 10 * 1024 * 1024

/**
 * Was die Extraktion aus einem Kandidaten holt. [meta] ist zusammengeführt und bereinigt
 * ([zusammenfuehren]), mit Titel. [primaer] ist der `relPfad` der primären E-Book-Datei (null bei
 * einem reinen Hörbuch). [hoerbuch] gibt es, sobald mindestens eine Audiodatei lesbar war, auch
 * neben einem E-Book (Ruling 7). [cover] sind rohe Bildbytes (JPEG, PNG, GIF oder WebP).
 * [erneut]: ein Leser scheiterte nur vorübergehend (PDF- oder ffprobe-Zeitlimit); ein späterer Lauf liest neu.
 */
data class Extrakt(
    val meta: Metadaten,
    val format: BuchFormat,
    val dauer: Double?,
    val hoerbuch: Hoerbuchaufbau?,
    val cover: ByteArray?,
    val ungueltig: Boolean,
    val primaer: String?,
    val erneut: Boolean = false,
) {
    override fun equals(other: Any?): Boolean =
        other is Extrakt && meta == other.meta && format == other.format && dauer == other.dauer &&
            hoerbuch == other.hoerbuch && ungueltig == other.ungueltig && primaer == other.primaer &&
            erneut == other.erneut && (cover?.contentEquals(other.cover) ?: (other.cover == null))

    override fun hashCode(): Int {
        var h = meta.hashCode()
        h = 31 * h + format.hashCode()
        h = 31 * h + (dauer?.hashCode() ?: 0)
        h = 31 * h + (hoerbuch?.hashCode() ?: 0)
        h = 31 * h + (cover?.contentHashCode() ?: 0)
        h = 31 * h + ungueltig.hashCode()
        h = 31 * h + erneut.hashCode()
        return 31 * h + (primaer?.hashCode() ?: 0)
    }
}

/**
 * Liest einen Kandidaten aus. Die Leser sind Funktionen, damit Tests zählen und ersetzen können;
 * `audio == null` heisst «kein ffprobe» und macht ein Hörbuch ungültig.
 *
 * [LeserAusgelastet] geht unverändert an den Aufrufer (der Scanner versucht es später, E10);
 * jeder andere Fehler eines Lesers macht das Buch ungültig (Ruling 14).
 */
class Extraktion(
    val epub: (Path) -> Gelesen = EpubLeser::lesen,
    val pdf: (Path) -> Gelesen = PdfLeser()::lesen,
    val comic: (Path) -> Gelesen = ComicLeser::lesen,
    val audio: AudioLeser? = AudioLeser(),
) {

    fun extrahieren(k: Kandidat): Extrakt {
        val ebooks = k.dateien.filter { it.art == DateiArt.EBOOK }
        val audios = k.dateien.filter { it.art == DateiArt.AUDIO }
        val primaer = primaereDatei(ebooks)
        val format = when {
            primaer != null -> BuchFormat.ausEndung(endung(primaer.relPfad))
            audios.isNotEmpty() -> BuchFormat.HOERBUCH
            else -> BuchFormat.ANDERES
        }
        var ungueltig = false
        var erneut = false

        // Eingebettet: das primäre E-Book.
        var ebook: Gelesen? = null
        if (primaer != null) {
            val leser = leserFuer(primaer.relPfad)
            if (leser != null) {
                ebook = lesenOderNull(primaer.pfad, { erneut = true }) { leser(primaer.pfad) }
                if (ebook == null) ungueltig = true
            }
        }

        // Audio: alle lesbaren Spuren; ohne ffprobe oder ohne lesbare Spur ist ein Hörbuch ungültig.
        var hoerbuch: Hoerbuchaufbau? = null
        var bildSpur: Path? = null
        if (audios.isNotEmpty()) {
            val leser = audio
            if (leser == null) {
                if (format == BuchFormat.HOERBUCH) ungueltig = true
            } else {
                val geprobt = audios.mapNotNull { d -> lesenOderNull(d.pfad, { erneut = true }) { leser.proben(d.pfad) }?.let { d to it } }
                if (geprobt.isEmpty()) {
                    if (format == BuchFormat.HOERBUCH) ungueltig = true
                } else {
                    hoerbuch = bereinigt(hoerbuchBauen(geprobt))
                    val nachPfad = geprobt.associate { it.first.relPfad to it }
                    bildSpur = hoerbuch.spuren.firstNotNullOfOrNull { s -> nachPfad[s.datei]?.takeIf { it.second.hatBild }?.first?.pfad }
                }
            }
        }

        // Rangfolge (Ruling 10): eingebettet > Beigaben > Ordnername.
        val quellen = buildList {
            ebook?.let { add(it.meta) }
            hoerbuch?.let { add(it.meta) }
            addAll(beigabenLesen(k.dateien))
            add(ausOrdnername(k.relPfad, k.istDatei))
        }
        var meta = zusammenfuehren(quellen)
        if (meta.titel == null) {
            // Ersatz: der letzte Pfadteil, bereinigt (E8); bleibt davon nichts, «Unbenannt».
            meta = meta.copy(titel = feld(k.relPfad.substringAfterLast('/'), MAX_TITEL) ?: UNBENANNT)
        }

        // Cover (Ruling 16): Ordnerbild vor eingebettetem; das Audio-Bild nur, wenn sonst keins da ist.
        val cover = ordnerbild(k.dateien)
            ?: ebook?.cover?.takeIf(::coverOk)
            ?: bildSpur?.let { p -> audio?.let { a -> lesenOderNull(p) { a.bild(p) } } }?.takeIf(::coverOk)

        return Extrakt(
            meta = meta,
            format = format,
            dauer = hoerbuch?.dauer,
            hoerbuch = hoerbuch,
            cover = cover,
            ungueltig = ungueltig,
            primaer = primaer?.relPfad,
            erneut = erneut,
        )
    }

    private fun leserFuer(relPfad: String): ((Path) -> Gelesen)? = when (endung(relPfad)) {
        "epub" -> epub
        "pdf" -> pdf
        "cbz", "cbr" -> comic
        else -> null
    }

    /**
     * Führt einen Leser aus; [LeserAusgelastet] geht weiter, jeder andere Fehler gibt null. Ein vorübergehender
     * Fehler ([UngueltigeDatei.voruebergehend]) ruft zusätzlich [voruebergehend].
     */
    private fun <T> lesenOderNull(pfad: Path, voruebergehend: () -> Unit = {}, lesen: () -> T): T? = try {
        lesen()
    } catch (e: LeserAusgelastet) {
        throw e
    } catch (e: UngueltigeDatei) {
        if (e.voruebergehend) voruebergehend()
        log.info("Ungültige Datei {}{}: {}", pfad, if (e.voruebergehend) " (vorübergehend, nächster Lauf liest neu)" else "", e.meldung)
        null
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw e
    } catch (e: Exception) {
        log.warn("Lesen fehlgeschlagen {}: {}", pfad, e.toString())
        null
    }
}

/** Rang der E-Book-Endungen (Ruling 7); kleiner ist besser. */
private val EBOOK_RANG = listOf("epub", "pdf", "cbz", "cbr", "mobi", "azw3", "fb2")

private fun endung(relPfad: String): String = relPfad.substringAfterLast('/').substringAfterLast('.', "").lowercase()

/** Primäres E-Book nach Rang; bei Gleichstand das erste in natürlicher Sortierung ([ebooks] sind sortiert). */
private fun primaereDatei(ebooks: List<GefundeneDatei>): GefundeneDatei? =
    ebooks.withIndex().minWithOrNull(
        compareBy<IndexedValue<GefundeneDatei>> { EBOOK_RANG.indexOf(endung(it.value.relPfad)).let { r -> if (r < 0) Int.MAX_VALUE else r } }
            .thenBy { it.index },
    )?.value

/**
 * Ein Bild im Item-Ordner (nicht in Unterordnern): `cover.*` vor `folder.*` vor den übrigen, je in
 * natürlicher Sortierung. Nur echte Rasterbilder bis [MAX_ORDNERBILD_BYTES]; sonst das nächste.
 */
private fun ordnerbild(dateien: List<GefundeneDatei>): ByteArray? {
    val bilder = dateien.filter { it.art == DateiArt.BILD && '/' !in it.relPfad }
    fun rang(d: GefundeneDatei) = when (d.relPfad.substringBeforeLast('.').lowercase()) {
        "cover" -> 0
        "folder" -> 1
        else -> 2
    }
    for (d in bilder.sortedBy(::rang)) {
        if (d.groesse > MAX_ORDNERBILD_BYTES) continue
        val bytes = try {
            Files.newInputStream(d.pfad, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(MAX_ORDNERBILD_BYTES + 1) }
        } catch (e: IOException) {
            continue
        }
        if (coverOk(bytes)) return bytes
    }
    return null
}

private fun coverOk(b: ByteArray): Boolean = b.size in 1..MAX_COVER_BYTES && istRasterbild(b)

/** E8 für Audio-Tags: Metadaten und Kapiteltitel aus den Dateien werden wie andere Felder bereinigt. */
private fun bereinigt(h: Hoerbuchaufbau): Hoerbuchaufbau = h.copy(
    meta = bereinigen(h.meta),
    kapitel = h.kapitel.map { it.copy(titel = kapitelTitel(it.titel, "Kapitel ${it.idx + 1}")) },
)
