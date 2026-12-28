package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.Reihe
import app.liber.server.bild.istRasterbild
import app.liber.server.comic.ArchivZeitlimit
import app.liber.server.comic.ComicArchiv
import app.liber.server.comic.UngueltigesArchiv
import app.liber.server.comic.oeffneArchiv
import app.liber.server.comic.seitenSortieren
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.file.Path

/**
 * Liest Metadaten (aus `ComicInfo.xml`) und Cover aus CBZ- und CBR-Archiven.
 * Das Format erkennt [oeffneArchiv] an den Magic Bytes, nicht an der Endung; RAR läuft über `unrar`.
 *
 * Sicherheit: Jeder Eintrag wird nur bis zu einer festen Grösse entpackt, und ein Aufruf
 * entpackt insgesamt höchstens [Grenzen.gesamtBytes] (E5). jsoups XML-Parser lädt keine
 * externen Entitäten. Cover werden nur mit JPEG-, PNG-, GIF- oder WebP-Signatur angenommen.
 */
object ComicLeser {
    /** Höchstgrösse der entpackten `ComicInfo.xml`; grössere werden ignoriert. */
    const val MAX_XML_BYTES = 4 * 1024 * 1024

    /** Höchstgrösse einer entpackten Coverseite; grössere werden übersprungen. */
    const val MAX_BILD_BYTES = 20 * 1024 * 1024

    /** Höchstens so viele Bytes entpackt ein Aufruf von [lesen] insgesamt. */
    const val MAX_GESAMT_BYTES = 64L * 1024 * 1024

    /** Mehr Einträge hat kein echter Comic; mehr → [UngueltigeDatei]. */
    const val MAX_EINTRAEGE = 10_000

    /** Grenzen eines Lesevorgangs; `internal`, damit Tests sie verkleinern können. */
    internal data class Grenzen(
        val gesamtBytes: Long = MAX_GESAMT_BYTES,
        val eintraege: Int = MAX_EINTRAEGE,
    )

    fun lesen(pfad: Path): Gelesen = lesen(pfad, Grenzen())

    /** [oeffnen] ist austauschbar, damit Tests ein `RarArchiv` mit falschem unrar einsetzen können. */
    internal fun lesen(
        pfad: Path,
        grenzen: Grenzen,
        oeffnen: (Path) -> ComicArchiv = ::oeffneArchiv,
    ): Gelesen {
        val (archiv, namen) = try {
            val a = oeffnen(pfad)
            a to a.eintraege()
        } catch (e: UngueltigesArchiv) {
            throw UngueltigeDatei("Comic-Archiv nicht lesbar: ${e.message}", e)
        } catch (e: IOException) {
            throw UngueltigeDatei("Comic-Archiv nicht lesbar: ${e.message}", e)
        }
        if (namen.size > grenzen.eintraege) throw UngueltigeDatei("mehr als ${grenzen.eintraege} Einträge im Archiv")
        val seiten = seitenSortieren(namen)
        if (seiten.isEmpty()) throw UngueltigeDatei("Archiv ohne Bilder: ${pfad.fileName}")

        val lesung = Lesung(archiv, grenzen.gesamtBytes)
        val info = comicInfoName(namen)?.let { lesung.lesen(it, MAX_XML_BYTES) }?.let(::infoParsen)
        return Gelesen(info?.meta ?: Metadaten(), cover(lesung, seiten, info?.frontCover))
    }

    /** Entpackt mit Gesamtbudget; ist es aufgebraucht, liefert jeder weitere Versuch null. */
    private class Lesung(val archiv: ComicArchiv, val budget: Long) {
        var verbraucht = 0L
            private set

        /**
         * Höchstens [grenze] Bytes und nie mehr als das Restbudget; sonst null. Lesefehler → null,
         * aber ein Zeitablauf von unrar macht die ganze Datei ungültig.
         */
        fun lesen(eintrag: String, grenze: Int): ByteArray? {
            val rest = budget - verbraucht
            if (rest <= 0) return null
            val bytes = try {
                archiv.lesenBegrenzt(eintrag, minOf(grenze.toLong(), rest).toInt())
            } catch (e: ArchivZeitlimit) {
                throw UngueltigeDatei("Comic-Archiv: ${e.message}", e)
            } catch (e: UngueltigesArchiv) {
                null
            } catch (e: IOException) {
                null
            }
            // Ohne Ergebnis (zu gross oder Lesefehler) zählt die volle Grenze als verbraucht.
            verbraucht += bytes?.size?.toLong() ?: minOf(grenze.toLong(), rest)
            return bytes
        }
    }

    /** `ComicInfo.xml` ohne Gross/Klein, auch in Unterordnern; ohne `__MACOSX`; der flachste gewinnt. */
    private fun comicInfoName(namen: List<String>): String? =
        namen.filter { n ->
            val teile = n.replace('\\', '/').split('/')
            teile.last().equals("comicinfo.xml", ignoreCase = true) && teile.none { it == "__MACOSX" }
        }.minByOrNull { it.count { c -> c == '/' || c == '\\' } }

    private class Info(val meta: Metadaten, val frontCover: Int?)

    /** Kaputtes XML liefert, was jsoup daraus macht; nie eine Ausnahme. */
    private fun infoParsen(bytes: ByteArray): Info {
        val doc = Jsoup.parse(ByteArrayInputStream(bytes), null, "", Parser.xmlParser())
        val wurzel = doc.allElements.firstOrNull { it.tagName().equals("ComicInfo", ignoreCase = true) } ?: doc
        fun feld(name: String): String? =
            wurzel.children().firstOrNull { it.tagName().equals(name, ignoreCase = true) }
                ?.text()?.trim()?.takeIf { it.isNotEmpty() }
        fun liste(name: String): List<String> =
            feld(name)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct().orEmpty()

        // ComicInfo schreibt -1 für «unbekannt» in Volume und Year.
        val folge = feld("Number") ?: feld("Volume")?.takeIf { it != "-1" }
        val reihen = feld("Series")?.let { listOf(Reihe(it, folge)) }.orEmpty()
        val meta = Metadaten(
            titel = feld("Title"),
            autoren = liste("Writer"),
            reihen = reihen,
            beschreibungHtml = feld("Summary"),
            jahr = feld("Year")?.takeIf { Regex("\\d{4}").matches(it) },
            sprache = feld("LanguageISO"),
            genres = liste("Genre"),
        )
        return Info(meta, frontCover(wurzel))
    }

    /** `Pages/Page[@Type~="FrontCover"]@Image` als Zahl; `Type` ist im Schema eine Liste. */
    private fun frontCover(wurzel: Element): Int? =
        wurzel.allElements.firstOrNull { e ->
            e.tagName().equals("Page", ignoreCase = true) &&
                e.attributes().any { a ->
                    a.key.equals("Type", ignoreCase = true) &&
                        a.value.split(Regex("\\s+")).any { it.equals("FrontCover", ignoreCase = true) }
                }
        }?.attributes()?.firstOrNull { it.key.equals("Image", ignoreCase = true) }?.value?.trim()?.toIntOrNull()

    /** Erst die FrontCover-Seite (Index in der sortierten Liste), sonst die erste Seite. */
    private fun cover(lesung: Lesung, seiten: List<String>, frontCover: Int?): ByteArray? =
        listOfNotNull(frontCover?.let { seiten.getOrNull(it) }, seiten.first())
            .distinct()
            .firstNotNullOfOrNull { lesung.lesen(it, MAX_BILD_BYTES)?.takeIf(::istRasterbild) }
}
