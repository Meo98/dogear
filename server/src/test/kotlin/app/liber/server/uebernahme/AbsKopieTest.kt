package app.liber.server.uebernahme

import app.liber.server.bibliothek.KapitelZeile
import app.liber.server.bibliothek.Reihe
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Instant
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AbsKopieTest {

    private val ordner: Path = Files.createTempDirectory("liber-abs-kopie")
    private val datei: Path = ordner.resolve("absdatabase.sqlite")
    private val fx = AbsFixture(datei)

    private fun lesen(pfad: Path = datei) = AbsKopie(pfad).use { it.lesen() }

    @Test
    fun benutzerUndRechte() {
        fx.benutzer(id = "u-root", name = "admin1", typ = "root", rechte = """{"update":true,"delete":true,"upload":true}""")
        fx.benutzer(id = "u-leser1", name = "Leser1", typ = "user", aktiv = false, rechte = """{"update":true}""")

        val benutzer = lesen().benutzer.associateBy { it.id }
        val root = benutzer.getValue("u-root")
        assertEquals("admin1", root.name)
        assertEquals("root", root.typ)
        assertEquals(AbsFixture.TESTHASH, root.pash)
        assertTrue(root.aktiv)
        assertTrue(root.aendern && root.loeschen && root.hochladen)
        val leser = benutzer.getValue("u-leser1")
        assertEquals("Leser1", leser.name)
        assertEquals("user", leser.typ)
        assertFalse(leser.aktiv)
        assertTrue(leser.aendern)
        assertFalse(leser.loeschen)
        assertFalse(leser.hochladen)
    }

    @Test
    fun buchMitAutorenReihenSpuren() {
        fx.buch(
            id = "li-1",
            autoren = listOf(
                "Autorin Eins" to "2026-11-02 08:00:00.000 +00:00",
                "Autor Zwei" to "2026-11-01 08:00:00.000 +00:00",
            ),
            reihen = listOf(Triple("Testreihe", "2", AbsFixture.ZEIT)),
            audioFiles = """[
                {"index":1,"ino":"2001","metadata":{"filename":"b.mp3","relPath":"b.mp3"},"duration":60.5},
                {"index":2,"ino":"2002","exclude":true,"metadata":{"filename":"c.mp3","relPath":"c.mp3"},"duration":10},
                {"index":3,"ino":"2003","metadata":{"filename":"a.mp3","relPath":"a.mp3"},"duration":30}
            ]""",
            erstellt = "2026-10-05 12:00:00.000 +00:00",
        )

        val buch = lesen().buecher.single()
        assertEquals("li-1", buch.id)
        assertEquals("${AbsFixture.ORDNER_PFAD}/Testbuch", buch.pfad)
        assertEquals(1001L, buch.ino)
        assertFalse(buch.istDatei)
        assertFalse(buch.fehlt)
        assertEquals("Testbuch", buch.titel)
        assertEquals(listOf("Autor Zwei", "Autorin Eins"), buch.autoren)
        assertEquals(listOf("Sprecher Eins"), buch.sprecher)
        assertEquals(listOf(Reihe("Testreihe", "2")), buch.reihen)
        assertEquals("<p>Eine Beschreibung.</p>", buch.beschreibungHtml)
        assertEquals("de", buch.sprache)
        assertEquals("2020", buch.jahr)
        assertEquals(listOf("Krimi"), buch.genres)
        assertEquals(200.75, buch.dauer)
        assertEquals(listOf(0 to "b.mp3", 1 to "a.mp3"), buch.spuren.map { it.pos to it.relPfad })
        assertEquals(listOf(1, 3), buch.spuren.map { it.index })
        assertEquals(listOf(2001L, 2003L), buch.spuren.map { it.ino })
        assertEquals(listOf(60.5, 30.0), buch.spuren.map { it.dauer })
        assertEquals(
            listOf(KapitelZeile(0, 0.0, 120.5, "Kapitel 1"), KapitelZeile(1, 120.5, 200.75, "Kapitel 2")),
            buch.kapitel,
        )
        assertNull(buch.ebookFormat)
        assertEquals(Instant.parse("2026-10-05T12:00:00Z").toEpochMilli(), buch.erstellt)
    }

    @Test
    fun ebookFormatAusEbookFile() {
        fx.buch(
            id = "li-2",
            audioFiles = "[]",
            kapitel = "[]",
            ebookFile = """{"ino":"4001","metadata":{"filename":"buch.EPUB","ext":".EPUB","relPath":"buch.EPUB"},"ebookFormat":"epub"}""",
            coverPath = "/medien/hoerbuecher/Testbuch/cover.jpg",
        )

        val buch = lesen().buecher.single()
        assertEquals("epub", buch.ebookFormat)
        assertTrue(buch.spuren.isEmpty())
        assertEquals("/medien/hoerbuecher/Testbuch/cover.jpg", buch.coverDatei)
    }

    @Test
    fun fortschrittUeberExtraDataSonstMediaId() {
        fx.benutzer()
        fx.buch(id = "li-1", buchId = "b-1")
        fx.buch(id = "li-2", buchId = "b-2", relPfad = "Zweites")
        fx.fortschritt(id = "mp-1", mediaItemId = "b-1", extraData = """{"libraryItemId":"li-1","progress":0.3}""")
        fx.fortschritt(id = "mp-2", mediaItemId = "b-2", extraData = "{}")
        fx.fortschritt(id = "mp-3", mediaItemId = "b-2", extraData = null, sekunden = 5.0)

        val staende = lesen().fortschritte
        assertEquals(listOf("li-1", "li-2", "li-2"), staende.map { it.buch })
        val erster = staende.first()
        assertEquals("u-leser1", erster.benutzer)
        assertEquals(60.0, erster.sekunden)
        assertEquals(200.75, erster.dauer)
        assertEquals(0.3, erster.anteil)
        assertFalse(erster.fertig)
        assertNull(erster.fertigAm)
        assertFalse(erster.ausgeblendet)
        assertEquals(Instant.parse("2026-11-01T08:00:00Z").toEpochMilli(), erster.begonnen)
        assertEquals(Instant.parse("2026-11-02T09:30:00Z").toEpochMilli(), erster.aktualisiert)
    }

    @Test
    fun fertigUndAusgeblendet() {
        fx.benutzer()
        fx.buch()
        fx.fortschritt(fertig = true, fertigAm = "2026-11-03 07:00:00.000 +00:00", ausgeblendet = true, ebookLocation = "epubcfi(/6/4)")

        val stand = lesen().fortschritte.single()
        assertTrue(stand.fertig)
        assertEquals(Instant.parse("2026-11-03T07:00:00Z").toEpochMilli(), stand.fertigAm)
        assertTrue(stand.ausgeblendet)
        assertEquals("epubcfi(/6/4)", stand.locator)
    }

    @Test
    fun anteilEbookVorProgress() {
        fx.benutzer()
        fx.buch(id = "li-1", buchId = "b-1")
        fx.buch(id = "li-2", buchId = "b-2", relPfad = "Zweites")
        fx.fortschritt(id = "mp-1", mediaItemId = "b-1", ebookProgress = 0.4, extraData = """{"libraryItemId":"li-1","progress":0.9}""")
        fx.fortschritt(id = "mp-2", mediaItemId = "b-2", ebookProgress = 0.0, extraData = """{"libraryItemId":"li-2","progress":0.7}""")

        val anteile = lesen().fortschritte.associate { it.buch to it.anteil }
        assertEquals(0.4, anteile["li-1"])
        assertEquals(0.7, anteile["li-2"])
    }

    @Test
    fun podcastUebergangen() {
        fx.benutzer()
        fx.buch(id = "li-1", buchId = "b-1")
        fx.buch(id = "li-pod", buchId = "p-1", relPfad = "Ein Podcast", mediaType = "podcast")
        fx.fortschritt(id = "mp-1", mediaItemId = "b-1")
        fx.fortschritt(
            id = "mp-2", mediaItemId = "ep-1", mediaItemType = "podcastEpisode",
            extraData = """{"libraryItemId":"li-pod","progress":0.5}""",
        )

        val daten = lesen()
        assertEquals(listOf("li-1"), daten.buecher.map { it.id })
        assertEquals(listOf("li-1"), daten.fortschritte.map { it.buch })
    }

    @Test
    fun zeitFormate() {
        val ms = Instant.parse("2026-12-01T10:00:00.123Z").toEpochMilli()
        assertEquals(ms, sequelizeZeit("2026-12-01 10:00:00.123 +00:00"))
        assertEquals(ms - 3_600_000, sequelizeZeit("2026-12-01 10:00:00.123 +01:00"))
        assertEquals(Instant.parse("2026-12-01T10:00:00Z").toEpochMilli(), sequelizeZeit("2026-12-01 10:00:00 +00:00"))
        assertEquals(ms, sequelizeZeit(ms))
        assertEquals(ms, sequelizeZeit(ms.toString()))
        assertNull(sequelizeZeit(null))
        assertNull(sequelizeZeit("kein Datum"))
    }

    @Test
    fun zeitAlsZahlInDerKopie() {
        val ms = Instant.parse("2026-12-01T10:00:00.123Z").toEpochMilli()
        fx.benutzer()
        fx.buch()
        fx.fortschritt(erstellt = ms, aktualisiert = ms + 1000)

        val stand = lesen().fortschritte.single()
        assertEquals(ms, stand.begonnen)
        assertEquals(ms + 1000, stand.aktualisiert)
    }

    @Test
    fun tokenSpalteWirdNieGelesen() {
        fx.benutzer(token = "TOKEN-MARKER-1")
        fx.buch()
        fx.fortschritt()
        val mitToken = lesen()
        assertFalse(mitToken.toString().contains("TOKEN-MARKER-1"))

        val ohneDatei = Files.createTempDirectory("liber-abs-ohne-token").resolve("absdatabase.sqlite")
        val ohne = AbsFixture(ohneDatei, mitTokenSpalte = false)
        ohne.benutzer()
        ohne.buch()
        ohne.fortschritt()
        assertEquals(mitToken, lesen(ohneDatei))
    }

    @Test
    fun kopieBleibtUnveraendert() {
        fx.benutzer()
        fx.buch()
        fx.fortschritt()
        val hashVorher = sha256(datei)
        val listeVorher = ordner.listDirectoryEntries().map { it.name }.sorted()

        val daten = lesen()

        assertEquals(1, daten.buecher.size)
        assertEquals(hashVorher, sha256(datei))
        assertEquals(listeVorher, ordner.listDirectoryEntries().map { it.name }.sorted())
        assertEquals(listOf("absdatabase.sqlite"), listeVorher)
    }

    private fun sha256(pfad: Path): String =
        MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(pfad)).joinToString("") { "%02x".format(it) }
}
