package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.Reihe
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.net.URLDecoder
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Liest Metadaten und Cover aus EPUB-Dateien und OPF-Texten.
 *
 * Sicherheit: jsoups XML-Parser lädt keine externen Entitäten und expandiert keine
 * selbst deklarierten (XXE, «billion laughs»), unbekannte Entitäten bleiben als Text stehen.
 * Gegen ZIP-Bomben liest der Leser jeden Eintrag nur bis zu einer festen Grösse,
 * unabhängig von der Grösse, die das ZIP behauptet.
 */
object EpubLeser {
    /** Höchstgrösse entpackter XML-Einträge (container.xml, OPF, Umschlagseite). */
    const val MAX_XML_BYTES = 4 * 1024 * 1024

    /** Höchstgrösse eines entpackten Coverbilds; grössere werden übersprungen. */
    const val MAX_BILD_BYTES = 20 * 1024 * 1024

    /** Höchstens so viele Bytes entpackt ein Aufruf von [lesen] insgesamt. */
    const val MAX_GESAMT_BYTES = 64 * 1024 * 1024

    /** Höchstens so viele Cover-Kandidaten (Bilder oder Umschlagseiten) werden geöffnet. */
    const val MAX_COVER_KANDIDATEN = 8

    /** Mehr Einträge hat kein echtes EPUB; mehr → [UngueltigeDatei]. */
    const val MAX_EINTRAEGE = 10_000

    private val bildEndungen = setOf("png", "jpg", "jpeg", "gif", "webp")

    /**
     * Zustand eines Lesevorgangs: Namensverzeichnis (einmal gebaut), Bytebudget, Kandidatenzähler.
     * `internal`, damit Tests die Grenzen nachweisen können.
     */
    internal class Lesung(val zip: ZipFile) {
        private val klein: Map<String, ZipEntry>
        var verbraucht = 0L
            private set
        var erschoepft = false
            private set
        var kandidaten = 0

        init {
            if (zip.size() > MAX_EINTRAEGE) throw UngueltigeDatei("mehr als $MAX_EINTRAEGE ZIP-Einträge")
            val m = HashMap<String, ZipEntry>(zip.size() * 2)
            for (e in zip.entries()) if (!e.isDirectory) m.putIfAbsent(e.name.lowercase(), e)
            klein = m
        }

        fun eintrag(pfad: String): ZipEntry? =
            zip.getEntry(pfad)?.takeIf { !it.isDirectory } ?: klein[pfad.lowercase()]

        /**
         * Liest höchstens [grenze] Bytes und nie mehr als das Restbudget. Zu gross → null;
         * Budget aufgebraucht → null und [erschoepft]. Die Grössenangabe im ZIP zählt nicht.
         */
        fun begrenztLesen(eintrag: ZipEntry, grenze: Int): ByteArray? {
            val rest = MAX_GESAMT_BYTES - verbraucht
            if (rest <= 0) {
                erschoepft = true
                return null
            }
            val bytes = zip.getInputStream(eintrag).use { it.readNBytes(minOf(grenze.toLong(), rest).toInt() + 1) }
            verbraucht += bytes.size
            if (bytes.size > rest) {
                erschoepft = true
                return null
            }
            return if (bytes.size > grenze) null else bytes
        }
    }

    fun lesen(pfad: Path): Gelesen = lesenMitLesung(pfad).first

    /** Wie [lesen], liefert zusätzlich den Zustand des Lesevorgangs (für Tests). */
    internal fun lesenMitLesung(pfad: Path): Pair<Gelesen, Lesung> {
        val zip = try {
            ZipFile(pfad.toFile())
        } catch (e: ZipException) {
            throw UngueltigeDatei("kein gültiges ZIP: ${e.message}", e)
        }
        return zip.use { z ->
            val lesung = Lesung(z)
            val meta = try {
                metaLesen(lesung)
            } catch (e: ZipException) {
                throw UngueltigeDatei("ZIP-Eintrag beschädigt: ${e.message}", e)
            } catch (e: EOFException) {
                throw UngueltigeDatei("ZIP-Eintrag abgeschnitten", e)
            }
            Gelesen(meta.first, cover(lesung, meta.second, meta.third)) to lesung
        }
    }

    /** Metadaten, OPF-Dokument und OPF-Ordner. Fehler hier machen die Datei ungültig. */
    private fun metaLesen(lesung: Lesung): Triple<Metadaten, Document, String> {
        val container = xmlEintrag(lesung, "META-INF/container.xml")
            ?: throw UngueltigeDatei("META-INF/container.xml fehlt")
        val opfPfad = container.allElements.firstOrNull { it.lokalName() == "rootfile" && it.attrLokal("full-path") != null }
            ?.attrLokal("full-path")
            ?.let { normalisieren("", it) }
            ?: throw UngueltigeDatei("container.xml nennt kein OPF")
        val opf = xmlEintrag(lesung, opfPfad) ?: throw UngueltigeDatei("OPF fehlt: $opfPfad")
        if (opf.allElements.none { it.lokalName() == "package" || it.lokalName() == "metadata" }) {
            throw UngueltigeDatei("OPF ohne package/metadata: $opfPfad")
        }
        return Triple(opfLesen(opf), opf, opfPfad.substringBeforeLast('/', ""))
    }

    /** Liest ein OPF (aus einem EPUB oder als Beigabe-Datei neben einem Buch). */
    fun opfLesen(xml: String): Metadaten {
        if (xml.length > MAX_XML_BYTES) throw UngueltigeDatei("OPF zu gross")
        return opfLesen(Jsoup.parse(xml, "", Parser.xmlParser()))
    }

    private fun opfLesen(doc: Document): Metadaten {
        doc.outputSettings().prettyPrint(false)
        val wurzel = doc.allElements.firstOrNull { it.lokalName() == "metadata" } ?: doc
        // Dublin-Core-Felder nach lokalem Namen, egal welches Präfix (dc:, ohne, anderes).
        val dc = { name: String -> wurzel.allElements.filter { it.lokalName() == name } }
        val metas = wurzel.allElements.filter { it.lokalName() == "meta" }

        // EPUB3-Verfeinerungen: id -> (property -> Wert)
        val verfeinert = HashMap<String, MutableMap<String, String>>()
        for (m in metas) {
            val ziel = m.attrLokal("refines")?.removePrefix("#") ?: continue
            val eigenschaft = m.attrLokal("property")?.lowercase() ?: continue
            verfeinert.getOrPut(ziel) { mutableMapOf() }.putIfAbsent(eigenschaft, m.text().trim())
        }
        fun verf(e: Element, eigenschaft: String): String? = e.id().takeIf { it.isNotEmpty() }?.let { verfeinert[it]?.get(eigenschaft) }

        // Titel: EPUB3 title-type main/subtitle, sonst der erste dc:title.
        val titelElemente = dc("title").filter { it.text().isNotBlank() }
        val haupt = titelElemente.firstOrNull { verf(it, "title-type") == "main" } ?: titelElemente.firstOrNull { verf(it, "title-type") != "subtitle" }
        val unter = titelElemente.firstOrNull { verf(it, "title-type") == "subtitle" }

        val autoren = mutableListOf<String>()
        val sprecher = mutableListOf<String>()
        for (c in dc("creator")) {
            val name = c.text().trim().takeIf { it.isNotEmpty() } ?: continue
            when ((c.attrLokal("role") ?: verf(c, "role"))?.trim()?.lowercase()) {
                null, "", "aut" -> autoren += name
                "nrt" -> sprecher += name
            }
        }

        var isbn: String? = null
        var asin: String? = null
        for (i in dc("identifier")) {
            val wert = i.text().trim()
            val schema = i.attrLokal("scheme")?.trim()?.lowercase()
            when {
                schema == "isbn" -> isbn = isbn ?: isbnBereinigen(wert.replace(Regex("(?i)^urn:isbn:"), ""))
                wert.startsWith("urn:isbn:", ignoreCase = true) -> isbn = isbn ?: isbnBereinigen(wert.substring(9))
                schema == "asin" -> asin = asin ?: wert.takeIf { it.isNotEmpty() }
                wert.startsWith("urn:asin:", ignoreCase = true) -> asin = asin ?: wert.substring(9).trim().takeIf { it.isNotEmpty() }
            }
        }

        return Metadaten(
            titel = haupt?.text()?.trim(),
            untertitel = unter?.text()?.trim(),
            autoren = autoren.distinct(),
            sprecher = sprecher.distinct(),
            reihen = epub3Reihen(metas, verfeinert).ifEmpty { calibreReihe(metas) },
            beschreibungHtml = dc("description").firstOrNull()?.let(::beschreibung),
            isbn = isbn,
            asin = asin,
            sprache = erster(dc("language")),
            verlag = erster(dc("publisher")),
            jahr = dc("date").firstNotNullOfOrNull { Regex("\\d{4}").find(it.text())?.value },
            genres = dc("subject").map { it.text().trim() }.filter { it.isNotEmpty() }.distinct(),
        )
    }

    private fun erster(elemente: List<Element>): String? =
        elemente.firstNotNullOfOrNull { it.text().trim().takeIf { t -> t.isNotEmpty() } }

    /**
     * Enthält das Element echtes Markup, gilt es als HTML. Sonst ist es Text, den der
     * XML-Parser schon einmal entschlüsselt hat (Calibre schreibt `&lt;p&gt;`); ein zweites
     * Mal wird nicht entschlüsselt.
     */
    private fun beschreibung(e: Element): String? {
        val html = if (e.children().isNotEmpty()) e.html() else e.wholeText()
        return html.trim().takeIf { it.isNotEmpty() }
    }

    private fun epub3Reihen(metas: List<Element>, verfeinert: Map<String, Map<String, String>>): List<Reihe> =
        metas.filter { it.attrLokal("property")?.lowercase() == "belongs-to-collection" }.mapNotNull { m ->
            val name = m.text().trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val v = m.id().takeIf { it.isNotEmpty() }?.let { verfeinert[it] }.orEmpty()
            val typ = v["collection-type"]?.lowercase()
            if (typ != null && typ != "series") return@mapNotNull null
            Reihe(name, folge(v["group-position"]))
        }

    private fun calibreReihe(metas: List<Element>): List<Reihe> {
        fun inhalt(name: String) = metas.firstOrNull { it.attrLokal("name") == name }?.attrLokal("content")?.trim()
        val name = inhalt("calibre:series")?.takeIf { it.isNotEmpty() } ?: return emptyList()
        return listOf(Reihe(name, folge(inhalt("calibre:series_index"))))
    }

    /** «2.0» → «2», «1.5» bleibt, leer → null. */
    private fun folge(roh: String?): String? {
        val t = roh?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return Regex("^(\\d+)\\.0+$").matchEntire(t)?.groupValues?.get(1) ?: t
    }

    /** Nur Ziffern und X, Länge 10 oder 13; sonst null. */
    private fun isbnBereinigen(roh: String): String? {
        val s = roh.uppercase().filter { it.isDigit() || it == 'X' }
        return s.takeIf { it.length == 10 || it.length == 13 }
    }

    // --- Cover ---

    /** Ein möglicher Fundort: ein Bild oder eine (X)HTML-Seite, deren erstes Bild gemeint ist. */
    private data class Kandidat(val pfad: String, val seite: Boolean)

    /**
     * Sucht das Cover. Ein kaputter oder zu grosser Kandidat verwirft nie die Metadaten:
     * Fehler beim Entpacken beenden nur die Suche (Ergebnis null).
     */
    private fun cover(lesung: Lesung, opf: Document, opfOrdner: String): ByteArray? = try {
        kandidaten(opf, opfOrdner)
            .distinct()
            .take(MAX_COVER_KANDIDATEN)
            .firstNotNullOfOrNull { k ->
                if (lesung.erschoepft) return@firstNotNullOfOrNull null
                lesung.kandidaten++
                if (k.seite) bildAusSeite(lesung, k.pfad) else bild(lesung, k.pfad)
            }
    } catch (e: UngueltigeDatei) {
        null
    } catch (e: IOException) { // umfasst ZipException und EOFException
        null
    }

    /** Reihenfolge: EPUB3 cover-image, EPUB2 meta cover, guide type=cover, dann jedes Bild im Manifest. */
    private fun kandidaten(opf: Document, opfOrdner: String): Sequence<Kandidat> = sequence {
        val items = opf.allElements.filter { it.lokalName() == "item" && it.attrLokal("href") != null }
        fun pfad(item: Element) = normalisieren(opfOrdner, item.attrLokal("href")!!)
        fun istBild(item: Element) = item.attrLokal("media-type")?.lowercase()?.startsWith("image/") == true

        items.firstOrNull { it.attrLokal("properties")?.split(Regex("\\s+"))?.contains("cover-image") == true }
            ?.let { yield(Kandidat(pfad(it), false)) }

        // EPUB2: <meta name="cover" content="id"> → Manifest (manche Werkzeuge schreiben dort den href)
        val coverId = opf.allElements.firstOrNull { it.lokalName() == "meta" && it.attrLokal("name") == "cover" }
            ?.attrLokal("content")?.trim()
        if (!coverId.isNullOrEmpty()) {
            (items.firstOrNull { it.id() == coverId } ?: items.firstOrNull { it.attrLokal("href") == coverId })
                ?.let { yield(Kandidat(pfad(it), false)) }
        }

        val guideHref = opf.allElements.firstOrNull {
            it.lokalName() == "reference" && it.attrLokal("type")?.lowercase() == "cover" && it.attrLokal("href") != null
        }?.attrLokal("href")
        if (guideHref != null) {
            val ziel = normalisieren(opfOrdner, guideHref)
            val item = items.firstOrNull { pfad(it) == ziel }
            val alsBild = (item != null && istBild(item)) || ziel.substringAfterLast('.').lowercase() in bildEndungen
            yield(Kandidat(ziel, !alsBild))
        }

        for (item in items) if (istBild(item)) yield(Kandidat(pfad(item), false))
    }

    private fun bildAusSeite(lesung: Lesung, seitenPfad: String): ByteArray? {
        val seite = xmlEintrag(lesung, seitenPfad) ?: return null
        val ordner = seitenPfad.substringBeforeLast('/', "")
        val quelle = seite.allElements.firstNotNullOfOrNull { e ->
            when (e.lokalName()) {
                "img" -> e.attrLokal("src")
                "image" -> e.attrLokal("href") // SVG <image xlink:href>
                else -> null
            }?.takeIf { it.isNotBlank() }
        } ?: return null
        return bild(lesung, normalisieren(ordner, quelle))
    }

    /** Bildbytes nur, wenn die Signatur JPEG, PNG, GIF oder WebP ist (SVG und Unbekanntes fallen weg). */
    private fun bild(lesung: Lesung, pfad: String): ByteArray? {
        val eintrag = lesung.eintrag(pfad) ?: return null
        return lesung.begrenztLesen(eintrag, MAX_BILD_BYTES)?.takeIf(::istRasterbild)
    }

    internal fun istRasterbild(b: ByteArray): Boolean {
        fun ab(o: Int, vararg w: Int) = b.size >= o + w.size && w.indices.all { (b[o + it].toInt() and 0xFF) == w[it] }
        return ab(0, 0xFF, 0xD8, 0xFF) ||
            ab(0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) ||
            ab(0, 0x47, 0x49, 0x46, 0x38) ||
            (ab(0, 0x52, 0x49, 0x46, 0x46) && ab(8, 0x57, 0x45, 0x42, 0x50))
    }

    // --- ZIP und XML ---

    /** Liest einen XML-Eintrag; fehlt er, null. Zu gross oder Budget aufgebraucht → [UngueltigeDatei]. */
    private fun xmlEintrag(lesung: Lesung, pfad: String): Document? {
        val eintrag = lesung.eintrag(pfad) ?: return null
        val bytes = lesung.begrenztLesen(eintrag, MAX_XML_BYTES)
            ?: throw UngueltigeDatei("$pfad grösser als $MAX_XML_BYTES Bytes oder Budget aufgebraucht")
        // Zeichensatz aus BOM bzw. XML-Deklaration, sonst UTF-8.
        return Jsoup.parse(ByteArrayInputStream(bytes), null, "", Parser.xmlParser())
            .also { it.outputSettings().prettyPrint(false) }
    }

    /** Löst [href] relativ zu [ordner] auf: ohne Fragment, %-entschlüsselt, `.`/`..` aufgelöst. */
    private fun normalisieren(ordner: String, href: String): String {
        val ohneAnker = href.substringBefore('#').substringBefore('?')
        val entschluesselt = try {
            URLDecoder.decode(ohneAnker.replace("+", "%2B"), Charsets.UTF_8)
        } catch (e: IllegalArgumentException) {
            ohneAnker
        }
        val roh = if (entschluesselt.startsWith("/")) entschluesselt else "$ordner/$entschluesselt"
        val teile = ArrayDeque<String>()
        for (teil in roh.split('/')) {
            when (teil) {
                "", "." -> {}
                ".." -> teile.removeLastOrNull()
                else -> teile.addLast(teil)
            }
        }
        return teile.joinToString("/")
    }

    /** Tag-Name ohne Namensraum-Präfix, klein. */
    private fun Element.lokalName(): String = tagName().substringAfter(':').lowercase()

    /** Attribut nach lokalem Namen (`opf:role` wie `role`). */
    private fun Element.attrLokal(name: String): String? =
        attributes().firstOrNull { it.key.substringAfter(':').equals(name, ignoreCase = true) }?.value
}
