package app.liber.server.uebernahme

import app.liber.server.Einstellungen
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.BuchZeile
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.DateiZeile
import app.liber.server.bibliothek.KapitelZeile
import app.liber.server.bibliothek.Lesestand
import app.liber.server.bibliothek.SpurZeile
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.ftsText
import app.liber.server.bibliothek.scan.Feld
import app.liber.server.fortschritt.FortschrittDb
import app.liber.server.fortschritt.weiterFolge
import app.liber.server.konten.KontenDb
import app.liber.server.konten.KontoTyp
import app.liber.server.konten.Rechte
import app.liber.shared.BuchFormat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Task 3: Abbildung der ABS-Kopie auf Liber ([anwenden]), Vergleich ([vergleichen]) und Probelauf ([probe]).
 * Liber-Seite wie in `BibliothekDbTest`, ABS-Seite mit [AbsFixture]; nur Temp-Ordner, keine echten Daten.
 */
class ProbeTest {

    private val stateDir: Path = Files.createTempDirectory("liber-probe")
    private val cacheDir: Path = Files.createDirectories(stateDir.resolve("cache"))
    private val medien: Path = Files.createDirectories(stateDir.resolve("medien"))
    private val hoerPfad: Path = Files.createDirectories(medien.resolve("hoerbuecher"))
    private val einst = Einstellungen(port = 0, absUrl = "", medienDir = medien, cacheDir = cacheDir, stateDir = stateDir)
    private val ort = UebernahmeOrt(stateDir).also {
        Files.createDirectory(it.ordner, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        Files.setPosixFilePermissions(it.ordner, PosixFilePermissions.fromString("rwx------"))
    }
    private val fx = AbsFixture(ort.kopie)
    private val jetzt = 1_800_000_000_000L
    private val uhr = { jetzt }

    private val anfrage = AnfrageDb(stateDir.resolve("liber.db"))
    private val bib = BibliothekDb(anfrage)
    private val konten = KontenDb(anfrage, uhr)
    private val fdb = FortschrittDb(anfrage)
    private val wurzel = bib.wurzel(hoerPfad, WurzelArt.HOERBUECHER)

    @AfterTest
    fun zu() = anfrage.close()

    private val standardKapitel = listOf(KapitelZeile(0, 0.0, 120.5, "Kapitel 1"), KapitelZeile(1, 120.5, 200.75, "Kapitel 2"))
    private val standardSpuren = listOf(Triple("01.mp3", 3001L, 120.5), Triple("02.mp3", 3002L, 80.25))

    /** Ein Hörbuch in Liber, wie es der Scanner zu [AbsFixture.buch] (Vorgaben) geschrieben hätte. */
    private fun liberBuch(
        id: String = "li-1",
        relPfad: String = "Testbuch",
        titel: String = "Testbuch",
        isbn: String? = null,
        ino: Long? = 1001,
        spuren: List<Triple<String, Long?, Double>> = standardSpuren,
        kapitel: List<KapitelZeile> = standardKapitel,
        absIdOffen: Boolean = false,
        absIdGeprueft: Boolean = false,
        dauer: Double? = 200.75,
    ): BuchZeile {
        val b = Buch(
            id = id, titel = titel, untertitel = null, autoren = listOf("Autorin Eins"), sprecher = listOf("Sprecher Eins"),
            reihen = emptyList(), format = BuchFormat.HOERBUCH, hinzugefuegt = 1000, geaendert = 1000, dauer = dauer,
            groesse = 1000, beschreibung = "Eine Beschreibung.", isbn = isbn, genres = listOf("Krimi"),
            gruppe = wurzel.id.toString(), relPfad = relPfad, fehlt = false, ungueltig = false,
        )
        val z = BuchZeile(
            buch = b, wurzelId = wurzel.id, istDatei = false, dev = 1, ino = ino, fingerprint = null,
            beschreibungHtml = "<p>Eine Beschreibung.</p>", asin = null, sprache = "de", verlag = null, jahr = "2020",
            tags = emptyList(), cover = null, coverHash = null, gescannt = 1000, fehltSeit = null, vonHand = emptySet(),
            absIdOffen = absIdOffen, absIdGeprueft = absIdGeprueft,
        )
        var start = 0.0
        val spurZeilen = spuren.mapIndexed { i, (datei, _, d) -> SpurZeile(i, datei, start, d, "audio/mpeg").also { start += d } }
        val dateien = spuren.map { (datei, dIno, _) -> DateiZeile(datei, 1, dIno, 100, 1, "audio") }
        bib.speichern(z, dateien, spurZeilen, kapitel, ftsText(b))
        return z
    }

    private fun admin() = fx.benutzer(id = "u-root", name = "admin1", typ = "root", rechte = """{"update":true,"delete":true,"upload":true}""")

    private fun daten() = AbsKopie(ort.kopie).use { it.lesen() }

    private fun anwendenHier(): List<Abweichung> =
        anwenden(daten(), anfrage, bib.wurzeln(), CoverAblage(stateDir, cacheDir), ort.coverKopie, uhr)

    private fun befehl(vararg args: String): Pair<Int, String> {
        val aus = ByteArrayOutputStream()
        val code = uebernahmeBefehl(
            args.toList(), einst, PrintStream(aus, true, Charsets.UTF_8), uhr,
            fehler = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
        )
        return code to aus.toString(Charsets.UTF_8)
    }

    private fun List<Abweichung>.mit(art: Art, feld: String) = filter { it.art == art && it.feld == feld }

    private fun sha(p: Path): String = MessageDigest.getInstance("SHA-256").digest(p.readBytes()).joinToString("") { "%02x".format(it) }

    /** Alle Dateien unter [p] mit sha256 (relativer Pfad → Hash); leer, wenn [p] fehlt. */
    private fun baum(p: Path): Map<String, String> =
        if (!Files.exists(p)) emptyMap() else Files.walk(p).use { s ->
            s.filter { it.isRegularFile() }.toList().associate { p.relativize(it).toString() to sha(it) }
        }

    private fun liberDateien(): Map<String, String> =
        stateDir.listDirectoryEntries("liber.db*").associate { it.name to sha(it) }

    // --- Probelauf schreibt nichts (Entscheid 4, F6) ---

    @Test
    fun probeSchreibtNichts() {
        admin()
        fx.benutzer()
        fx.buch(id = "li-1", titel = "ABS-Titel", coverPath = "/abs/metadata/items/li-1/cover.png")
        fx.buch(id = "li-2", relPfad = "Zweites", pfad = hoerPfad.resolve("Zweites").toString(), ino = "2222")
        fx.fortschritt(benutzer = "u-leser1")
        Files.createDirectories(ort.coverKopie.resolve("li-1"))
        Files.write(ort.coverKopie.resolve("li-1").resolve("cover.png"), TestMedien.pngBytes(30, 40))
        liberBuch(titel = "Liber-Titel")
        liberBuch(id = "eigen-2", relPfad = "Zweites", ino = 9999, absIdOffen = true)
        // Echte Originale und Vorschauen, die der Probelauf nicht anfassen darf.
        Files.createDirectories(stateDir.resolve("cover/li-1"))
        Files.write(stateDir.resolve("cover/li-1/extrahiert.png"), TestMedien.pngBytes(10, 10))
        Files.createDirectories(stateDir.resolve("cover/eigen-2"))
        Files.write(stateDir.resolve("cover/eigen-2/extrahiert.png"), TestMedien.pngBytes(11, 11))
        Files.createDirectories(cacheDir.resolve("cover/li-1"))
        Files.write(cacheDir.resolve("cover/li-1/0123456789abcdef-400.jpg"), byteArrayOf(1, 2, 3))
        anfrage.close()

        val dbVor = liberDateien()
        val coverVor = baum(stateDir.resolve("cover"))
        val cacheVor = baum(cacheDir.resolve("cover"))
        val kopieVor = sha(ort.kopie)
        val kopieCoverVor = baum(ort.coverKopie)

        val b = probe(ort, einst, uhr)

        // Der Probelauf hat wirklich abgebildet: Titel übernommen, eigenes Buch auf die ABS-ID umgeschlüsselt.
        assertFalse(b.echt)
        assertTrue(b.abweichungen.mit(Art.UEBERNOMMEN, Feld.TITEL).isNotEmpty(), b.alsText())
        assertTrue(b.abweichungen.mit(Art.UEBERNOMMEN, Feld.COVER).isNotEmpty(), b.alsText())
        assertEquals(1, b.umgeschluesselt, b.alsText())
        assertEquals(dbVor, liberDateien())
        assertEquals(coverVor, baum(stateDir.resolve("cover")))
        assertEquals(cacheVor, baum(cacheDir.resolve("cover")))
        assertEquals(kopieVor, sha(ort.kopie))
        assertEquals(kopieCoverVor, baum(ort.coverKopie))
        assertEquals(setOf("absdatabase.sqlite", "cover"), ort.ordner.listDirectoryEntries().map { it.name }.toSet())
    }

    // --- Gleicher Bestand ---

    @Test
    fun gleicherBestandOhneAbweichung() {
        admin()
        fx.buch()
        fx.fortschritt(benutzer = "u-root")
        liberBuch()

        // Erster Lauf auf Libers eigener DB: Liber stimmt schon, neu sind nur Konto und Fortschritt.
        val erster = anwendenHier()
        assertEquals(setOf("konto", "fortschritt"), erster.map { it.feld }.toSet(), erster.toString())

        val b = probe(ort, einst, uhr)
        assertEquals(emptyList<Abweichung>(), b.abweichungen, b.alsText())
        assertTrue(b.weiterGleich)
        assertFalse(b.blockiert)
        assertEquals(1, b.zugeordnet)
        assertEquals(1, b.benutzer)
        assertEquals(1, b.fortschritte)
        assertEquals(Ausgang.OK, befehl("--probe").first)
        assertEquals(Ausgang.OK, befehl("--probe", "--json").first)
    }

    // --- Metadaten (Entscheid 8, F9, F11) ---

    @Test
    fun metadatenAbsGewinntUndSperrt() {
        admin()
        fx.buch(titel = "ABS-Titel", isbn = null, beschreibung = "<p>Neu\u0000 aus <b>ABS</b>.</p>", erstellt = "2026-10-05 12:00:00.000 +00:00")
        liberBuch(titel = "Liber-Titel", isbn = "9783000000000")

        val abw = anwendenHier()

        val z = assertNotNull(bib.zeile("li-1"))
        assertEquals("ABS-Titel", z.buch.titel)
        assertTrue(Feld.TITEL in z.vonHand)
        val titel = abw.mit(Art.UEBERNOMMEN, Feld.TITEL).single()
        assertEquals("ABS-Titel", titel.abs)
        assertEquals("Liber-Titel", titel.liber)
        assertEquals("hoerbuecher/Testbuch", titel.wo)
        // Leeres ABS-Feld: Liber bleibt, nicht gesperrt.
        assertEquals("9783000000000", z.buch.isbn)
        assertFalse(Feld.ISBN in z.vonHand)
        assertTrue(abw.mit(Art.UEBERNOMMEN, Feld.ISBN).isEmpty())
        // Beschreibung bereinigt (NUL weg) über zusammenfuehren, Text und HTML.
        assertEquals("Neu aus ABS.", z.buch.beschreibung)
        assertEquals("<p>Neu aus <b>ABS</b>.</p>", z.beschreibungHtml)
        assertTrue(Feld.BESCHREIBUNG in z.vonHand)
        // F9: hinzugefuegt = createdAt, ohne Sperre.
        assertEquals(sequelizeZeit("2026-10-05 12:00:00.000 +00:00"), z.buch.hinzugefuegt)
        assertFalse("hinzugefuegt" in z.vonHand)
    }

    // --- Spurfolge (Entscheid 10, Review Focus 1) ---

    @Test
    fun spurFolgeNachAbs() {
        admin()
        fx.buch(
            audioFiles = """[
                {"index":1,"ino":"2002","metadata":{"filename":"b.mp3","relPath":"b.mp3"},"duration":30},
                {"index":2,"ino":"2001","metadata":{"filename":"a.mp3","relPath":"a.mp3"},"duration":60}
            ]""",
            kapitel = """[{"id":0,"start":0,"end":30,"title":"Kapitel B"},{"id":1,"start":30,"end":90,"title":"Kapitel A"}]""",
            dauer = 90.0,
        )
        liberBuch(
            spuren = listOf(Triple("a.mp3", 2001L, 60.0), Triple("b.mp3", 2002L, 30.0)),
            kapitel = listOf(KapitelZeile(0, 0.0, 60.0, "a"), KapitelZeile(1, 60.0, 90.0, "b")),
            dauer = 90.0,
        )

        val abw = anwendenHier()

        val folge = abw.mit(Art.UEBERNOMMEN, "spurfolge").single()
        assertEquals("b.mp3, a.mp3", folge.abs)
        assertEquals("a.mp3, b.mp3", folge.liber)
        val spuren = bib.spuren("li-1")
        assertEquals("b.mp3", spuren[0].datei)
        assertEquals("a.mp3", spuren[1].datei)
        assertEquals(listOf(0, 1), spuren.map { it.idx })
        assertEquals(30.0, spuren[1].start)
        assertEquals("audio/mpeg", spuren[0].mime)
        assertEquals(listOf(KapitelZeile(0, 0.0, 30.0, "Kapitel B"), KapitelZeile(1, 30.0, 90.0, "Kapitel A")), bib.kapitel("li-1"))
        // Nach dem Anwenden stimmt der Vergleich.
        assertEquals(emptyList<Abweichung>(), vergleichen(daten(), anfrage, bib.wurzeln()).filter { it.feld.startsWith("spur") || it.feld.startsWith("kapitel") })
    }

    @Test
    fun ausgeschlosseneDateiZaehltNicht() {
        admin()
        val dreiMitAusschluss = """[
            {"index":1,"ino":"5001","metadata":{"filename":"a.mp3","relPath":"a.mp3"},"duration":60},
            {"index":2,"ino":"5002","metadata":{"filename":"b.mp3","relPath":"b.mp3"},"duration":30},
            {"index":3,"ino":"5003","exclude":true,"metadata":{"filename":"c.mp3","relPath":"c.mp3"},"duration":10}
        ]"""
        fx.buch(id = "li-1", audioFiles = dreiMitAusschluss, kapitel = "[]", dauer = 90.0)
        fx.buch(id = "li-2", relPfad = "Zwei", audioFiles = dreiMitAusschluss, kapitel = "[]", dauer = 90.0)
        liberBuch(id = "li-1", spuren = listOf(Triple("a.mp3", 5001L, 60.0), Triple("b.mp3", 5002L, 30.0)), kapitel = emptyList(), dauer = 90.0)
        liberBuch(
            id = "li-2", relPfad = "Zwei",
            spuren = listOf(Triple("a.mp3", 5001L, 60.0), Triple("b.mp3", 5002L, 30.0), Triple("c.mp3", 5003L, 10.0)),
            kapitel = emptyList(), dauer = 90.0,
        )

        val b = probe(ort, einst, uhr)

        assertTrue(b.abweichungen.none { it.wo == "hoerbuecher/Testbuch" && it.feld.startsWith("spur") }, b.alsText())
        val block = b.abweichungen.mit(Art.BLOCKIERT, "spuren").single()
        assertEquals("hoerbuecher/Zwei", block.wo)
        assertEquals("2", block.abs)
        assertEquals("3", block.liber)
        assertTrue(b.blockiert)
        assertEquals(Ausgang.ABWEICHUNG, befehl("--probe").first)
    }

    // --- Rot-Nachweis des Vergleichs (Spec Übernahme 5) ---

    @Test
    fun verfaelschteSpurdauerRot() {
        admin()
        fx.buch(
            audioFiles = """[
                {"index":1,"ino":"3001","metadata":{"filename":"01.mp3","relPath":"01.mp3"},"duration":130},
                {"index":2,"ino":"3002","metadata":{"filename":"02.mp3","relPath":"02.mp3"},"duration":80.25}
            ]""",
            kapitel = "[]",
            dauer = 210.25,
        )
        liberBuch(spuren = listOf(Triple("01.mp3", 3001L, 100.0), Triple("02.mp3", 3002L, 80.25)), kapitel = emptyList(), dauer = 210.25)

        val b = probe(ort, einst, uhr)

        val h = b.abweichungen.mit(Art.HINWEIS, "spurdauer[0]").single()
        assertTrue(h.abs!!.contains("130"), h.toString())
        assertTrue(h.liber!!.contains("100"), h.toString())
        assertTrue(b.abweichungen.mit(Art.HINWEIS, "spurdauer[1]").isEmpty(), b.alsText())
        assertFalse(b.blockiert)
    }

    @Test
    fun verfaelschterLocatorRot() {
        admin()
        val absZeit = "2026-11-02 09:30:00.000 +00:00"
        val t = assertNotNull(sequelizeZeit(absZeit))
        for ((i, id) in listOf("li-1", "li-2", "li-3").withIndex()) {
            fx.buch(id = id, relPfad = "Buch$i")
            liberBuch(id = id, relPfad = "Buch$i")
            fx.fortschritt(
                id = "mp-$i", benutzer = "u-root", mediaItemId = "b-$id", ebookLocation = "abs-ort",
                extraData = """{"libraryItemId":"$id","progress":0.3}""", aktualisiert = absZeit,
            )
        }
        // Konto wie in ABS, damit Liber eigene Stände haben kann.
        konten.uebernehmen("u-root", "admin1", AbsFixture.TESTHASH, KontoTyp.ADMIN, Rechte.ALLE, aktiv = true)
        fun liberStand(buch: String, aktualisiert: Long) =
            fdb.aendern("u-root", buch, null) { Lesestand(buch, 0.3, "liber-ort", false, null, 60.0, aktualisiert) }
        liberStand("li-1", t + 1000) // Liber neuer
        liberStand("li-2", t - 1000) // ABS neuer
        liberStand("li-3", t) // Gleichstand: ABS gewinnt

        val b = probe(ort, einst, uhr)

        val behalten = b.abweichungen.mit(Art.BEHALTEN, "locator")
        assertEquals(listOf("admin1: hoerbuecher/Buch0"), behalten.map { it.wo }, b.alsText())
        assertEquals("abs-ort", behalten.single().abs)
        assertEquals("liber-ort", behalten.single().liber)
        val uebernommen = b.abweichungen.mit(Art.UEBERNOMMEN, "locator")
        assertEquals(setOf("admin1: hoerbuecher/Buch1", "admin1: hoerbuecher/Buch2"), uebernommen.map { it.wo }.toSet(), b.alsText())

        // In Libers eigener DB nach dem Anwenden: Gleichstand → ABS-Wert.
        anwendenHier()
        assertEquals("liber-ort", fdb.von("u-root", "li-1")?.locator)
        assertEquals("abs-ort", fdb.von("u-root", "li-2")?.locator)
        assertEquals("abs-ort", fdb.von("u-root", "li-3")?.locator)
        // Zweiter Lauf: nichts mehr zu übernehmen (F14); der neuere Liber-Stand bleibt und steht wieder im Bericht.
        assertEquals(listOf(Art.BEHALTEN to "locator"), anwendenHier().map { it.art to it.feld })
    }

    // --- Blockierende Befunde ---

    @Test
    fun buchOhneGegenstueckBlockiert() {
        admin()
        fx.buch(id = "li-9", relPfad = "Nirgends", ino = "9090")

        val b = probe(ort, einst, uhr)

        val block = b.abweichungen.mit(Art.BLOCKIERT, "buch").single()
        assertFalse(block.wo.contains(AbsFixture.ORDNER_PFAD), block.wo)
        assertTrue(b.blockiert)
        assertEquals(0, b.zugeordnet)
        assertEquals(Ausgang.ABWEICHUNG, befehl("--probe").first)
    }

    /** Fix-Welle J1: `--json` trägt das Feld `blockiert` ausdrücklich, ob wahr oder falsch. */
    @Test
    fun jsonNenntBlockiert() {
        admin()
        assertEquals(JsonPrimitive(false), Json.parseToJsonElement(befehl("--probe", "--json").second).jsonObject["blockiert"])
        fx.buch(id = "li-9", relPfad = "Nirgends", ino = "9090")
        val (code, json) = befehl("--probe", "--json")
        assertEquals(Ausgang.ABWEICHUNG, code)
        assertEquals(JsonPrimitive(true), Json.parseToJsonElement(json).jsonObject["blockiert"])
    }

    @Test
    fun rootOhnePasswortBlockiert() {
        fx.benutzer(id = "u-root", name = "admin1", typ = "root", pash = null)
        fx.benutzer(id = "u-leser1", name = "leser1", pash = "kaputt")

        val b = probe(ort, einst, uhr)

        val block = b.abweichungen.mit(Art.BLOCKIERT, "passwort")
        assertEquals(setOf("admin1", "leser1"), block.map { it.wo }.toSet(), b.alsText())
        assertTrue(block.all { it.abs!!.contains("in ABS zuerst ein Passwort setzen") })
        assertTrue(b.blockiert)
        assertEquals(0, b.benutzer)
    }

    @Test
    fun ohneAktivenAdminBlockiert() {
        fx.benutzer(id = "u-root", name = "admin1", typ = "root", aktiv = false)
        fx.benutzer(id = "u-leser1", name = "leser1", typ = "user")

        val b = probe(ort, einst, uhr)

        assertEquals(1, b.abweichungen.mit(Art.BLOCKIERT, "admin").size, b.alsText())
        assertTrue(b.blockiert)
        assertEquals(0, b.benutzer)
    }

    @Test
    fun nameSchonVergebenBlockiert() {
        admin()
        fx.benutzer(id = "u-leser1", name = "leser1")
        konten.anlegen("Leser1", AbsFixture.TESTHASH, KontoTyp.NORMAL, Rechte.KEINE, id = "liber-eigen")

        val b = probe(ort, einst, uhr)

        val block = b.abweichungen.mit(Art.BLOCKIERT, "name").single()
        assertEquals("leser1", block.wo)
        assertTrue(b.blockiert)
        assertEquals(1, b.benutzer, "admin1 wird trotzdem abgebildet")
    }

    // --- Zuordnung der Bücher (Entscheid 7, F8, F13) ---

    @Test
    fun zuordnungUeberPfadUndIno() {
        admin()
        fx.buch(id = "li-1", relPfad = "Testbuch", pfad = hoerPfad.resolve("Testbuch").toString(), ino = "1001")
        fx.buch(id = "li-2", relPfad = "Umbenannt", pfad = hoerPfad.resolve("Umbenannt").toString(), ino = "4242")
        fx.fortschritt(benutzer = "u-root", mediaItemId = "b-li-1", extraData = """{"libraryItemId":"li-1","progress":0.3}""")
        liberBuch(id = "eigen-1", relPfad = "Testbuch", ino = 7777, absIdOffen = true)
        // Gegen ABS geprüfte eigene ID (abs_id_offen = 2): die Übernahme schlüsselt sie trotzdem um (F8).
        liberBuch(id = "eigen-2", relPfad = "Anders", ino = 4242, absIdOffen = true, absIdGeprueft = true)
        Files.createDirectories(stateDir.resolve("cover/eigen-1"))
        Files.write(stateDir.resolve("cover/eigen-1/extrahiert.png"), TestMedien.pngBytes(12, 12))

        val b = probe(ort, einst, uhr)
        assertEquals(2, b.umgeschluesselt, b.alsText())
        assertEquals(2, b.zugeordnet)
        assertFalse(b.blockiert, b.alsText())
        val ids = b.abweichungen.mit(Art.UEBERNOMMEN, "id").associate { it.liber to it.abs }
        assertEquals(mapOf<String?, String?>("eigen-1" to "li-1", "eigen-2" to "li-2"), ids)

        anwendenHier()
        assertNull(bib.zeile("eigen-1"))
        assertNotNull(bib.zeile("li-1"))
        assertNotNull(bib.zeile("li-2"))
        assertNotNull(fdb.von("u-root", "li-1"), "ABS-Fortschritt hängt an der ABS-ID")
        // Cover-Ordner zieht mit (gleiche Reihenfolge wie der Scanner).
        assertTrue(Files.exists(stateDir.resolve("cover/li-1/extrahiert.png")))
        assertFalse(Files.exists(stateDir.resolve("cover/eigen-1")))
    }

    @Test
    fun zuordnungMitLokalemFortschrittBlockiert() {
        admin()
        fx.buch(id = "li-1", relPfad = "Testbuch", pfad = hoerPfad.resolve("Testbuch").toString(), ino = "1001")
        liberBuch(id = "eigen-1", relPfad = "Testbuch", ino = 7777, absIdOffen = true)
        bib.lokalSetzen("u-root", Lesestand("eigen-1", 0.5, null, false, null, 10.0, 5))

        val b = probe(ort, einst, uhr)

        val block = b.abweichungen.mit(Art.BLOCKIERT, "umschluesseln").single()
        assertTrue(block.abs!!.contains("li-1"), block.toString())
        assertTrue(b.blockiert)
        assertEquals(0, b.umgeschluesselt)
    }

    /**
     * Controller-Ruling (Task-3-Review): Ein Buch, das ABS als fehlend führt und das Liber nicht hat, ist ein Hinweis,
     * kein Block. Sein Fortschritt geht nicht über, steht aber je Benutzer im Bericht (Titel, ID, Position; kein Pfad).
     */
    @Test
    fun fehlendesAbsBuchOhneGegenstueckIstHinweis() {
        admin()
        fx.benutzer()
        fx.buch(id = "li-9", relPfad = "Verschwunden", ino = "9090", fehlt = true, titel = "Verschwundenes Buch")
        fx.fortschritt(id = "mp-1", benutzer = "u-root", mediaItemId = "b-li-9", sekunden = 75.0, extraData = """{"libraryItemId":"li-9","progress":0.4}""")
        fx.fortschritt(id = "mp-2", benutzer = "u-leser1", mediaItemId = "b-li-9", sekunden = 12.0, extraData = """{"libraryItemId":"li-9","progress":0.1}""")

        val b = probe(ort, einst, uhr)

        assertFalse(b.blockiert, b.alsText())
        assertTrue(b.abweichungen.none { it.art == Art.BLOCKIERT }, b.alsText())
        assertEquals(1, b.abweichungen.mit(Art.HINWEIS, "buch").size, b.alsText())
        val staende = b.abweichungen.mit(Art.HINWEIS, "fortschritt")
        assertEquals(setOf("admin1", "leser1"), staende.map { it.wo }.toSet(), b.alsText())
        val root = staende.single { it.wo == "admin1" }
        assertTrue(root.abs!!.contains("Verschwundenes Buch") && root.abs!!.contains("li-9"), root.toString())
        assertTrue(root.abs!!.contains("Anteil 0.400") && root.abs!!.contains("75.0 s"), root.toString())
        for (a in staende) {
            assertFalse(a.abs!!.contains(AbsFixture.ORDNER_PFAD), a.toString())
            assertFalse(a.abs!!.contains("Verschwunden/"), a.toString())
        }
        assertEquals(Ausgang.OK, befehl("--probe").first)
    }

    // --- Benutzer (Entscheid 5) ---

    @Test
    fun benutzerAbbildung() {
        admin()
        fx.benutzer(id = "u-leser1", name = "Leser1", typ = "user", rechte = """{"update":true,"delete":false,"upload":false}""")
        fx.benutzer(id = "u-leser2", name = "leser2", typ = "guest", rechte = """{"update":true,"delete":true,"upload":true}""")
        fx.benutzer(id = "u-leser3", name = "leser3", typ = "user", aktiv = false)

        val abw = anwendenHier()

        assertFalse(abw.any { it.art == Art.BLOCKIERT }, abw.toString())
        val root = assertNotNull(konten.nachId("u-root"))
        assertEquals(KontoTyp.ADMIN, root.typ)
        assertTrue(root.aktiv)
        val leser = assertNotNull(konten.nachId("u-leser1"))
        assertEquals("Leser1", leser.name)
        assertEquals(KontoTyp.NORMAL, leser.typ)
        assertTrue(leser.darfAendern)
        assertFalse(leser.darfLoeschen || leser.darfHochladen)
        val gast = assertNotNull(konten.nachId("u-leser2"))
        assertEquals(KontoTyp.NORMAL, gast.typ)
        assertEquals(Rechte.KEINE, Rechte(false, gast.darfAendern, gast.darfLoeschen, gast.darfHochladen))
        assertFalse(assertNotNull(konten.nachId("u-leser3")).aktiv)
        assertEquals(AbsFixture.TESTHASH, konten.nachName("leser1")?.second)
        assertEquals(4, abw.mit(Art.UEBERNOMMEN, "konto").size)
    }

    // --- «Weiter» (Entscheid 11, 12; F12) ---

    @Test
    fun weiterWieAbs() {
        admin()
        for ((i, id) in listOf("li-1", "li-2", "li-3", "li-4").withIndex()) {
            fx.buch(id = id, relPfad = "Buch$i")
            liberBuch(id = id, relPfad = "Buch$i")
        }
        listOf("li-1" to "2026-11-02 09:00:00.000 +00:00", "li-3" to "2026-11-02 10:00:00.000 +00:00", "li-2" to "2026-11-02 11:00:00.000 +00:00")
            .forEachIndexed { i, (id, zeit) ->
                fx.fortschritt(
                    id = "mp-$i", benutzer = "u-root", mediaItemId = "b-$id",
                    extraData = """{"libraryItemId":"$id","progress":0.3}""", aktualisiert = zeit,
                )
            }

        val b = probe(ort, einst, uhr)
        assertTrue(b.weiterGleich, b.alsText())
        assertTrue(b.abweichungen.none { it.feld == "weiter" }, b.alsText())

        anwendenHier()
        assertEquals(listOf("li-2", "li-3", "li-1"), weiterFolge(fdb.alle("u-root"), bib.zeilen().map { it.buch.id }.toSet()))

        // Ein ausgeblendeter, unfertiger Stand: in ABS nicht unter «Weiter», in Liber schon.
        fx.fortschritt(
            id = "mp-9", benutzer = "u-root", mediaItemId = "b-li-4", ausgeblendet = true,
            extraData = """{"libraryItemId":"li-4","progress":0.1}""", aktualisiert = "2026-11-03 08:00:00.000 +00:00",
        )
        val b2 = probe(ort, einst, uhr)
        assertEquals(1, b2.abweichungen.mit(Art.HINWEIS, "ausgeblendet").size, b2.alsText())
        assertEquals(1, b2.abweichungen.mit(Art.HINWEIS, "weiter").size, b2.alsText())
        assertFalse(b2.weiterGleich)
        assertFalse(b2.blockiert)
    }

    // --- Bericht ohne Geheimnisse (Review Focus 5) ---

    @Test
    fun berichtOhneHashUndToken() {
        fx.benutzer(id = "u-root", name = "admin1", typ = "root", token = "TOKEN-MARKER-1")
        fx.benutzer(id = "u-leser1", name = "leser1", token = "TOKEN-MARKER-1", pash = "PASH-MARKER-1")
        fx.buch(id = "li-1", titel = "ABS-Titel", coverPath = "/abs/metadata/items/li-1/fehlt.jpg")
        fx.buch(id = "li-9", relPfad = "Nirgends", ino = "9090")
        fx.fortschritt(benutzer = "u-root")
        fx.fortschritt(id = "mp-2", benutzer = "u-root", extraData = """{"libraryItemId":"li-weg","progress":0.3}""")
        // Ohne libraryItemId und ohne passendes Medium: fällt beim Lesen weg, der Bericht zählt ihn.
        fx.fortschritt(id = "mp-3", benutzer = "u-root", mediaItemId = "b-weg", extraData = null)
        liberBuch(titel = "Liber-Titel")
        liberBuch(id = "nur-liber", relPfad = "Eigenes")

        val b = probe(ort, einst, uhr)
        val (_, text) = befehl("--probe")
        val (_, json) = befehl("--probe", "--json")

        assertTrue(b.abweichungen.isNotEmpty())
        assertTrue(json.trimStart().startsWith("{"), json)
        for (ausgabe in listOf(b.alsText(), text, json)) {
            assertFalse(ausgabe.contains("\$2a\$"), ausgabe)
            assertFalse(ausgabe.contains("TOKEN-MARKER-1"), ausgabe)
            assertFalse(ausgabe.contains("PASH-MARKER-1"), ausgabe)
            assertFalse(ausgabe.contains(stateDir.toString()), ausgabe)
            assertFalse(ausgabe.contains(hoerPfad.toString()), ausgabe)
            assertFalse(ausgabe.contains(AbsFixture.ORDNER_PFAD), ausgabe)
            assertFalse(ausgabe.contains("/abs/metadata"), ausgabe)
        }
        // Die Hinweise aus dem Bericht stehen drin: fehlendes Cover, Fortschritt ohne Buch, nur in Liber.
        assertEquals(1, b.abweichungen.mit(Art.HINWEIS, Feld.COVER).size, b.alsText())
        assertEquals(2, b.abweichungen.mit(Art.HINWEIS, "fortschritt").size, b.alsText())
        assertEquals("hoerbuecher/Eigenes", b.abweichungen.mit(Art.HINWEIS, "nur in Liber").single().wo)
    }
}
