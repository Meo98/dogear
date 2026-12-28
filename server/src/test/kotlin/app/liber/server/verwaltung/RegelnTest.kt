package app.liber.server.verwaltung

import app.liber.server.abs.AbsItem
import app.liber.server.abs.AbsMedia
import app.liber.server.abs.AbsMetadaten
import app.liber.server.abs.AbsName
import app.liber.server.abs.AbsReihe
import app.liber.server.abs.zuBuch
import app.liber.server.bibliothek.Buch
import app.liber.shared.LiberJson
import app.liber.shared.MetadatenAendern
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RegelnTest {

    /** Ein ausgedachtes ABS-Item als Buch; `format` ist die E-Book-Endung oder `"hoerbuch"`. */
    private fun item(
        id: String,
        titel: String,
        autor: String? = "Franz Kafka",
        format: String = "epub",
        isbn: String? = null,
        addedAt: Long = 0,
        fehlt: Boolean = false,
        ungueltig: Boolean = false,
    ) = AbsItem(
        id = id,
        addedAt = addedAt,
        relPath = "$titel.$format",
        isMissing = fehlt,
        isInvalid = ungueltig,
        media = AbsMedia(
            metadata = AbsMetadaten(title = titel, authorName = autor, isbn = isbn),
            numAudioFiles = if (format == "hoerbuch") 2 else 0,
            ebookFormat = format.takeIf { it != "hoerbuch" },
        ),
    ).zuBuch()

    private fun ids(gruppen: List<List<Buch>>) = gruppen.map { g -> g.map { it.id } }

    @Test
    fun fehlendUndUngueltig() {
        val items = listOf(
            item("a", "Zauberberg", fehlt = true),
            item("b", "Amerika"),
            item("c", "Brief an den Vater", ungueltig = true),
        )
        assertEquals(listOf("c", "a"), fehlend(items).map { it.id })
    }

    @Test
    fun gleicherTitelAutorFormatIstDoppelt() {
        val items = listOf(item("neu", "Der Process", addedAt = 2), item("alt", "Der Process", addedAt = 1), item("x", "Amerika"))
        assertEquals(listOf(listOf("alt", "neu")), ids(doppelteGruppen(items)))
    }

    @Test
    fun unterstrichUndLeerzeichenGleich() {
        val items = listOf(item("a", "Die_Verwandlung", addedAt = 1), item("b", "Die Verwandlung", addedAt = 2))
        assertEquals(listOf(listOf("a", "b")), ids(doppelteGruppen(items)))
    }

    @Test
    fun grossKleinUndSatzzeichenEgal() {
        val items = listOf(
            item("a", "Das Schloss!", autor = "Franz Kafka", addedAt = 1),
            item("b", "das schloss", autor = "FRANZ KAFKA.", addedAt = 2),
        )
        assertEquals(listOf(listOf("a", "b")), ids(doppelteGruppen(items)))
    }

    @Test
    fun buchUndHoerbuchNichtDoppelt() {
        val items = listOf(item("a", "Der Process"), item("b", "Der Process", format = "hoerbuch"))
        assertEquals(emptyList(), doppelteGruppen(items))
    }

    @Test
    fun epubUndPdfNichtDoppelt() {
        val items = listOf(item("a", "Der Process", isbn = "9783150091524"), item("b", "Der Process", format = "pdf", isbn = "9783150091524"))
        assertEquals(emptyList(), doppelteGruppen(items))
    }

    @Test
    fun ohneAutorTrifftNurOhneAutor() {
        val items = listOf(
            item("a", "Der Process", autor = null, addedAt = 1),
            item("b", "Der Process", autor = "Franz Kafka", addedAt = 2),
            item("c", "Der Process", autor = "  ", addedAt = 3),
        )
        // Leerer Autor zählt wie kein Autor.
        assertEquals(listOf(listOf("a", "c")), ids(doppelteGruppen(items)))
    }

    @Test
    fun gleicheIsbnAndererTitelDoppelt() {
        val items = listOf(
            item("a", "Der Proceß", isbn = "978-3-15-009152-4", addedAt = 1),
            item("b", "Der Process (Reclam)", autor = "Kafka", isbn = "9783150091524", addedAt = 2),
        )
        assertEquals(listOf(listOf("a", "b")), ids(doppelteGruppen(items)))
    }

    @Test
    fun transitivUeberIsbnUndTitel() {
        val items = listOf(
            item("c", "Process, Der", autor = "Kafka", isbn = "315009152X", addedAt = 3),
            item("a", "Der Process", addedAt = 1),
            item("b", "Der_Process", isbn = "315009152x", addedAt = 2),
            item("z", "Amerika", addedAt = 0),
        )
        assertEquals(listOf(listOf("a", "b", "c")), ids(doppelteGruppen(items)))
    }

    @Test
    fun verschiedeneAutorenGleicherTitelNichtDoppelt() {
        val items = listOf(item("a", "Die Verwandlung", autor = "Franz Kafka"), item("b", "Die Verwandlung", autor = "Ovid"))
        assertEquals(emptyList(), doppelteGruppen(items))
    }

    @Test
    fun bandEinsUndZweiNichtDoppelt() {
        val items = listOf(
            item("a", "Der Zauberer Band 1"),
            item("b", "Der Zauberer Band 2"),
            item("c", "Der Zauberer, Band 1"),
        )
        // Nur die Satzzeichen unterscheiden a und c; Band 2 bleibt allein.
        assertEquals(listOf(listOf("a", "c")), ids(doppelteGruppen(items)))
    }

    @Test
    fun umlautUndSzWerdenNichtUmgeschrieben() {
        // Bewusst streng: «ß» ≠ «ss», «ü» ≠ «ue» ≠ «u» (lieber ein Doppelter zu wenig als ein falscher).
        val items = listOf(
            item("a", "Der Proceß"),
            item("b", "Der Process"),
            item("c", "Grün", autor = "Müller"),
            item("d", "Gruen", autor = "Mueller"),
            item("e", "Grun", autor = "Muller"),
        )
        assertEquals(emptyList(), doppelteGruppen(items))
    }

    @Test
    fun umlautZusammengesetztUndZerlegtGleich() {
        // NFC: «ü» als ein Zeichen und als «u» + Trema sind derselbe Titel.
        val items = listOf(item("a", "Gr\u00fcn", addedAt = 1), item("b", "Gru\u0308n", addedAt = 2))
        assertEquals(listOf(listOf("a", "b")), ids(doppelteGruppen(items)))
    }

    @Test
    fun doppeltUeberZweiBuchBibliothekenGewollt() {
        // Gewollt: dasselbe Buch in zwei Buch-Bibliotheken ist doppelt (Liber zeigt alle Buch-Bibliotheken als eine).
        val items = listOf(
            item("a", "Der Process", addedAt = 1).copy(gruppe = "lib_eins"),
            item("b", "Der Process", addedAt = 2).copy(gruppe = "lib_zwei"),
        )
        assertEquals(listOf(listOf("a", "b")), ids(doppelteGruppen(items)))
    }

    /** [fehlen] fehlende und [da] vorhandene Einträge in `lib_eins`, dazu [anderswo] fehlende in `lib_zwei`. */
    private fun bibliothek(fehlen: Int, da: Int, anderswo: Int = 0): List<Buch> =
        (1..fehlen).map { item("f$it", "Fehlt $it", fehlt = true).copy(gruppe = "lib_eins") } +
            (1..da).map { item("d$it", "Da $it").copy(gruppe = "lib_eins") } +
            (1..anderswo).map { item("x$it", "Anderswo $it", fehlt = true).copy(gruppe = "lib_zwei") }

    @Test
    fun bibliothekWirktOfflineAbFuenfUndUeberZwanzigProzent() {
        assertTrue(bibliothekWirktOffline(bibliothek(fehlen = 5, da = 0), "lib_eins"))
        assertTrue(bibliothekWirktOffline(bibliothek(fehlen = 5, da = 19), "lib_eins"))
        // Genau 20 %: noch nicht.
        assertFalse(bibliothekWirktOffline(bibliothek(fehlen = 5, da = 20), "lib_eins"))
        // Unter fünf fehlenden nie, auch bei 100 %.
        assertFalse(bibliothekWirktOffline(bibliothek(fehlen = 4, da = 0), "lib_eins"))
        // Nur dieselbe Bibliothek zählt.
        assertFalse(bibliothekWirktOffline(bibliothek(fehlen = 1, da = 3, anderswo = 10), "lib_eins"))
        assertTrue(bibliothekWirktOffline(bibliothek(fehlen = 1, da = 3, anderswo = 10), "lib_zwei"))
    }

    @Test
    fun offlineZaehltNurFehlendeNichtUngueltige() {
        val items = (1..6).map { item("u$it", "Leer $it", ungueltig = true).copy(gruppe = "lib_eins") }
        assertFalse(bibliothekWirktOffline(items, "lib_eins"))
    }

    @Test
    fun kurzerTitelZaehltNicht() {
        val items = listOf(item("a", "X"), item("b", "X"), item("c", "?"), item("d", "?"))
        assertEquals(emptyList(), doppelteGruppen(items))
    }

    @Test
    fun ungueltigeIsbnZaehltNicht() {
        val items = listOf(item("a", "Amerika", isbn = "123"), item("b", "Das Schloss", isbn = "123"))
        assertEquals(emptyList(), doppelteGruppen(items))
    }

    @Test
    fun gruppenNachTitelDesErsten() {
        val items = listOf(
            item("z1", "Zauberberg", addedAt = 1), item("z2", "Zauberberg", addedAt = 2),
            item("a1", "Amerika", addedAt = 3), item("a2", "Amerika", addedAt = 4),
        )
        assertEquals(listOf(listOf("a1", "a2"), listOf("z1", "z2")), ids(doppelteGruppen(items)))
    }

    @Test
    fun dateinameUnterstrich() {
        assertTrue(siehtWieDateinameAus("Die_Verwandlung"))
        assertFalse(siehtWieDateinameAus("Die_Verwandlung von Kafka"))
    }

    @Test
    fun dateinameEndung() {
        assertTrue(siehtWieDateinameAus("Der Process.epub"))
        assertTrue(siehtWieDateinameAus("Hörbuch Teil 1.M4B"))
        assertTrue(siehtWieDateinameAus("comic.cbz"))
        assertFalse(siehtWieDateinameAus("Das Leben auf dem Mars.de"))
    }

    @Test
    fun dateinameZweiTrenner() {
        assertTrue(siehtWieDateinameAus("Kafka-Der-Process"))
        assertTrue(siehtWieDateinameAus("kafka.der.process"))
        assertTrue(siehtWieDateinameAus("Kafka-Der.Process"))
    }

    @Test
    fun echterTitelMitBindestrichNicht() {
        assertFalse(siehtWieDateinameAus("Jean-Paul"))
        assertFalse(siehtWieDateinameAus("Der Process"))
        assertFalse(siehtWieDateinameAus("Harry Potter - Der Stein der Weisen"))
        assertFalse(siehtWieDateinameAus("Momo"))
    }

    // --- Metadaten bearbeiten (Ruling 10, Eingabegrenzen aus den Global Constraints) ---

    private fun aendern(
        titel: String = "Der Process",
        autoren: List<String> = listOf("Franz Kafka"),
        reihe: String? = null,
        reihenNummer: String? = null,
        beschreibung: String? = null,
    ) = MetadatenAendern(titel, autoren, reihe, reihenNummer, beschreibung, stand = 1)

    /** Ein erweitertes ABS-Item mit Autorenliste, Reihen und HTML-Beschreibung. */
    private fun erweitert(
        titel: String = "Der Process",
        autoren: List<String> = listOf("Franz Kafka"),
        reihen: List<AbsReihe> = emptyList(),
        html: String? = "<p>Ein <b>Roman</b>.</p>",
        plain: String? = "Ein Roman.",
    ) = AbsItem(
        id = "li_x",
        media = AbsMedia(
            metadata = AbsMetadaten(
                title = titel,
                authors = autoren.map { AbsName(it) },
                series = reihen,
                description = html,
                descriptionPlain = plain,
            ),
        ),
    )

    /** Wie das Formular die gelesenen Werte unverändert zurückschickt. */
    private fun unveraendert(alt: AbsItem): MetadatenAendern = alt.zuMetadatenStand().let {
        MetadatenAendern(it.titel, it.autoren, it.reihe, it.reihenNummer, it.beschreibung, it.stand)
    }

    @Test
    fun pruefenBidiSteuerzeichen() {
        // Bidi-Steuerzeichen (U+202E u. a.) drehen die Anzeige um: wie C0/C1 ungültig.
        assertEquals("titel", metadatenPruefen(aendern(titel = "Die \u202EgnuldnawreV")))
        assertEquals("autoren", metadatenPruefen(aendern(autoren = listOf("Franz\u2066Kafka"))))
        assertEquals("reihe", metadatenPruefen(aendern(reihe = "Tri\u200Flogie")))
        assertEquals("beschreibung", metadatenPruefen(aendern(beschreibung = "a\u061Cb")))
    }

    @Test
    fun pruefenGueltigGibtNull() {
        assertNull(metadatenPruefen(aendern(reihe = "Trilogie", reihenNummer = "1.5", beschreibung = "Zeile\n\tZwei")))
        assertNull(metadatenPruefen(aendern(autoren = emptyList())))
        assertNull(metadatenPruefen(aendern(titel = "  ${"a".repeat(300)}  ")))
    }

    @Test
    fun pruefenTitelLeer() {
        assertEquals("titel", metadatenPruefen(aendern(titel = "")))
        assertEquals("titel", metadatenPruefen(aendern(titel = "   ")))
        assertEquals("titel", metadatenPruefen(aendern(titel = "a".repeat(301))))
    }

    @Test
    fun pruefenTitelNurSatzzeichen() {
        assertEquals("titel", metadatenPruefen(aendern(titel = "…!?-")))
        assertNull(metadatenPruefen(aendern(titel = "1984")))
        assertNull(metadatenPruefen(aendern(titel = "Ø")))
    }

    @Test
    fun pruefenZuVieleAutoren() {
        assertNull(metadatenPruefen(aendern(autoren = List(10) { "Autor $it" })))
        assertEquals("autoren", metadatenPruefen(aendern(autoren = List(11) { "Autor $it" })))
        assertEquals("autoren", metadatenPruefen(aendern(autoren = listOf("Kafka", " "))))
        assertEquals("autoren", metadatenPruefen(aendern(autoren = listOf("a".repeat(201)))))
    }

    @Test
    fun pruefenReiheZuLang() {
        assertNull(metadatenPruefen(aendern(reihe = "r".repeat(200))))
        assertEquals("reihe", metadatenPruefen(aendern(reihe = "r".repeat(201))))
    }

    @Test
    fun pruefenNummerMuster() {
        assertNull(metadatenPruefen(aendern(reihe = "R", reihenNummer = "1,5-b.2")))
        assertEquals("reihenNummer", metadatenPruefen(aendern(reihe = "R", reihenNummer = "1 2")))
        assertEquals("reihenNummer", metadatenPruefen(aendern(reihe = "R", reihenNummer = "1/2")))
        assertEquals("reihenNummer", metadatenPruefen(aendern(reihe = "R", reihenNummer = "ä")))
        assertEquals("reihenNummer", metadatenPruefen(aendern(reihe = "R", reihenNummer = "1".repeat(21))))
    }

    @Test
    fun pruefenBeschreibungZuLang() {
        assertNull(metadatenPruefen(aendern(beschreibung = "b".repeat(20_000))))
        assertEquals("beschreibung", metadatenPruefen(aendern(beschreibung = "b".repeat(20_001))))
    }

    @Test
    fun pruefenSteuerzeichen() {
        assertEquals("titel", metadatenPruefen(aendern(titel = "Der\nProcess")))
        assertEquals("titel", metadatenPruefen(aendern(titel = "Der\u0000Process")))
        assertEquals("autoren", metadatenPruefen(aendern(autoren = listOf("Franz\tKafka"))))
        assertEquals("reihe", metadatenPruefen(aendern(reihe = "Reihe\u001b[31m")))
        assertEquals("beschreibung", metadatenPruefen(aendern(beschreibung = "Text\u0007")))
        assertEquals("beschreibung", metadatenPruefen(aendern(beschreibung = "Text\u0085")))
        // Zeilenumbruch, Tab und Windows-Zeilenende (\r direkt vor \n) sind in der Beschreibung erlaubt.
        assertNull(metadatenPruefen(aendern(beschreibung = "Eins\r\nZwei\n\tDrei")))
        assertEquals("beschreibung", metadatenPruefen(aendern(beschreibung = "Eins\rZwei")))
    }

    @Test
    fun beschreibungMaskiert() {
        assertEquals("&lt;b&gt;x&lt;/b&gt;<br>Zeile", beschreibungAlsHtml("<b>x</b>\nZeile"))
        assertEquals("Tom &amp; &quot;Jerry&quot;<br>a<br>b", beschreibungAlsHtml("Tom & \"Jerry\"\r\na\nb"))
    }

    @Test
    fun standAusErweitertemItem() {
        val alt = erweitert(
            titel = "Die_Verwandlung",
            autoren = listOf("Franz Kafka", "Max Brod"),
            reihen = listOf(AbsReihe("Erzählungen", "2"), AbsReihe("Klassiker", null)),
        ).copy(updatedAt = 42)
        val stand = alt.zuMetadatenStand()
        assertEquals("li_x", stand.buchId)
        assertEquals("Die_Verwandlung", stand.titel)
        assertEquals(listOf("Franz Kafka", "Max Brod"), stand.autoren)
        assertEquals("Erzählungen", stand.reihe)
        assertEquals("2", stand.reihenNummer)
        assertEquals("Ein Roman.", stand.beschreibung)
        assertEquals(42, stand.stand)
        // Der Text kommt aus dem HTML (description), nicht aus descriptionPlain (das verliert Umbrüche).
        assertEquals("x\ny", erweitert(html = "<p>x</p><p>y</p>", plain = "xy").zuMetadatenStand().beschreibung)
        assertNull(erweitert(html = null, plain = null).zuMetadatenStand().beschreibung)
    }

    @Test
    fun unveraendertKeinPatch() {
        val alt = erweitert(reihen = listOf(AbsReihe("Erzählungen", "2"), AbsReihe("Klassiker")))
        assertNull(mediaPatch(alt, unveraendert(alt)))
        // Nur Leerraum um den Titel ändert nichts.
        assertNull(mediaPatch(alt, unveraendert(alt).copy(titel = "  Der Process ")))
    }

    @Test
    fun patchNurGeaendertes() {
        val alt = erweitert(reihen = listOf(AbsReihe("Erzählungen", "2")))
        val patch = mediaPatch(alt, unveraendert(alt).copy(titel = " Der Prozess ", autoren = listOf("Franz Kafka", " Max Brod")))!!
        val m = patch["metadata"]!!.jsonObject
        assertEquals(setOf("metadata"), patch.keys)
        assertEquals(setOf("title", "authors"), m.keys)
        assertEquals("Der Prozess", m["title"]!!.jsonPrimitive.content)
        assertEquals(
            listOf(mapOf("name" to "Franz Kafka"), mapOf("name" to "Max Brod")),
            m["authors"]!!.jsonArray.map { a -> a.jsonObject.mapValues { it.value.jsonPrimitive.content } },
        )
    }

    @Test
    fun unveraenderteBeschreibungNichtGeschickt() {
        val alt = erweitert()
        // Gleich descriptionPlain: nicht schicken, das ABS-HTML bleibt.
        assertNull(mediaPatch(alt, unveraendert(alt).copy(beschreibung = "Ein Roman.")))
        assertNull(mediaPatch(alt, unveraendert(alt).copy(beschreibung = "  Ein Roman.\r\n")))
        // Geändert: maskierter Text mit <br>.
        val m = mediaPatch(alt, unveraendert(alt).copy(beschreibung = "Ein <Roman>\nNeu"))!!["metadata"]!!.jsonObject
        assertEquals(setOf("description"), m.keys)
        assertEquals("Ein &lt;Roman&gt;<br>Neu", m["description"]!!.jsonPrimitive.content)
        // Geleert: null an ABS.
        val leer = mediaPatch(alt, unveraendert(alt).copy(beschreibung = "  "))!!["metadata"]!!.jsonObject
        assertEquals(JsonNull, leer["description"])
        // Ohne Beschreibung in ABS und leer im Formular: nichts.
        assertNull(mediaPatch(erweitert(html = null, plain = null), unveraendert(erweitert(html = null, plain = null)).copy(beschreibung = "")))
    }

    private fun reihenAus(patch: JsonObject?): List<Pair<String, String?>> =
        patch!!["metadata"]!!.jsonObject["series"]!!.jsonArray.map { r ->
            val o = r.jsonObject
            o["name"]!!.jsonPrimitive.content to (o["sequence"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        }

    @Test
    fun zweiteReiheBleibt() {
        val alt = erweitert(reihen = listOf(AbsReihe("Erzählungen", "2"), AbsReihe("Klassiker", "7"), AbsReihe("Ohne Nr.")))
        val patch = mediaPatch(alt, unveraendert(alt).copy(reihe = "Werke", reihenNummer = "3"))
        assertEquals(setOf("series"), patch!!["metadata"]!!.jsonObject.keys)
        assertEquals(listOf("Werke" to "3", "Klassiker" to "7", "Ohne Nr." to null), reihenAus(patch))
        // Nur die Nummer der ersten Reihe ändert sich.
        assertEquals(
            listOf("Erzählungen" to "4", "Klassiker" to "7", "Ohne Nr." to null),
            reihenAus(mediaPatch(alt, unveraendert(alt).copy(reihenNummer = "4"))),
        )
        // Nummer geleert: sequence null.
        assertEquals(
            listOf("Erzählungen" to null, "Klassiker" to "7", "Ohne Nr." to null),
            reihenAus(mediaPatch(alt, unveraendert(alt).copy(reihenNummer = ""))),
        )
        // Neue erste Reihe gleich einer der übrigen: nicht doppelt schicken.
        // (ABS vergleicht Reihennamen ohne Gross-/Kleinschreibung.)
        assertEquals(
            listOf("klassiker" to "1", "Ohne Nr." to null),
            reihenAus(mediaPatch(alt, unveraendert(alt).copy(reihe = "klassiker", reihenNummer = "1"))),
        )
    }

    @Test
    fun reiheNeuOhneBisherige() {
        val alt = erweitert()
        assertEquals(listOf("Werke" to "1"), reihenAus(mediaPatch(alt, unveraendert(alt).copy(reihe = " Werke ", reihenNummer = " 1 "))))
        // Ohne Reihe ist die Nummer bedeutungslos.
        assertNull(mediaPatch(alt, unveraendert(alt).copy(reihe = " ", reihenNummer = "1")))
    }

    @Test
    fun reiheLeerEntferntNurErste() {
        val alt = erweitert(reihen = listOf(AbsReihe("Erzählungen", "2"), AbsReihe("Klassiker", "7")))
        assertEquals(listOf("Klassiker" to "7"), reihenAus(mediaPatch(alt, unveraendert(alt).copy(reihe = "", reihenNummer = null))))
        val einzige = erweitert(reihen = listOf(AbsReihe("Erzählungen", "2")))
        assertEquals(emptyList(), reihenAus(mediaPatch(einzige, unveraendert(einzige).copy(reihe = null))))
    }

    @Test
    fun reiheAlsObjektWirdListe() {
        // In gefilterten ABS-Listen ist metadata.series ein einzelnes Objekt; die Liste darf daran nicht scheitern.
        fun meta(series: String) = LiberJson.decodeFromString(AbsMetadaten.serializer(), """{"title":"T","series":$series}""")
        assertEquals(listOf(AbsReihe("Erzählungen", "2")), meta("""{"id":"s","name":"Erzählungen","sequence":"2"}""").series)
        assertEquals(listOf(AbsReihe("A", null), AbsReihe("B", "1")), meta("""[{"name":"A","sequence":null},{"name":"B","sequence":"1"}]""").series)
        assertEquals(emptyList(), meta("null").series)
    }

    @Test
    fun htmlZuTextKapptEingabe() {
        // Riesige Anbieter-Beschreibungen: höchstens MAX_HTML_EINGABE Zeichen werden überhaupt angesehen.
        assertEquals(MAX_HTML_EINGABE, htmlZuText("a".repeat(MAX_HTML_EINGABE + 50_000)).length)
        assertEquals("b".repeat(10), htmlZuText("b".repeat(10)))
    }

    @Test
    fun htmlZuTextUmbrueche() {
        assertEquals("A\nB", htmlZuText("A<br>B"))
        assertEquals("A\nB\nC", htmlZuText("A<BR/>B<br />C"))
        assertEquals("A\nB", htmlZuText("A<br class=\"x\">B"))
        // Eine einzelne Spitzklammer ohne Ende ist kein Tag und frisst keinen Text.
        assertEquals("a < b, c", htmlZuText("a < b, c"))
        assertEquals("Eins\nZwei", htmlZuText("<p>Eins</p><p>Zwei</p>"))
        assertEquals("Eins\n\nZwei", htmlZuText("<p>Eins</p>\n\n\n<p>Zwei</p>"))
        assertEquals("a\nb", htmlZuText("<div>a</div>b"))
        assertEquals("a\nb", htmlZuText("<ul><li>a</li><li>b</li></ul>"))
        assertEquals("Ein Roman.", htmlZuText("  <p>Ein <b>Roman</b>.</p>  "))
    }

    @Test
    fun htmlZuTextEntities() {
        assertEquals("<b>x</b> & \"y\" 'z' \u00a0é€", htmlZuText("&lt;b&gt;x&lt;/b&gt; &amp; &quot;y&quot; &#39;z&apos; &nbsp;&#233;&#x20AC;"))
        // Erst Tags weg, dann dekodieren: maskierte Spitzklammern bleiben Text.
        assertEquals("&lt;", htmlZuText("&amp;lt;"))
        assertEquals("&unbekannt;", htmlZuText("&unbekannt;"))
    }

    @Test
    fun htmlZuTextOhneSkript() {
        assertEquals("Gut", htmlZuText("Gut<script>alert(1)</script><style>p{}</style><img src=x onerror=alert(2)>"))
    }

    @Test
    fun beschreibungHinUndZurueck() {
        for (t in listOf("A\nB", "<b>x</b>\nZeile", "Tom & \"Jerry\"", "Eins\n\nZwei")) {
            assertEquals(t, htmlZuText(beschreibungAlsHtml(t)))
        }
    }
}

