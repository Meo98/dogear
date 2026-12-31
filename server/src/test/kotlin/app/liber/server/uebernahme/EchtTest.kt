package app.liber.server.uebernahme

import app.liber.server.Dienstsperre
import app.liber.server.Einstellungen
import app.liber.server.ServerHttp
import app.liber.server.ServerTeile
import app.liber.server.abs.AbsClient
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.BuchZeile
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.DateiZeile
import app.liber.server.bibliothek.KapitelZeile
import app.liber.server.bibliothek.SpurZeile
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.Werkzeuge
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.braucht
import app.liber.server.bibliothek.ftsText
import app.liber.server.bibliothek.lesen.Extraktion
import app.liber.server.bibliothek.scan.Feld
import app.liber.server.bibliothek.scan.Scanner
import app.liber.server.fortschritt.FortschrittDb
import app.liber.server.konten.KontenDb
import app.liber.server.liber
import app.liber.server.quelle.ShelfmarkClient
import app.liber.server.serverTeileBauen
import app.liber.server.verwaltung.CoverVorschau
import app.liber.server.verwaltung.anbieter.anbieterHttp
import app.liber.server.vorschlag.OpenLibraryQuelle
import app.liber.shared.AnmeldeAntwort
import app.liber.shared.BuchFormat
import app.liber.shared.LiberJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.sql.DriverManager
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Task 4: echter Lauf ([echt]) mit Vorher-Stand, Protokoll und Rückkehr bei Fehler (Entscheid 13, F7, F19, F20).
 * Liber-Seite in Temp-Ordnern, ABS-Seite nur als [AbsFixture]; kein ABS-Aufruf (die Ktor-Tests laufen unter
 * `nativ`+`eigen`, der ABS-Client ist ein Mock, der jeden Aufruf zählt).
 */
class EchtTest {

    private val stateDir: Path = Files.createTempDirectory("liber-echt")
    private val cacheDir: Path = Files.createDirectories(stateDir.resolve("cache"))
    private val medien: Path = Files.createDirectories(stateDir.resolve("medien"))
    private val hoerPfad: Path = Files.createDirectories(medien.resolve("hoerbuecher"))
    private val einst = Einstellungen(port = 0, absUrl = "", medienDir = medien, cacheDir = cacheDir, stateDir = stateDir)
    private val ort = UebernahmeOrt(stateDir).also {
        Files.createDirectory(it.ordner, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        Files.setPosixFilePermissions(it.ordner, PosixFilePermissions.fromString("rwx------"))
    }
    private val fx = AbsFixture(ort.kopie)
    private val liberDb: Path = stateDir.resolve("liber.db")

    /** Uhr, die die Tests weiterstellen (je Lauf ein eigener Stempel). 1_800_000_000_000 = 2027-01-15T08:00:00Z. */
    private var jetzt = 1_800_000_000_000L
    private val uhr = { jetzt }

    private val gebaut = mutableListOf<ServerTeile>()

    @AfterTest
    fun aufraeumen() {
        for (t in gebaut) {
            t.abgleich?.stoppen()
            t.nativ?.stoppen()
            t.anfragen?.close()
        }
        stateDir.toFile().deleteRecursively()
    }

    private fun <T> mitDb(block: (AnfrageDb) -> T): T = AnfrageDb(liberDb).use(block)

    private val standardSpuren = listOf(Triple("01.mp3", 3001L, 120.5), Triple("02.mp3", 3002L, 80.25))

    /** Ein Hörbuch in Liber, wie es der Scanner zu [AbsFixture.buch] (Vorgaben) geschrieben hätte. */
    private fun liberBuch(
        db: AnfrageDb,
        id: String = "li-1",
        relPfad: String = "Testbuch",
        titel: String = "Testbuch",
        ino: Long? = 1001,
        absIdOffen: Boolean = false,
    ) {
        val bib = BibliothekDb(db)
        val wurzel = bib.wurzel(hoerPfad, WurzelArt.HOERBUECHER)
        val b = Buch(
            id = id, titel = titel, untertitel = null, autoren = listOf("Autorin Eins"), sprecher = listOf("Sprecher Eins"),
            reihen = emptyList(), format = BuchFormat.HOERBUCH, hinzugefuegt = 1000, geaendert = 1000, dauer = 200.75,
            groesse = 1000, beschreibung = "Eine Beschreibung.", isbn = null, genres = listOf("Krimi"),
            gruppe = wurzel.id.toString(), relPfad = relPfad, fehlt = false, ungueltig = false,
        )
        val z = BuchZeile(
            buch = b, wurzelId = wurzel.id, istDatei = false, dev = 1, ino = ino, fingerprint = null,
            beschreibungHtml = "<p>Eine Beschreibung.</p>", asin = null, sprache = "de", verlag = null, jahr = "2020",
            tags = emptyList(), cover = null, coverHash = null, gescannt = 1000, fehltSeit = null, vonHand = emptySet(),
            absIdOffen = absIdOffen, absIdGeprueft = false,
        )
        var start = 0.0
        val spuren = standardSpuren.mapIndexed { i, (datei, _, d) -> SpurZeile(i, datei, start, d, "audio/mpeg").also { start += d } }
        val dateien = standardSpuren.map { (datei, dIno, _) -> DateiZeile(datei, 1, dIno, 100, 1, "audio") }
        val kapitel = listOf(KapitelZeile(0, 0.0, 120.5, "Kapitel 1"), KapitelZeile(1, 120.5, 200.75, "Kapitel 2"))
        bib.speichern(z, dateien, spuren, kapitel, ftsText(b))
    }

    private fun admin() = fx.benutzer(id = "u-root", name = "admin1", typ = "root", rechte = """{"update":true,"delete":true,"upload":true}""")

    private val fehler = ByteArrayOutputStream()

    private fun befehl(vararg args: String): Pair<Int, String> {
        val aus = ByteArrayOutputStream()
        val code = uebernahmeBefehl(
            args.toList(), einst, PrintStream(aus, true, Charsets.UTF_8), uhr,
            fehler = PrintStream(fehler, true, Charsets.UTF_8),
        )
        return code to aus.toString(Charsets.UTF_8)
    }

    private fun sha(p: Path): String = MessageDigest.getInstance("SHA-256").digest(p.readBytes()).joinToString("") { "%02x".format(it) }

    /** Alle Dateien unter [p] mit sha256 (relativer Pfad → Hash); leer, wenn [p] fehlt. */
    private fun baum(p: Path): Map<String, String> =
        if (!Files.exists(p)) emptyMap() else Files.walk(p).use { s ->
            s.filter { it.isRegularFile() }.toList().associate { p.relativize(it).toString() to sha(it) }
        }

    /** `liber.db*` im State mit sha256 (Rohbytes: der Server ist gestoppt, eine Verweigerung ändert kein Byte). */
    private fun liberDateien(): Map<String, String> = stateDir.listDirectoryEntries("liber.db*").associate { it.name to sha(it) }

    /** Zeilen einer Tabelle, sortiert, als Text (alle Spalten); für «gleich wie vorher» über Dateigrenzen hinweg. */
    private fun zeilen(datei: Path, tabelle: String): List<String> =
        DriverManager.getConnection("jdbc:sqlite:${datei.toAbsolutePath()}").use { c ->
            c.createStatement().use { st ->
                st.executeQuery("SELECT * FROM $tabelle").use { rs ->
                    val n = rs.metaData.columnCount
                    buildList {
                        while (rs.next()) add((1..n).joinToString("|") { "${rs.metaData.getColumnName(it)}=${rs.getString(it)}" })
                    }.sorted()
                }
            }
        }

    /**
     * sha256 über den Inhalt von [datei]: Schema und alle Zeilen aller Tabellen. Der Vorher-Stand ist eine
     * `VACUUM INTO`-Kopie, ihre Bytes sind nie dieselben wie die der Quelle; der Inhalt muss es sein.
     */
    private fun inhalt(datei: Path): String {
        val text = StringBuilder()
        val tabellen = DriverManager.getConnection("jdbc:sqlite:${datei.toAbsolutePath()}").use { c ->
            c.createStatement().use { st ->
                st.executeQuery("SELECT type, name, sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' ORDER BY type, name").use { rs ->
                    buildList {
                        while (rs.next()) {
                            text.append(rs.getString(1)).append(' ').append(rs.getString(2)).append(' ').append(rs.getString(3)).append('\n')
                            if (rs.getString(1) == "table") add(rs.getString(2))
                        }
                    }
                }
            }
        }
        for (t in tabellen) {
            text.append("== $t\n")
            zeilen(datei, "\"$t\"").forEach { text.append(it).append('\n') }
        }
        return MessageDigest.getInstance("SHA-256").digest(text.toString().toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun vorherDateien(): List<String> = ort.ordner.listDirectoryEntries().map { it.name }.filter { it.startsWith("vorher-") }.sorted()

    private fun laufDateien(): List<String> = ort.ordner.listDirectoryEntries().map { it.name }.filter { it.startsWith("lauf-") }.sorted()

    /** Standardbestand: zwei ABS-Konten, ein Buch mit anderem Titel und Fortschritt, dazu ein umzuschlüsselndes Buch mit Cover. */
    private fun bestand() {
        admin()
        fx.benutzer()
        fx.buch(id = "li-1", titel = "ABS-Titel")
        fx.buch(id = "li-2", relPfad = "Zweites", pfad = hoerPfad.resolve("Zweites").toString(), ino = "2222", coverPath = "/abs/metadata/items/li-2/cover.png")
        Files.createDirectories(ort.coverKopie.resolve("li-2"))
        Files.write(ort.coverKopie.resolve("li-2").resolve("cover.png"), TestMedien.pngBytes(30, 40))
        fx.fortschritt(benutzer = "u-leser1")
        mitDb { db ->
            liberBuch(db, titel = "Liber-Titel")
            liberBuch(db, id = "eigen-2", relPfad = "Zweites", ino = 9999, absIdOffen = true)
        }
        // Ein Original in der Cover-Ablage, das beim Umschlüsseln mitzieht.
        Files.createDirectories(stateDir.resolve("cover/eigen-2"))
        Files.write(stateDir.resolve("cover/eigen-2/extrahiert.png"), TestMedien.pngBytes(11, 11))
    }

    // --- Verweigern (Review Focus 3) ---

    @Test
    fun echtVerweigertBeiLaufendemServer() {
        bestand()
        val vor = liberDateien()
        val coverVor = baum(stateDir.resolve("cover"))
        Dienstsperre.nehmen(stateDir)!!.use {
            assertEquals(Ausgang.SERVER_LAEUFT, befehl("--echt").first)
        }
        assertTrue(fehler.toString(Charsets.UTF_8).contains(SERVER_LAEUFT_TEXT), fehler.toString(Charsets.UTF_8))
        assertEquals(vor, liberDateien())
        assertEquals(coverVor, baum(stateDir.resolve("cover")))
        assertEquals(emptyList(), vorherDateien())
        assertEquals(emptyList(), laufDateien())
    }

    @Test
    fun echtVerweigertBeiBlockierung() {
        bestand()
        // Ein ABS-Buch ohne Gegenstück blockiert.
        fx.buch(id = "li-9", relPfad = "Nirgends", ino = "9090")
        val vor = liberDateien()
        val coverVor = baum(stateDir.resolve("cover"))

        val (code, text) = befehl("--echt")

        assertEquals(Ausgang.ABWEICHUNG, code)
        assertTrue(fehler.toString(Charsets.UTF_8).contains(BLOCKIERT_TEXT), fehler.toString(Charsets.UTF_8))
        assertTrue(text.contains("BLOCKIERT buch"), text)
        assertEquals(vor, liberDateien())
        assertEquals(coverVor, baum(stateDir.resolve("cover")))
        assertEquals(emptyList(), vorherDateien())
        assertEquals(emptyList(), laufDateien())
        // Die Sperre ist danach wieder frei.
        Dienstsperre.nehmen(stateDir)!!.close()
    }

    // --- Schreiben, Vorher-Stand, Protokoll ---

    @Test
    fun echtSchreibtUndLegtVorherStandAn() {
        bestand()
        val inhaltVor = inhalt(liberDb)
        val coverVor = baum(stateDir.resolve("cover"))

        val (code, text) = befehl("--echt")

        assertEquals(Ausgang.OK, code, fehler.toString(Charsets.UTF_8) + text)
        assertTrue(text.startsWith("Übernahme aus ABS (echter Lauf)"), text)
        assertFalse(text.contains(stateDir.toString()), "keine absoluten Pfade im Bericht")
        mitDb { db ->
            val konten = KontenDb(db)
            assertNotNull(konten.nachId("u-root"))
            assertEquals(AbsFixture.TESTHASH, konten.nachName("leser1")?.second)
            assertNotNull(FortschrittDb(db).von("u-leser1", "li-1"), "Fortschritt in liber.db")
            val bib = BibliothekDb(db)
            assertEquals("ABS-Titel", bib.zeile("li-1")?.buch?.titel)
            assertNull(bib.zeile("eigen-2"), "umgeschlüsselt")
            assertTrue(Feld.COVER in assertNotNull(bib.zeile("li-2")).vonHand)
        }

        // Vorher-Stand: Name mit Stempel, alter Inhalt, alte Cover; Protokoll mit sha256 der Kopie.
        assertEquals(listOf("vorher-20270115T080000Z-cover", "vorher-20270115T080000Z.db"), vorherDateien())
        assertEquals(listOf("lauf-20270115T080000Z.json"), laufDateien())
        val vorher = ort.ordner.resolve("vorher-20270115T080000Z.db")
        assertEquals(inhaltVor, inhalt(vorher))
        assertEquals(emptyList(), zeilen(vorher, "benutzer"))
        assertEquals(coverVor, baum(ort.ordner.resolve("vorher-20270115T080000Z-cover")))
        val lauf = Json.decodeFromString(Lauf.serializer(), Files.readString(ort.ordner.resolve("lauf-20270115T080000Z.json")))
        assertEquals(jetzt, lauf.zeit)
        assertEquals(sha(ort.kopie), lauf.kopieSha256)
        assertEquals(mapOf("eigen-2" to "li-2"), lauf.umgeschluesselt)
        assertTrue(lauf.fertig)
        // Keine Reste des Probelaufs oder der Rückkehr.
        assertTrue(ort.ordner.listDirectoryEntries().none { it.name.startsWith(".") }, ort.ordner.listDirectoryEntries().toString())
        assertTrue(stateDir.listDirectoryEntries().none { it.name.startsWith(".") }, stateDir.listDirectoryEntries().toString())
    }

    // --- Wiederholbar (Entscheid 13, F14, Review Focus 3) ---

    @Test
    fun zweiterLaufAendertNichts() {
        bestand()
        val erster = echt(ort, einst, uhr)
        assertFalse(erster.blockiert, erster.alsText())
        assertTrue(erster.abweichungen.any { it.art == Art.UEBERNOMMEN }, erster.alsText())
        val nachEins = listOf("buch", "fortschritt", "benutzer", "spur", "kapitel", "datei").associateWith { zeilen(liberDb, it) }
        val coverEins = baum(stateDir.resolve("cover"))

        jetzt += 5_000
        val zweiter = echt(ort, einst, uhr)

        assertTrue(zweiter.abweichungen.none { it.art == Art.UEBERNOMMEN }, zweiter.alsText())
        assertFalse(zweiter.blockiert, zweiter.alsText())
        for ((tabelle, vorher) in nachEins) assertEquals(vorher, zeilen(liberDb, tabelle), tabelle)
        assertEquals(coverEins, baum(stateDir.resolve("cover")))
        // Zwei Läufe, zwei Vorher-Stände mit Protokoll (für --zurueck zählt der älteste, F20).
        assertEquals(2, laufDateien().size, laufDateien().toString())
        assertEquals(4, vorherDateien().size, vorherDateien().toString())
    }

    // --- Rückkehr bei Fehler (F7, F19, F20) ---

    /** Lässt [echt] nach [schritt] werfen und prüft, dass `liber.db` und `cover/` danach wie vorher sind. */
    private fun fehlerNach(schritt: String) {
        bestand()
        val inhaltVor = inhalt(liberDb)
        val coverVor = baum(stateDir.resolve("cover"))
        val geworfen = AtomicInteger()

        val e = assertFailsWith<UebernahmeFehler> {
            echt(ort, einst, uhr) { s ->
                if (s == schritt) {
                    // Der Haken läuft nur im echten Lauf: Der Vorher-Stand liegt schon (F19), das Protokoll als unfertig (I1).
                    assertEquals(listOf("vorher-20270115T080000Z-cover", "vorher-20270115T080000Z.db"), vorherDateien())
                    assertEquals(listOf("lauf-20270115T080000Z.json"), laufDateien())
                    val unfertig = Json.decodeFromString(Lauf.serializer(), Files.readString(ort.ordner.resolve("lauf-20270115T080000Z.json")))
                    assertFalse(unfertig.fertig)
                    geworfen.incrementAndGet()
                    throw IllegalStateException("Testfehler nach $s")
                }
            }
        }

        assertEquals(1, geworfen.get(), "der Haken hat im echten Lauf geworfen")
        assertEquals(Ausgang.ABWEICHUNG, e.ausgang)
        assertEquals(ABGEBROCHEN_TEXT.format(schritt, "IllegalStateException"), e.message)
        assertEquals(inhaltVor, inhalt(liberDb))
        assertEquals(coverVor, baum(stateDir.resolve("cover")))
        mitDb { db -> assertNull(KontenDb(db).nachId("u-leser1"), "Benutzerzeile ist wieder weg") }
        // Ein gescheiterter Lauf lässt keinen Vorher-Stand und kein Protokoll liegen (F20), auch keine Zwischenkopien.
        assertEquals(emptyList(), vorherDateien())
        assertEquals(emptyList(), laufDateien())
        assertTrue(stateDir.listDirectoryEntries().none { it.name.startsWith(".") }, stateDir.listDirectoryEntries().toString())
        // Danach läuft derselbe Lauf sauber durch.
        jetzt += 1_000
        assertFalse(echt(ort, einst, uhr).blockiert)
        mitDb { db -> assertNotNull(KontenDb(db).nachId("u-leser1")) }
    }

    @Test
    fun fehlerMittendrinStelltWiederHer() = fehlerNach(Schritt.BENUTZER)

    /** F7: Nach dem Cover-Schritt sind Ordner umbenannt und Originale gespeichert; die Rückkehr stellt beides her. */
    @Test
    fun fehlerNachCoverStelltCoverWiederHer() = fehlerNach(Schritt.COVER)

    @Test
    fun fehlerNachLetztemSchrittStelltWiederHer() = fehlerNach(Schritt.FORTSCHRITT)

    /**
     * Fix-Welle M1: Blockiert erst der Lauf selbst (hier: eine Spur kommt zwischen Probelauf und Spur-Schritt dazu),
     * ist das ein Fehler: Rückkehr, kein Vorher-Stand, kein Protokoll, eigene Meldung statt «nichts geschrieben».
     */
    @Test
    fun blockiertErstImLaufKehrtZurueck() {
        bestand()
        val inhaltVor = inhalt(liberDb)
        val coverVor = baum(stateDir.resolve("cover"))

        val e = assertFailsWith<UebernahmeFehler> {
            echt(ort, einst, uhr) { s ->
                if (s == Schritt.COVER) {
                    DriverManager.getConnection("jdbc:sqlite:${liberDb.toAbsolutePath()}").use { c ->
                        c.createStatement().use {
                            it.executeUpdate("INSERT INTO spur (buch, idx, datei, start, dauer, mime) VALUES ('li-1', 2, '03.mp3', 200.75, 1.0, 'audio/mpeg')")
                        }
                    }
                }
            }
        }

        assertEquals(Ausgang.ABWEICHUNG, e.ausgang)
        assertEquals(BLOCKIERT_IM_LAUF, e.message)
        assertEquals(inhaltVor, inhalt(liberDb))
        assertEquals(coverVor, baum(stateDir.resolve("cover")))
        assertEquals(emptyList(), vorherDateien())
        assertEquals(emptyList(), laufDateien())
    }

    /** Fix-Runde 1: Auch ein Error (hier NotImplementedError) führt zurück und geht danach unverändert weiter. */
    @Test
    fun errorImHakenStelltWiederHer() {
        bestand()
        val inhaltVor = inhalt(liberDb)
        val coverVor = baum(stateDir.resolve("cover"))

        assertFailsWith<NotImplementedError> {
            echt(ort, einst, uhr) { s -> if (s == Schritt.COVER) throw NotImplementedError("Test-Error nach $s") }
        }

        assertEquals(inhaltVor, inhalt(liberDb))
        assertEquals(coverVor, baum(stateDir.resolve("cover")))
        mitDb { db -> assertNull(KontenDb(db).nachId("u-leser1")) }
        assertEquals(emptyList(), vorherDateien())
        assertEquals(emptyList(), laufDateien())
    }

    /** Fix-Runde 1: Scheitert auch die Rückkehr, nennt die Meldung Schritt und beide Fehlerarten, keine Werte. */
    @Test
    fun rueckkehrGescheitertNenntSchrittUndUrsachen() {
        bestand()
        val e = assertFailsWith<UebernahmeFehler> {
            echt(ort, einst, uhr) { s ->
                if (s == Schritt.METADATEN) {
                    // Den Vorher-Stand wegnehmen: Die Rückkehr kann ihn nicht mehr kopieren.
                    Files.delete(ort.ordner.resolve("vorher-20270115T080000Z.db"))
                    throw IllegalStateException("Testfehler GEHEIM-MARKER")
                }
            }
        }
        val text = assertNotNull(e.message)
        assertEquals(Ausgang.ABWEICHUNG, e.ausgang)
        assertTrue(text.contains("«${Schritt.METADATEN}»"), text)
        assertTrue(text.contains("IllegalStateException"), text)
        assertTrue(text.contains("NoSuchFileException"), text)
        assertFalse(text.contains("GEHEIM-MARKER"), text)
        assertTrue(text.contains("vorher-20270115T080000Z.db"), text)
        // Die Ursache hängt am Fehler, die gescheiterte Rückkehr daran als unterdrückt.
        val ursache = assertNotNull(e.cause)
        assertTrue(ursache is IllegalStateException, ursache.toString())
        assertTrue(ursache.suppressed.any { it is java.nio.file.NoSuchFileException }, ursache.suppressed.toList().toString())
    }

    // --- Ktor: Spurfolge und Anmeldung nach der Übernahme (Review Focus 1, 2) ---

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val absAufrufe = AtomicInteger()

    private fun http() = ServerHttp(
        abs = AbsClient.httpClient(MockEngine {
            absAufrufe.incrementAndGet()
            respond("", HttpStatusCode.InternalServerError)
        }),
        shelfmark = ShelfmarkClient.httpClient(MockEngine { req ->
            if ("activity" in req.url.encodedPath) respond("""{"status":{}}""", HttpStatusCode.OK, json)
            else respond("""{"books":[]}""", HttpStatusCode.OK, json)
        }),
        anbieter = anbieterHttp(MockEngine {
            respond("""{"docs":[],"items":[],"products":[],"results":[],"resultCount":0,"totalItems":0}""", HttpStatusCode.OK, json)
        }),
        coverVorschau = CoverVorschau.httpClient(MockEngine { throw java.io.IOException("weg") }),
        openLibrary = OpenLibraryQuelle.httpClient(MockEngine { respond("""{"docs":[],"works":[]}""", HttpStatusCode.OK, json) }),
    )

    /** Der Server nach dem Umschalten: `nativ`+`eigen` auf demselben State (Konten aus der Übernahme). */
    private fun eigenerServer(): ServerTeile {
        Files.createDirectories(medien.resolve("buecher"))
        val env = mapOf(
            "LIBER_PORT" to "0",
            "ABS_URL" to "http://abs.test",
            "SHELFMARK_URL" to "http://shelfmark.test",
            "OPENLIBRARY_URL" to "http://openlibrary.test",
            "MEDIEN_DIR" to medien.toString(),
            "CACHE_DIR" to cacheDir.toString(),
            "STATE_DIR" to stateDir.toString(),
            "LIBER_BACKEND" to "nativ",
            "LIBER_KONTEN" to "eigen",
        )
        return serverTeileBauen(Einstellungen.ausUmgebung(env), http()) { null }.also { gebaut += it }
    }

    private suspend fun ApplicationTestBuilder.anmelden(name: String, passwort: String): Pair<HttpStatusCode, String> {
        val r = client.post("/api/anmelden") {
            contentType(ContentType.Application.Json)
            setBody("""{"benutzer":"$name","passwort":"$passwort"}""")
        }
        return r.status to r.bodyAsText()
    }

    @Test
    fun spurFolgeNachAbsUeberstehtRescan() {
        braucht(Werkzeuge.ffmpeg)
        braucht(Werkzeuge.ffprobe)
        // Zwei Spuren, Liber sortiert natürlich (2 vor 10), ABS lexikalisch (10 vor 2) (F27).
        val ordner = Files.createDirectories(hoerPfad.resolve("Autorin Eins/Zahlen"))
        val zwei = TestMedien.audio(ordner.resolve("2.mp3"), sekunden = 2.0, tags = mapOf("album" to "Zahlen", "artist" to "Autorin Eins"))
        val zehn = TestMedien.audio(ordner.resolve("10.mp3"), sekunden = 3.0, tags = mapOf("album" to "Zahlen", "artist" to "Autorin Eins"))
        assertFalse(zwei.readBytes().contentEquals(zehn.readBytes()))
        val id = mitDb { db ->
            val bib = BibliothekDb(db)
            val scanner = Scanner(bib, listOf(bib.wurzel(hoerPfad, WurzelArt.HOERBUECHER)), Extraktion(), CoverAblage(stateDir, cacheDir))
            runBlocking { scanner.vollscan() }
            val z = bib.zeilen().single()
            assertEquals(listOf("2.mp3", "10.mp3"), bib.spuren(z.buch.id).map { it.datei }, "Liber vor der Übernahme")
            z.buch.id
        }
        val d2 = mitDb { BibliothekDb(it).spuren(id).first { s -> s.datei == "2.mp3" }.dauer }
        val d10 = mitDb { BibliothekDb(it).spuren(id).first { s -> s.datei == "10.mp3" }.dauer }
        admin()
        fx.benutzer(name = "Leser1")
        fx.buch(
            id = id, relPfad = "Autorin Eins/Zahlen", pfad = ordner.toString(), ino = null, titel = "Zahlen",
            audioFiles = """[
                {"index":1,"metadata":{"filename":"10.mp3","ext":".mp3","relPath":"10.mp3"},"duration":$d10},
                {"index":2,"metadata":{"filename":"2.mp3","ext":".mp3","relPath":"2.mp3"},"duration":$d2}
            ]""",
            kapitel = "[]", dauer = d2 + d10,
        )

        val b = echt(ort, einst, uhr)
        assertFalse(b.blockiert, b.alsText())
        assertEquals(1, b.abweichungen.count { it.art == Art.UEBERNOMMEN && it.feld == "spurfolge" }, b.alsText())

        val t = eigenerServer()
        // Rescan nach dem Umschalten: Die ABS-Folge muss stehen bleiben.
        runBlocking { assertNotNull(t.nativ).scanner.vollscan() }
        testApplication {
            application { liber(t) }
            val (status, antwort) = anmelden("leser1", "geheim-leser1")
            assertEquals(HttpStatusCode.OK, status, antwort)
            val token = LiberJson.decodeFromString(AnmeldeAntwort.serializer(), antwort).token
            val r0 = client.get("/api/buch/$id/spur/0") { bearerAuth(token) }
            assertEquals(HttpStatusCode.OK, r0.status)
            assertContentEquals(zehn.readBytes(), r0.readRawBytes(), "Spur 0 ist 10.mp3 wie in ABS")
            val r1 = client.get("/api/buch/$id/spur/1") { bearerAuth(token) }
            assertContentEquals(zwei.readBytes(), r1.readRawBytes(), "Spur 1 ist 2.mp3 wie in ABS")
        }
        assertEquals(0, absAufrufe.get(), "kein ABS-Aufruf")
    }

    @Test
    fun anmeldenNachUebernahmeMitNamenWieAbs() {
        admin()
        fx.benutzer(id = "u-leser1", name = "Leser1")
        mitDb { } // liber.db wie vom Server angelegt (leer)

        val b = echt(ort, einst, uhr)
        assertFalse(b.blockiert, b.alsText())

        val t = eigenerServer()
        testApplication {
            application { liber(t) }
            val (status, antwort) = anmelden("leser1", "geheim-leser1")
            assertEquals(HttpStatusCode.OK, status, antwort)
            assertEquals("Leser1", LiberJson.decodeFromString(AnmeldeAntwort.serializer(), antwort).benutzer)
            val hash = assertNotNull(KontenDb(assertNotNull(t.anfragen)).nachName("leser1")).second
            assertTrue(hash.startsWith("\$argon2id\$"), "nach der ersten Anmeldung neu gehasht")
            assertEquals(HttpStatusCode.Unauthorized, anmelden("leser1", "falsch-leser1").first)
        }
        assertEquals(0, absAufrufe.get(), "kein ABS-Aufruf")
    }
}
