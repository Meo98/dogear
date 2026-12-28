package app.dogear.server.quelle

import app.dogear.shared.Art
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AngebotswahlTest {

    private val lavoyer = "Jede_ Frau: Über eine Gesellschaft, die sexualisierte Gewalt verharmlost und normalisiert"
    private val lavoyerAutoren = listOf("Agota Lavoyer")

    private fun passt(release: String, titel: String = lavoyer, autoren: List<String> = lavoyerAutoren, releaseAutor: String? = null) =
        passtZumBuch(release, releaseAutor, titel, autoren)

    @Test
    fun fremdesBuchMitGleichenWoertenWirdVerworfen() {
        // Live-Fehler 2026-12-27: «Jede_ Frau» (Lavoyer) → «Wie Sie Jede Frau Rumkriegen» (Markovik).
        assertFalse(passt("Markovik .Erik.-.Wie.Sie.jede.Frau.Rumkriegen.ebook.german.epub"))
        assertFalse(passt("Wie Sie Jede Frau Rumkriegen"))
        assertFalse(passt("Roberts, Yvonne - Jede Frau braucht einen Lover"))
        assertFalse(passt("Kein.fliegender.Wechsel.Älter.wird.jede.Frau,.fragt.sich.nur.wie"))
        assertFalse(passt("Maria  Claas - Perfekter Sex - Wie Sie jeden Mann und jede Frau um den Verstand bringen"))
    }

    @Test
    fun richtigesBuchPasst() {
        assertTrue(passt("Agota Lavoyer - Jede_ Frau - Über eine Gesellschaft, die sexualisierte Gewalt verharmlost und normalisiert"))
        assertTrue(passt("Lavoyer, Agota - Jede Frau (2024) EPUB"))
        assertTrue(passt("Agota.Lavoyer.Jede.Frau.2024.German.EPUB"))
    }

    @Test
    fun autorImReleaseMussPassen() {
        // Shelfmark-Feld extra.author geht vor.
        assertFalse(passt("Jede Frau", releaseAutor = "Erik Markovik"))
        assertTrue(passt("Jede Frau", releaseAutor = "Lavoyer, Agota"))
        // Autor vor « - » im Release-Titel.
        assertFalse(passt("Franz Kafka - Der Process", titel = "Der Process", autoren = listOf("Max Brod")))
        assertTrue(passt("Kafka - Die Verwandlung (Comic)", titel = "Die Verwandlung", autoren = listOf("Franz Kafka")))
    }

    @Test
    fun auchUebersetzteTitelPassen() {
        // Shelfmark liefert als Buch oft den Originaltitel; deutsche Releases tragen den deutschen.
        val titel = listOf("The Trial", "Der Process", "Der Prozess")
        val kafka = listOf("Franz Kafka")
        assertTrue(passtZumBuch("Franz Kafka - Der Process (German) EPUB", null, titel, kafka))
        assertTrue(passtZumBuch("Kafka .Franz.-.Der.Prozess.ebook.german.epub", null, titel, kafka))
        assertTrue(passtZumBuch("Franz Kafka - The Trial (ENG)", null, titel, kafka))
        assertFalse(passtZumBuch("Franz Kafka - Das Schloss", null, titel, kafka))
        assertFalse(passtZumBuch("Pendas .Devin.O.-.Der.Auschwitz-Prozess.ebook.german.epub", null, titel, kafka))
        // Markovik bleibt draussen, auch mit mehreren Titeln.
        val lavoyerTitel = listOf(lavoyer, "Jede Frau", "Every Woman")
        assertFalse(passtZumBuch("Markovik .Erik.-.Wie.Sie.jede.Frau.Rumkriegen.ebook.german.epub", null, lavoyerTitel, lavoyerAutoren))
        assertTrue(passtZumBuch("Agota.Lavoyer.Jede.Frau.2024.German.EPUB", null, lavoyerTitel, lavoyerAutoren))
        assertFalse(passtZumBuch("Franz Kafka - Der Process", null, emptyList(), kafka))
    }

    @Test
    fun kerntitelMussZusammenhaengendVorkommen() {
        assertFalse(passt("Franz Kafka - Die grosse Verwandlung", titel = "Die Verwandlung", autoren = listOf("Franz Kafka")))
        assertTrue(passt("Franz.Kafka.Die.Verwandlung.1915", titel = "Die Verwandlung", autoren = listOf("Franz Kafka")))
        // Wort im Wort zählt nicht.
        assertFalse(passt("Sandmann", titel = "Mann", autoren = emptyList()))
    }

    @Test
    fun umlauteUndEszettWerdenGefaltet() {
        val autoren = listOf("Frank Herbert")
        // ü = ue = u, in beide Richtungen.
        assertTrue(passt("Frank Herbert - Der Wuestenplanet", titel = "Der Wüstenplanet", autoren = autoren))
        assertTrue(passt("Frank.Herbert.Der.Wustenplanet.EPUB", titel = "Der Wüstenplanet", autoren = autoren))
        assertTrue(passt("Frank Herbert - Der Wüstenplanet", titel = "Der Wuestenplanet", autoren = autoren))
        // ß = ss, auch im Autor-Nachnamen (ö = oe).
        assertTrue(passt("Grosse Erwartungen", titel = "Große Erwartungen", autoren = emptyList()))
        assertTrue(passt("Jede Frau", releaseAutor = "Agota Lavoyer", titel = "Jede Frau", autoren = listOf("Agota Lavöyer")))
        assertTrue(passt("Schoenberg - Kleine Stunde", titel = "Kleine Stunde", autoren = listOf("Anna Schönberg")))
        // Faltung macht aus anderen Wörtern keine Treffer.
        assertFalse(passt("Frank Herbert - Der Wüstenplanet", titel = "Der Wüstenplanet", autoren = listOf("Max Brod")))
    }

    @Test
    fun einwortTitelVerlangtAutorImRelease() {
        val autoren = listOf("Frank Herbert")
        assertFalse(passt("Dune", titel = "Dune", autoren = autoren))
        assertFalse(passt("Dune.2021.Retail.EPUB", titel = "Dune", autoren = autoren))
        assertTrue(passt("Frank.Herbert.Dune.Retail.EPUB", titel = "Dune", autoren = autoren))
        assertTrue(passt("Dune - Frank Herbert", titel = "Dune: Der Wüstenplanet", autoren = autoren))
        // Mehrere tragende Wörter ohne Autorangabe im Release genügen.
        assertTrue(
            passt("Der.Wuestenplanet.Krieg.Retail.EPUB", titel = "Wuestenplanet Krieg", autoren = autoren),
        )
        // Ohne bekannten Autor bleibt nur der Titel.
        assertTrue(passt("Dune.Retail.EPUB", titel = "Dune", autoren = emptyList()))
    }

    private fun client(fixture: String) = ShelfmarkClient(
        "http://shelfmark.test",
        ShelfmarkClient.httpClient(
            MockEngine { req ->
                check(req.url.encodedPath == "/api/releases") { "Unerwarteter Aufruf ${req.url.encodedPath}" }
                respond(
                    checkNotNull(javaClass.getResource("/shelfmark/$fixture")).readText(),
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
            },
        ),
    )

    @Test
    fun waehltPassendesReleaseVorBesseremFormat() = runTest {
        val sm = client("angebote-lavoyer.json")
        // Markovik-Release ist EPUB, das richtige nur PDF: der Titel geht vor.
        assertTrue(sm.angebote("hardcover:1912990", Art.BUCH).any { it.format == "epub" && it.titel.contains("Markovik") })
        val a = checkNotNull(sm.waehlen("hardcover:1912990", Art.BUCH, null))
        assertEquals("1:https://indexer.test/details/l9", a.aufgabeId)
        assertEquals("pdf", a.angebot.format)
    }

    @Test
    fun ohnePassendesReleaseKeineAutomatischeWahl() = runTest {
        val sm = client("angebote-lavoyer-live.json")
        assertFailsWith<KeinPassendesAngebot> { sm.waehlen("hardcover:1912990", Art.BUCH, null) }
    }

    @Test
    fun manuelleWahlWirdNichtGefiltert() = runTest {
        val sm = client("angebote-lavoyer-live.json")
        val markovik = sm.angebote("hardcover:1912990", Art.BUCH).first { it.titel.contains("Markovik") }
        assertEquals(markovik.angebotId, sm.waehlen("hardcover:1912990", Art.BUCH, markovik.angebotId)?.angebot?.angebotId)
    }
}
