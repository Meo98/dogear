package app.liber.server.abs

import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.Ich
import app.liber.server.bibliothek.autorText
import app.liber.server.bibliothek.reiheText
import app.liber.server.bibliothek.zuKurz
import app.liber.shared.LiberJson
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AbsAbbildungTest {

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/abs/$name")) { "Fixture fehlt: $name" }.readText()

    private fun alleFixtureItems(): List<AbsItem> {
        val listen = listOf("items.json", "items-verwaltung.json").flatMap {
            LiberJson.decodeFromString(AbsItemListe.serializer(), fixture(it)).results
        }
        val inArbeit = LiberJson.decodeFromString(AbsInArbeit.serializer(), fixture("in-progress.json")).libraryItems
        val einzeln = listOf(
            "item-cbr.json", "item-expanded-reihen.json", "item-hoerbuch.json",
            "item-hoerbuch-expanded.json", "item-hoerbuch-ohne-kapitel.json",
        ).map { LiberJson.decodeFromString(AbsItem.serializer(), fixture(it)) }
        return listen + inArbeit + einzeln
    }

    private fun item(authorName: String?, seriesName: String?) = AbsItem(
        id = "li_x",
        media = AbsMedia(metadata = AbsMetadaten(title = "T", authorName = authorName, seriesName = seriesName)),
    )

    @Test
    fun kurzWieVorherFuerAlleFixtures() {
        val items = alleFixtureItems()
        // Jede Fixture-Datei muss mindestens ein Item beitragen.
        assert(items.size >= 10) { "zu wenige Items: ${items.size}" }
        for (it in items) {
            assertEquals(it.zuKurz(0.3), it.zuBuch().zuKurz(0.3), "Item ${it.id}")
            assertEquals(it.zuKurz(null), it.zuBuch().zuKurz(null), "Item ${it.id}")
        }
    }

    @Test
    fun autorUndReiheVerlustfrei() {
        for (autor in listOf("A, B", "  ", "", null)) {
            assertEquals(autor?.takeIf { it.isNotBlank() }, item(autor, null).zuBuch().autorText(), "Autor «$autor»")
        }
        for (reihe in listOf("Reihe #1.5, Andere", "Foo #bar", "X #", "  ", "", null)) {
            assertEquals(reihe?.takeIf { it.isNotBlank() }, item(null, reihe).zuBuch().reiheText(), "Reihe «$reihe»")
        }
        val b = item("Ada Beispiel, Max Brod", "Reihe #1.5, Andere").zuBuch()
        assertEquals(listOf("Ada Beispiel", "Max Brod"), b.autoren)
        assertEquals("Reihe", b.reihen[0].name)
        assertEquals("1.5", b.reihen[0].folge)
        assertEquals("Andere", b.reihen[1].name)
        assertNull(b.reihen[1].folge)
    }

    @Test
    fun autorMitKommaBleibtEinName() {
        // ABS verbindet Autoren mit «, »; ein Teil ohne Leerzeichen ist ein Nachname (ABS `checkIsALastName`),
        // dann gehört der nächste Teil als Vorname dazu: «Tolkien, J.R.R.» ist ein Name, unverändert.
        assertEquals(listOf("Tolkien, J.R.R."), item("Tolkien, J.R.R.", null).zuBuch().autoren)
        assertEquals(listOf("Kafka, Franz", "Brod, Max"), item("Kafka, Franz, Brod, Max", null).zuBuch().autoren)
        assertEquals(listOf("Franz Kafka", "Brod, Max"), item("Franz Kafka, Brod, Max", null).zuBuch().autoren)
        assertEquals(listOf("Franz Kafka", "Max Brod"), item("Franz Kafka, Max Brod", null).zuBuch().autoren)
        // Ein letzter Nachname ohne Vornamen bleibt allein.
        assertEquals(listOf("Franz Kafka", "Brod"), item("Franz Kafka, Brod", null).zuBuch().autoren)
        assertEquals("Tolkien, J.R.R.", item("Tolkien, J.R.R.", null).zuBuch().autorText())
    }

    @Test
    fun erweiterteAutorenlisteGehtVor() {
        // Im erweiterten Item stehen die Namen einzeln: genau diese, auch mit Komma im Namen.
        val i = AbsItem(
            id = "li_x",
            media = AbsMedia(
                metadata = AbsMetadaten(
                    title = "T", authorName = "Verlag, Inc., Ada Beispiel",
                    authors = listOf(AbsName("Verlag, Inc."), AbsName("Ada Beispiel")),
                ),
            ),
        )
        assertEquals(listOf("Verlag, Inc.", "Ada Beispiel"), i.zuBuch().autoren)
    }

    @Test
    fun buchFelderAusFixture() {
        val i = LiberJson.decodeFromString(AbsItem.serializer(), fixture("item-expanded-reihen.json"))
        val b = i.zuBuch()
        assertEquals("Die_Verwandlung", b.titel)
        assertEquals("Gregor Samsa erwacht verwandelt.", b.beschreibung)
        assertEquals(524288L, b.groesse)
        assertEquals("lib_buecher", b.gruppe)
        assertEquals("Kafka/Die_Verwandlung.epub", b.relPfad)
        assertEquals(1766650000000L, b.geaendert)
        assertEquals(listOf("Klassiker"), b.genres)
        assertEquals("/srv/medien/buecher/Kafka/Die_Verwandlung.epub", i.path)
    }

    @Test
    fun lesestandOhneItemIdNull() {
        assertNull(AbsFortschritt(libraryItemId = null, progress = 0.5).zuLesestand())
    }

    @Test
    fun lesestandAnteilEbookVorProgress() {
        val l = assertNotNull(
            AbsFortschritt(
                libraryItemId = "li_1", progress = 0.2, ebookProgress = 0.7, ebookLocation = "loc",
                currentTime = 12.5, isFinished = true, lastUpdate = 99, finishedAt = 77,
            ).zuLesestand(),
        )
        assertEquals("li_1", l.buchId)
        assertEquals(0.7, l.anteil)
        assertEquals("loc", l.locator)
        assertEquals(true, l.fertig)
        assertEquals(77L, l.fertigAm)
        assertEquals(12.5, l.sekunden)
        assertEquals(99L, l.aktualisiert)
        // ebookProgress 0 zählt nicht: dann gilt progress.
        assertEquals(0.2, AbsFortschritt(libraryItemId = "li_1", progress = 0.2, ebookProgress = 0.0).zuLesestand()!!.anteil)
    }

    @Test
    fun aufruferLaedtIchNurEinmal() = runTest {
        var aufrufe = 0
        val a = Aufrufer("TEST-TOKEN") { aufrufe++; Ich("u1", "leser1") }
        assertEquals(Ich("u1", "leser1"), a.ich())
        assertEquals(Ich("u1", "leser1"), a.ich())
        assertEquals(1, aufrufe)
    }
}
