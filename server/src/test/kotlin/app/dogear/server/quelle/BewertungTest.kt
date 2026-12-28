package app.dogear.server.quelle

import app.dogear.shared.Angebot
import app.dogear.shared.Art
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BewertungTest {

    private fun angebot(titel: String, format: String? = "epub", groesse: Long? = 1_000_000, art: Art = Art.BUCH) =
        Angebot("id", format, groesse, "prowlarr", art, titel)

    private fun punkte(
        titel: String,
        format: String? = "epub",
        groesse: Long? = 1_000_000,
        art: Art = Art.BUCH,
        fundSprache: String? = "de",
        merkmale: ReleaseMerkmale = ReleaseMerkmale(),
    ) = bewerte(angebot(titel, format, groesse, art), fundSprache, merkmale)

    @Test
    fun sprachTagImTitelWirdErkannt() {
        // Releases aus der Live-Suche vom 2026-12-28 (Kafka, «Der Process»).
        assertEquals(setOf("de"), sprachenImTitel("Kafka .Franz.-.Der.Prozess.ebook.german.epub"))
        assertEquals(setOf("de"), sprachenImTitel("Friedrich.Schilbach.-.Der.Prozess.DE.eBook"))
        assertEquals(setOf("de"), sprachenImTitel("Agota.Lavoyer.Jede.Frau.2024.German.EPUB"))
        assertEquals(setOf("de"), sprachenImTitel("Kafka, Franz - Der Prozess [Deutsch]"))
        assertEquals(setOf("de"), sprachenImTitel("Kafka - Der Prozess (GER)"))
        assertEquals(setOf("sv"), sprachenImTitel("Franz.Kafka.Der.Prozess.2019.SWEDiSH.RETAiL.ePub.eBOOK-DECiPHER"))
        assertEquals(setOf("en"), sprachenImTitel("Franz Kafka - The Trial (ENG) [epub]"))
        assertEquals(setOf("en"), sprachenImTitel("Kafka.The.Trial.English.Retail.EPUB"))
        assertEquals(setOf("fr"), sprachenImTitel("Kafka - Le Procès (French)"))
    }

    @Test
    fun keinSprachTagInWortteilenOderFremdenWoertern() {
        // «Germanr» ist ein Indexer-Artefakt (de → German), «Germany» kein Sprach-Tag.
        assertEquals(emptySet(), sprachenImTitel("Kafka Franz - Germanr Prozess"))
        assertEquals(emptySet(), sprachenImTitel("A History of Germany 1918-1945"))
        assertEquals(emptySet(), sprachenImTitel("Germaine Greer - The Female Eunuch"))
        assertEquals(emptySet(), sprachenImTitel("Englisch lernen für Dummies"))
        // Kleines «de» ist im Französischen ein Wort, kein Tag; nur gross geschrieben zählt «DE».
        assertEquals(emptySet(), sprachenImTitel("Dumas - Le Comte de Monte-Cristo"))
        assertEquals(emptySet(), sprachenImTitel("Der Herr der Ringe"))
        // «eng» ist ein deutsches Wort, «Spa» ein englisches.
        assertEquals(emptySet(), sprachenImTitel("Lauren Asher - Ganz eng"))
        assertEquals(emptySet(), sprachenImTitel("Day Spa - Wellness zu Hause"))
    }

    @Test
    fun spracheDesReleasesGehtVorFormat() {
        val deutschPdf = punkte("Kafka .Franz.-.Der.Prozess.ebook.german.pdf", format = "pdf")
        val ohneTagEpub = punkte("Kafka.Franz.-.Der.Prozess", format = "epub")
        val englischEpub = punkte("Franz Kafka - The Trial (ENG)", format = "epub")
        assertTrue(deutschPdf > ohneTagEpub, "$deutschPdf > $ohneTagEpub")
        assertTrue(ohneTagEpub > englischEpub, "$ohneTagEpub > $englischEpub")
        // Das Shelfmark-Feld `language` zählt wie ein Tag im Titel.
        val perFeld = punkte("Kafka - Der Prozess", merkmale = ReleaseMerkmale(sprache = "de"))
        assertTrue(perFeld > ohneTagEpub)
        val fremdPerFeld = punkte("Kafka - Der Prozess", merkmale = ReleaseMerkmale(sprache = "en"))
        assertTrue(fremdPerFeld < ohneTagEpub)
    }

    @Test
    fun fremdeSpracheIstAbzugNichtVerwerfen() {
        // Abzug, aber ein englisches EPUB bleibt bewertbar und schlägt nichts aus der Liste.
        val englisch = punkte("Franz Kafka - The Trial (ENG)")
        val ohne = punkte("Franz Kafka - The Trial")
        assertTrue(englisch < ohne)
        // Mehrsprachig mit Deutsch: zählt als passend.
        assertTrue(punkte("Kafka - Der Prozess (German/English)") > ohne)
    }

    @Test
    fun ohneFundSpracheZaehltSpracheNicht() {
        assertEquals(
            punkte("Kafka - Der Prozess", fundSprache = null),
            punkte("Kafka.Der.Prozess.German", fundSprache = null),
        )
        // Englischer Fund: englische Releases vorn, deutsche hinten.
        assertTrue(punkte("The Trial (ENG)", fundSprache = "en") > punkte("Der Prozess German", fundSprache = "en"))
    }

    @Test
    fun formatWieBisher() {
        val epub = punkte("Kafka - Der Prozess", format = "epub")
        val pdf = punkte("Kafka - Der Prozess", format = "pdf")
        val cbz = punkte("Kafka - Der Prozess", format = "cbz")
        val cbr = punkte("Kafka - Der Prozess", format = "cbr")
        val mobi = punkte("Kafka - Der Prozess", format = "mobi")
        val ohne = punkte("Kafka - Der Prozess", format = null)
        assertTrue(epub > pdf && pdf > cbz && cbz > ohne)
        assertEquals(cbz, cbr)
        assertEquals(ohne, mobi)
        val m4b = punkte("Kafka - Der Prozess", format = "m4b", groesse = 300_000_000, art = Art.HOERBUCH)
        val mp3 = punkte("Kafka - Der Prozess", format = "mp3", groesse = 300_000_000, art = Art.HOERBUCH)
        val unbekannt = punkte("Kafka - Der Prozess", format = null, groesse = 300_000_000, art = Art.HOERBUCH)
        assertTrue(m4b > mp3 && mp3 > unbekannt)
    }

    @Test
    fun unplausibleGroesseIstAbzug() {
        val normal = punkte("Kafka - Der Prozess", groesse = 1_500_000)
        assertTrue(punkte("Kafka - Der Prozess", groesse = 30_000) < normal) // < 50 KB: Leseprobe/Platzhalter
        assertTrue(punkte("Kafka - Der Prozess", groesse = 400_000_000) < normal) // > 300 MB für ein EPUB
        assertEquals(normal, punkte("Kafka - Der Prozess", groesse = null))
        // Kleines EPUB schlägt dann sogar ein PDF nicht mehr.
        assertTrue(punkte("Kafka - Der Prozess", groesse = 30_000) < punkte("Kafka - Der Prozess", format = "pdf"))
        // Comics und PDF dürfen gross sein.
        assertEquals(
            punkte("Mosaik 221 - Der Prozess", format = "cbr", groesse = 1_000_000),
            punkte("Mosaik 221 - Der Prozess", format = "cbr", groesse = 724_041_728),
        )
        assertEquals(
            punkte("Scan - Der Prozess", format = "pdf", groesse = 1_000_000),
            punkte("Scan - Der Prozess", format = "pdf", groesse = 400_000_000),
        )
        // Hörbuch unter 20 MB: kaum ein ganzes Buch.
        val hb = punkte("Kafka - Der Prozess", format = "m4b", groesse = 250_000_000, art = Art.HOERBUCH)
        assertTrue(punkte("Kafka - Der Prozess", format = "m4b", groesse = 12_000_000, art = Art.HOERBUCH) < hb)
        assertEquals(hb, punkte("Kafka - Der Prozess", format = "m4b", groesse = 900_000_000, art = Art.HOERBUCH))
    }

    @Test
    fun seederUndGrabsKleinerBonus() {
        val ohne = punkte("Kafka - Der Prozess")
        val wenig = punkte("Kafka - Der Prozess", merkmale = ReleaseMerkmale(seeders = 3))
        val viel = punkte("Kafka - Der Prozess", merkmale = ReleaseMerkmale(grabs = 464))
        assertTrue(ohne < wenig && wenig < viel)
        assertEquals(ohne, punkte("Kafka - Der Prozess", merkmale = ReleaseMerkmale(seeders = 0, grabs = 0)))
        // Klein: Beliebtheit hebt kein schlechteres Format über ein besseres.
        assertTrue(viel - ohne < ohne - punkte("Kafka - Der Prozess", format = "pdf"))
    }

    @Test
    fun sprachCodesWerdenVereinheitlicht() {
        assertEquals("de", sprachCode("ger"))
        assertEquals("de", sprachCode("deu"))
        assertEquals("de", sprachCode(" DE "))
        assertEquals("de", sprachCode("German"))
        assertEquals("en", sprachCode("eng"))
        assertEquals("fr", sprachCode("fre"))
        assertNull(sprachCode(""))
        assertNull(sprachCode(null))
    }

    @Test
    fun bestesAngebotNachBewertung() {
        val liste = listOf(
            Angebot("1", "epub", 1_000_000, "prowlarr", Art.BUCH, "Franz Kafka - The Trial (ENG)"),
            Angebot("2", "pdf", 1_000_000, "prowlarr", Art.BUCH, "Kafka.Franz.Der.Prozess.German"),
            Angebot("3", "epub", 30_000, "prowlarr", Art.BUCH, "Kafka.Franz.Der.Prozess.German.Leseprobe"),
        )
        assertEquals("2", bestesAngebot(liste, Art.BUCH, "de")?.angebotId)
        assertEquals("1", bestesAngebot(liste, Art.BUCH, "en")?.angebotId)
    }
}
