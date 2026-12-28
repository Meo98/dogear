package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.Reihe
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.InputStream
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

    private val bildEndungen = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "svg")

    fun lesen(pfad: Path): Gelesen {
        val zip = try {
            ZipFile(pfad.toFile())
        } catch (e: ZipException) {
            throw UngueltigeDatei("kein gültiges ZIP: ${e.message}", e)
        }
        return zip.use { z ->
            try {
                lesenAus(z)
            } catch (e: ZipException) {
                throw UngueltigeDatei("ZIP-Eintrag beschädigt: ${e.message}", e)
            } catch (e: EOFException) {
                throw UngueltigeDatei("ZIP-Eintrag abgeschnitten", e)
            }
        }
    }

    private fun lesenAus(zip: ZipFile): Gelesen {
        val container = xmlEintrag(zip, "META-INF/container.xml")
            ?: throw UngueltigeDatei("META-INF/container.xml fehlt")
        val opfPfad = container.allElements.firstOrNull { it.lokalName() == "rootfile" && it.attrLokal("full-path") != null }
            ?.attrLokal("full-path")
            ?.let { normalisieren("", it) }
            ?: throw UngueltigeDatei("container.xml nennt kein OPF")
        val opf = xmlEintrag(zip, opfPfad) ?: throw UngueltigeDatei("OPF fehlt: $opfPfad")
        if (opf.allElements.none { it.lokalName() == "package" || it.lokalName() == "metadata" }) {
            throw UngueltigeDatei("OPF ohne package/metadata: $opfPfad")
        }
        val opfOrdner = opfPfad.substringBeforeLast('/', "")
        return Gelesen(opfLesen(opf), cover(zip, opf, opfOrdner))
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

    private fun cover(zip: ZipFile, opf: Document, opfOrdner: String): ByteArray? {
        val items = opf.allElements.filter { it.lokalName() == "item" && it.attrLokal("href") != null }
        fun pfad(item: Element) = normalisieren(opfOrdner, item.attrLokal("href")!!)
        fun istBild(item: Element) = item.attrLokal("media-type")?.lowercase()?.startsWith("image/") == true

        // 1. EPUB3: properties enthält cover-image
        items.firstOrNull { it.attrLokal("properties")?.split(Regex("\\s+"))?.contains("cover-image") == true }
            ?.let { bild(zip, pfad(it)) }?.let { return it }

        // 2. EPUB2: <meta name="cover" content="id"> → Manifest (manche Werkzeuge schreiben dort den href)
        val coverId = opf.allElements.firstOrNull { it.lokalName() == "meta" && it.attrLokal("name") == "cover" }
            ?.attrLokal("content")?.trim()
        if (!coverId.isNullOrEmpty()) {
            (items.firstOrNull { it.id() == coverId } ?: items.firstOrNull { it.attrLokal("href") == coverId })
                ?.let { bild(zip, pfad(it)) }?.let { return it }
        }

        // 3. guide reference type=cover: Bild direkt oder erstes Bild in der Seite
        val guideHref = opf.allElements.firstOrNull {
            it.lokalName() == "reference" && it.attrLokal("type")?.lowercase() == "cover" && it.attrLokal("href") != null
        }?.attrLokal("href")
        if (guideHref != null) {
            val ziel = normalisieren(opfOrdner, guideHref)
            val item = items.firstOrNull { pfad(it) == ziel }
            val alsBild = (item != null && istBild(item)) || ziel.substringAfterLast('.').lowercase() in bildEndungen
            val treffer = if (alsBild) bild(zip, ziel) else bildAusSeite(zip, ziel)
            if (treffer != null) return treffer
        }

        // 4. erstes Bild im Manifest
        return items.filter(::istBild).firstNotNullOfOrNull { bild(zip, pfad(it)) }
    }

    private fun bildAusSeite(zip: ZipFile, seitenPfad: String): ByteArray? {
        val seite = xmlEintrag(zip, seitenPfad) ?: return null
        val ordner = seitenPfad.substringBeforeLast('/', "")
        val quelle = seite.allElements.firstNotNullOfOrNull { e ->
            when (e.lokalName()) {
                "img" -> e.attrLokal("src")
                "image" -> e.attrLokal("href") // SVG <image xlink:href>
                else -> null
            }?.takeIf { it.isNotBlank() }
        } ?: return null
        return bild(zip, normalisieren(ordner, quelle))
    }

    private fun bild(zip: ZipFile, pfad: String): ByteArray? {
        val eintrag = eintrag(zip, pfad) ?: return null
        return begrenztLesen(zip.getInputStream(eintrag), MAX_BILD_BYTES)?.takeIf { it.isNotEmpty() }
    }

    // --- ZIP und XML ---

    private fun eintrag(zip: ZipFile, pfad: String): ZipEntry? =
        zip.getEntry(pfad)?.takeIf { !it.isDirectory }
            ?: zip.entries().asSequence().firstOrNull { !it.isDirectory && it.name.equals(pfad, ignoreCase = true) }

    /** Liest einen XML-Eintrag; fehlt er, null. Zu gross → [UngueltigeDatei]. */
    private fun xmlEintrag(zip: ZipFile, pfad: String): Document? {
        val eintrag = eintrag(zip, pfad) ?: return null
        val bytes = begrenztLesen(zip.getInputStream(eintrag), MAX_XML_BYTES)
            ?: throw UngueltigeDatei("$pfad grösser als $MAX_XML_BYTES Bytes")
        // Zeichensatz aus BOM bzw. XML-Deklaration, sonst UTF-8.
        return Jsoup.parse(ByteArrayInputStream(bytes), null, "", Parser.xmlParser())
            .also { it.outputSettings().prettyPrint(false) }
    }

    /** Liest höchstens [grenze] Bytes; mehr → null. Verlässt sich nicht auf die Grössenangabe im ZIP. */
    private fun begrenztLesen(ein: InputStream, grenze: Int): ByteArray? = ein.use {
        val bytes = it.readNBytes(grenze + 1)
        if (bytes.size > grenze) null else bytes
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
