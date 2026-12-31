package app.liber.server.uebernahme

import app.liber.server.Dienstsperre
import app.liber.server.Einstellungen
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.BuchZeile
import app.liber.server.bibliothek.DateiZeile
import app.liber.server.bibliothek.KapitelZeile
import app.liber.server.bibliothek.Lesestand
import app.liber.server.bibliothek.SpurZeile
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.ftsText
import app.liber.server.fortschritt.FortschrittDb
import app.liber.server.konten.KontenDb
import app.liber.server.konten.KontoTyp
import app.liber.server.konten.Rechte
import app.liber.shared.BuchFormat
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.sql.DriverManager
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Task 5: `--zurueck` (Entscheid 14, F20–F22, F25) und `--aufraeumen` (Entscheid 15, F28). Liber-Seite in
 * Temp-Ordnern, ABS-Seite nur als [AbsFixture]; kein ABS-Aufruf, ABS wird nie beschrieben.
 */
class ZurueckTest {

    private val stateDir: Path = Files.createTempDirectory("liber-zurueck")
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

    /** 1_800_000_000_000 = 2027-01-15T08:00:00Z; die Tests stellen die Uhr weiter. */
    private val start = 1_800_000_000_000L
    private var jetzt = start
    private val uhr = { jetzt }

    private val fehler = ByteArrayOutputStream()

    @AfterTest
    fun aufraeumenTemp() {
        stateDir.toFile().deleteRecursively()
    }

    private fun <T> mitDb(block: (AnfrageDb) -> T): T = AnfrageDb(liberDb).use(block)

    private fun befehl(vararg args: String): Pair<Int, String> {
        val aus = ByteArrayOutputStream()
        val code = uebernahmeBefehl(
            args.toList(), einst, PrintStream(aus, true, Charsets.UTF_8), uhr,
            fehler = PrintStream(fehler, true, Charsets.UTF_8),
        )
        return code to aus.toString(Charsets.UTF_8)
    }

    private fun sha(p: Path): String = MessageDigest.getInstance("SHA-256").digest(p.readBytes()).joinToString("") { "%02x".format(it) }

    private fun baum(p: Path): Map<String, String> =
        if (!Files.exists(p)) emptyMap() else Files.walk(p).use { s ->
            s.filter { it.isRegularFile() }.toList().associate { p.relativize(it).toString() to sha(it) }
        }

    private fun liberDateien(): Map<String, String> = stateDir.listDirectoryEntries("liber.db*").associate { it.name to sha(it) }

    private fun dateien(praefix: String): List<String> =
        ort.ordner.listDirectoryEntries().map { it.name }.filter { it.startsWith(praefix) }.sorted()

    /** Zeilen einer Tabelle, sortiert, als Text (alle Spalten). */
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

    /** Eine Anfrage von [benutzer] (Tabelle ohne Fremdschlüssel, F22). */
    private fun anfrage(benutzer: String, titel: String) {
        DriverManager.getConnection("jdbc:sqlite:${liberDb.toAbsolutePath()}").use { c ->
            c.prepareStatement(
                "INSERT INTO anfrage (benutzer, quelle_id, titel, autoren_json, art, stand, erstellt, aktualisiert) " +
                    "VALUES (?, 'q-1', ?, '[]', 'hoerbuch', 'offen', 1, 1)",
            ).use { ps ->
                ps.setString(1, benutzer)
                ps.setString(2, titel)
                ps.executeUpdate()
            }
        }
    }

    /** Ein Hörbuch in Liber, wie es der Scanner zu [AbsFixture.buch] (Vorgaben) geschrieben hätte. */
    private fun liberBuch(
        db: AnfrageDb,
        id: String = "li-1",
        relPfad: String = "Testbuch",
        titel: String = "Testbuch",
        ino: Long? = 1001,
        absIdOffen: Boolean = false,
        hinzugefuegt: Long = 1000,
    ) {
        val bib = BibliothekDb(db)
        val wurzel = bib.wurzel(hoerPfad, WurzelArt.HOERBUECHER)
        val b = Buch(
            id = id, titel = titel, untertitel = null, autoren = listOf("Autorin Eins"), sprecher = listOf("Sprecher Eins"),
            reihen = emptyList(), format = BuchFormat.HOERBUCH, hinzugefuegt = hinzugefuegt, geaendert = 1000, dauer = 200.75,
            groesse = 1000, beschreibung = "Eine Beschreibung.", isbn = null, genres = listOf("Krimi"),
            gruppe = wurzel.id.toString(), relPfad = relPfad, fehlt = false, ungueltig = false,
        )
        val z = BuchZeile(
            buch = b, wurzelId = wurzel.id, istDatei = false, dev = 1, ino = ino, fingerprint = null,
            beschreibungHtml = "<p>Eine Beschreibung.</p>", asin = null, sprache = "de", verlag = null, jahr = "2020",
            tags = emptyList(), cover = null, coverHash = null, gescannt = 1000, fehltSeit = null, vonHand = emptySet(),
            absIdOffen = absIdOffen, absIdGeprueft = false,
        )
        val spuren = listOf(SpurZeile(0, "01.mp3", 0.0, 120.5, "audio/mpeg"), SpurZeile(1, "02.mp3", 120.5, 80.25, "audio/mpeg"))
        val dateien = listOf(DateiZeile("01.mp3", 1, (ino ?: 0) * 10 + 1, 100, 1, "audio"), DateiZeile("02.mp3", 1, (ino ?: 0) * 10 + 2, 100, 1, "audio"))
        val kapitel = listOf(KapitelZeile(0, 0.0, 120.5, "Kapitel 1"), KapitelZeile(1, 120.5, 200.75, "Kapitel 2"))
        bib.speichern(z, dateien, spuren, kapitel, ftsText(b))
    }

    /**
     * ABS: `leser1` (Admin, damit der Lauf nicht blockiert; `admin1` bleibt für das Konto im Fenster frei) mit Stand auf `li-1`, dazu `li-2` (in Liber noch `eigen-2`, wird umgeschlüsselt, mit Cover in der
     * Kopie). Liber vorher: dasselbe Konto mit altem Hash, ein Token und ein Stand auf `eigen-2` (F21).
     */
    private fun bestand(mitLiberKonto: Boolean = true) {
        fx.benutzer(typ = "root", rechte = """{"update":true,"delete":true,"upload":true}""")
        fx.buch(id = "li-1", titel = "ABS-Titel")
        fx.buch(id = "li-2", relPfad = "Zweites", pfad = hoerPfad.resolve("Zweites").toString(), ino = "2222", coverPath = "/abs/metadata/items/li-2/cover.png")
        Files.createDirectories(ort.coverKopie.resolve("li-2"))
        Files.write(ort.coverKopie.resolve("li-2").resolve("cover.png"), TestMedien.pngBytes(30, 40))
        fx.fortschritt(benutzer = "u-leser1")
        mitDb { db ->
            liberBuch(db, titel = "Liber-Titel")
            liberBuch(db, id = "eigen-2", relPfad = "Zweites", ino = 9999, absIdOffen = true)
            if (mitLiberKonto) {
                val konten = KontenDb(db, uhr)
                konten.anlegen("leser1", "alter-hash", KontoTyp.NORMAL, Rechte.KEINE, id = "u-leser1")
                konten.tokenAnlegen("u-leser1", "token-vorher", "Testgerät")
                FortschrittDb(db).aendern("u-leser1", "eigen-2", 200.75) {
                    Lesestand("eigen-2", 0.1, null, false, null, 20.0, 1_700_000_000_000)
                }
            }
        }
    }

    private fun echtOk(): UebernahmeBericht = echt(ort, einst, uhr).also { assertFalse(it.blockiert, it.alsText()) }

    private val stempel = "20270115T080000Z"

    // --- Zurücknehmen ---

    @Test
    fun zurueckStelltKontenUndFortschrittHer() {
        bestand()
        echtOk()
        val vorher = ort.ordner.resolve("vorher-$stempel.db")
        val nachEcht = listOf("buch", "spur", "kapitel", "datei").associateWith { zeilen(liberDb, it) }
        mitDb { db -> assertEquals(AbsFixture.TESTHASH, KontenDb(db).nachName("leser1")?.second, "echt hat den Hash übernommen") }

        // Im Rückfallfenster: neuer Stand für leser1, neues Konto admin1 mit Stand und Anfrage.
        jetzt += 60_000
        val fensterStand = jetzt
        mitDb { db ->
            FortschrittDb(db).aendern("u-leser1", "li-1", 200.75) { Lesestand("li-1", 0.4, null, false, null, 80.3, fensterStand) }
            val a = KontenDb(db, uhr).anlegen("admin1", "hash-admin1", KontoTyp.ADMIN, Rechte.ALLE)
            KontenDb(db, uhr).tokenAnlegen(a.id, "token-admin1", "Testgerät")
            FortschrittDb(db).aendern(a.id, "li-2", 200.75) { Lesestand("li-2", 0.25, null, true, fensterStand, 50.0, fensterStand) }
        }
        val adminId = mitDb { db -> KontenDb(db).nachName("admin1")!!.first.id }
        anfrage(adminId, "Wunsch admin1")

        jetzt += 60_000
        val bericht = zurueck(ort, einst, uhr)

        // Konten, Tokens und Fortschritt wie im Vorher-Stand; umgeschlüsselte Bücher unter der neuen ID (F21).
        assertEquals(zeilen(vorher, "benutzer"), zeilen(liberDb, "benutzer"))
        assertEquals(zeilen(vorher, "token"), zeilen(liberDb, "token"))
        val fortschrittVorher = zeilen(vorher, "fortschritt")
        assertTrue(fortschrittVorher.any { "buch=eigen-2" in it }, fortschrittVorher.toString())
        assertEquals(fortschrittVorher.map { it.replace("buch=eigen-2", "buch=li-2") }.sorted(), zeilen(liberDb, "fortschritt"))
        assertTrue(Files.isRegularFile(ort.ordner.resolve("vor-zurueck-20270115T080200Z.db")), dateien("vor-").toString())
        // Bücher, von_hand und Spurfolge bleiben wie nach echt.
        for ((tabelle, z) in nachEcht) assertEquals(z, zeilen(liberDb, tabelle), tabelle)
        // Das neue Konto ist samt seinen Zeilen ohne Fremdschlüssel weg (F22).
        assertTrue(zeilen(liberDb, "anfrage").none { adminId in it }, zeilen(liberDb, "anfrage").toString())

        assertEquals(start, bericht.lauf)
        assertEquals(listOf("admin1"), bericht.kontenSeither)
        val leser = bericht.fortschrittSeither.single { it.benutzer == "leser1" }
        assertEquals("ABS-Titel", leser.titel)
        assertEquals(0.4, leser.anteil)
        assertEquals(80.3, leser.sekunden)
        assertFalse(leser.fertig)
        assertEquals("hoerbuecher/Testbuch", leser.wo)
        assertTrue(bericht.fortschrittSeither.single { it.benutzer == "admin1" }.fertig)
        assertEquals(emptyList(), bericht.fortschrittOhneBuch)
        val text = bericht.alsText()
        assertTrue(text.contains("ABS-Titel") && text.contains("40 %") && text.contains("admin1"), text)
        assertTrue(text.endsWith(RUECKFALL_SCHRITTE), text)
        assertFalse(text.contains(stateDir.toString()), "keine absoluten Pfade")
    }

    @Test
    fun neuesBuchImFensterGemeldet() {
        bestand()
        echtOk()
        jetzt += 60_000
        mitDb { db -> liberBuch(db, id = "neu-3", relPfad = "Drittes", titel = "Neues Buch", ino = 3003, hinzugefuegt = jetzt) }

        val bericht = zurueck(ort, einst, uhr)

        assertEquals(1, bericht.neueBuecher.size, bericht.neueBuecher.toString())
        assertTrue(bericht.neueBuecher.single().contains("Neues Buch"), bericht.neueBuecher.toString())
        assertTrue(bericht.alsText().contains("Neues Buch"))
    }

    /** F20: Nach zwei echten Läufen gilt der Stand vor dem ersten; ein zweites `--zurueck` findet keinen Lauf mehr. */
    @Test
    fun zweiLaeufeZurueckAufStandVorDemErsten() {
        bestand()
        echtOk()
        jetzt += 5_000
        echtOk()
        val ersterVorher = ort.ordner.resolve("vorher-$stempel.db")
        val zweiterVorher = ort.ordner.resolve("vorher-20270115T080005Z.db")
        assertTrue(Files.isRegularFile(zweiterVorher))
        assertTrue(zeilen(zweiterVorher, "benutzer") != zeilen(ersterVorher, "benutzer"), "Lauf 2 startet mit übernommenem Hash")

        jetzt += 5_000
        val bericht = zurueck(ort, einst, uhr)

        assertEquals(start, bericht.lauf)
        assertEquals(zeilen(ersterVorher, "benutzer"), zeilen(liberDb, "benutzer"))
        jetzt += 5_000
        assertEquals(Ausgang.ABWEICHUNG, befehl("--zurueck").first)
        assertTrue(fehler.toString(Charsets.UTF_8).contains(KEIN_LAUF), fehler.toString(Charsets.UTF_8))
        // Ein neuer Lauf nach dem Zurücknehmen ist wieder zurücknehmbar.
        jetzt += 5_000
        echtOk()
        jetzt += 5_000
        assertEquals(jetzt - 5_000, zurueck(ort, einst, uhr).lauf)
    }

    /** F22: Konten aus ABS, die erst der Lauf anlegte, gehen; ihre Zeilen aus dem Hybrid (gleiche ABS-ID) bleiben. */
    @Test
    fun zurueckLaesstHybridZeilenDerAbsKontenStehen() {
        bestand(mitLiberKonto = false)
        anfrage("u-leser1", "Wunsch aus dem Hybrid")
        echtOk()
        jetzt += 60_000
        val adminId = mitDb { db -> KontenDb(db, uhr).anlegen("admin1", "hash-admin1", KontoTyp.ADMIN, Rechte.ALLE).id }
        anfrage(adminId, "Wunsch admin1")

        val bericht = zurueck(ort, einst, uhr)

        assertEquals(emptyList(), zeilen(liberDb, "benutzer"))
        assertEquals(emptyList(), zeilen(liberDb, "fortschritt"))
        assertEquals(listOf("admin1"), bericht.kontenSeither)
        val anfragen = zeilen(liberDb, "anfrage")
        assertEquals(1, anfragen.size, anfragen.toString())
        assertTrue(anfragen.single().contains("benutzer=u-leser1"), anfragen.toString())
    }

    /** Fix-Runde 1: Eine halbe oder gescheiterte Sicherung zählt nie als Marke; der Lauf bleibt zurücknehmbar. */
    @Test
    fun gescheiterteSicherungIstKeineMarke() {
        bestand()
        echtOk()
        jetzt += 60_000
        val vor = liberDateien()

        val e = assertFailsWith<UebernahmeFehler> {
            zurueckMit(ort, einst, uhr, kopieren = { _, ziel ->
                Files.writeString(ziel, "halbe Kopie")
                throw java.io.IOException("Platte voll")
            })
        }

        assertEquals(ZURUECK_GESCHEITERT.format("IOException"), e.message)
        assertEquals(vor, liberDateien())
        assertEquals(emptyList(), dateien("vor-zurueck-") + dateien(".vor-zurueck-"))
        // Der nächste Versuch findet den Lauf noch.
        jetzt += 1_000
        assertEquals(start, zurueck(ort, einst, uhr).lauf)
        assertEquals(1, dateien("vor-zurueck-").size)
    }

    /** Fix-Runde 1: Scheitert nach dem COMMIT etwas, bleibt die Sicherung als Marke, die Meldung sagt «geschrieben». */
    @Test
    fun fehlerNachCommitBehaeltSicherung() {
        bestand()
        echtOk()
        val vorher = ort.ordner.resolve("vorher-$stempel.db")
        jetzt += 60_000

        val e = assertFailsWith<UebernahmeFehler> {
            zurueckMit(ort, einst, uhr, nachCommit = { throw IllegalStateException("DETACH gescheitert") })
        }

        assertEquals(ZURUECK_ABSCHLUSS_GESCHEITERT.format("IllegalStateException", "vor-zurueck-20270115T080100Z.db"), e.message)
        assertTrue(Files.isRegularFile(ort.ordner.resolve("vor-zurueck-20270115T080100Z.db")))
        assertEquals(emptyList(), dateien(".vor-zurueck-"))
        assertEquals(zeilen(vorher, "benutzer"), zeilen(liberDb, "benutzer"), "liber.db ist zurückgenommen")
        // Die Läufe gelten als zurückgenommen.
        jetzt += 1_000
        assertEquals(Ausgang.ABWEICHUNG, befehl("--zurueck").first)
        assertTrue(fehler.toString(Charsets.UTF_8).contains(KEIN_LAUF), fehler.toString(Charsets.UTF_8))
    }

    /** Ein Error, den [echt] nach der Rückkehr unverändert weiterreicht: steht für den harten Abbruch. */
    private class HarterAbbruch : Error("harter Abbruch")

    /**
     * Fix-Welle I1: simuliert einen harten Abbruch (SIGKILL, OOM, Stromausfall) nach [schritt]. Der Haken hält den
     * Zustand in diesem Moment fest (`liber.db` per `VACUUM INTO`, Vorher-Stand, Protokoll, Cover-Ablage), dann
     * wirft er; nach der Rückkehr legt der Test genau diesen Zustand wieder hin, als hätte der Prozess nie
     * aufgeräumt. [umgeschluesselt] sagt, ob der Lauf `eigen-2` schon auf `li-2` umgeschlüsselt hatte.
     */
    private fun harterAbbruchNach(schritt: String, umgeschluesselt: Boolean) {
        bestand()
        val vorLauf = listOf("benutzer", "token", "fortschritt").associateWith { zeilen(liberDb, it) }
        val abbild = Files.createDirectories(stateDir.resolve("abbild"))
        val namen = listOf("vorher-$stempel.db", "lauf-$stempel.json")
        val cover = stateDir.resolve("cover")
        val vorherCover = ort.ordner.resolve("vorher-$stempel-cover")

        assertFailsWith<HarterAbbruch> {
            echt(ort, einst, uhr) { s ->
                if (s == schritt) {
                    wegwerfkopie(liberDb, abbild.resolve("liber.db"))
                    for (n in namen) if (Files.exists(ort.ordner.resolve(n))) Files.copy(ort.ordner.resolve(n), abbild.resolve(n))
                    if (Files.exists(vorherCover)) vorherCover.toFile().copyRecursively(abbild.resolve("vorher-cover").toFile())
                    if (Files.exists(cover)) cover.toFile().copyRecursively(abbild.resolve("cover").toFile())
                    throw HarterAbbruch()
                }
            }
        }
        // Der Zustand im Moment des Abbruchs, ohne die Rückkehr des Prozesses.
        for (p in stateDir.listDirectoryEntries("liber.db*")) Files.delete(p)
        Files.copy(abbild.resolve("liber.db"), liberDb)
        for (n in namen) if (Files.exists(abbild.resolve(n))) Files.copy(abbild.resolve(n), ort.ordner.resolve(n))
        if (Files.exists(abbild.resolve("vorher-cover"))) abbild.resolve("vorher-cover").toFile().copyRecursively(vorherCover.toFile())
        cover.toFile().deleteRecursively()
        if (Files.exists(abbild.resolve("cover"))) abbild.resolve("cover").toFile().copyRecursively(cover.toFile())
        abbild.toFile().deleteRecursively()

        // Das Protokoll liegt schon vor dem ersten Schritt, als unfertig.
        assertEquals(listOf("lauf-$stempel.json"), dateien("lauf-"))
        val lauf = LAUF_JSON.decodeFromString(Lauf.serializer(), Files.readString(ort.ordner.resolve("lauf-$stempel.json")))
        assertFalse(lauf.fertig)
        assertEquals(mapOf("eigen-2" to "li-2"), lauf.umgeschluesselt)
        assertEquals(listOf("u-leser1"), lauf.konten)

        // Ein neues --echt verweigert, statt einen Vorher-Stand vom halben Zustand anzulegen.
        jetzt += 1_000
        val vor = liberDateien()
        val vorherVor = dateien("vorher-")
        val (code, _) = befehl("--echt")
        assertEquals(Ausgang.ABWEICHUNG, code)
        assertEquals(LAUF_UNFERTIG.format("lauf-$stempel.json"), fehler.toString(Charsets.UTF_8).trim())
        assertEquals(vor, liberDateien())
        assertEquals(vorherVor, dateien("vorher-"))

        // --zurueck findet den unfertigen Lauf und stellt Konten, Tokens und Fortschritt wie vor dem Lauf her.
        jetzt += 1_000
        val bericht = zurueck(ort, einst, uhr)
        assertEquals(start, bericht.lauf)
        assertEquals(vorLauf.getValue("benutzer"), zeilen(liberDb, "benutzer"))
        assertEquals(vorLauf.getValue("token"), zeilen(liberDb, "token"))
        val fortschritt = vorLauf.getValue("fortschritt")
        assertEquals(if (umgeschluesselt) fortschritt.map { it.replace("buch=eigen-2", "buch=li-2") }.sorted() else fortschritt, zeilen(liberDb, "fortschritt"))
        assertEquals(emptyList(), bericht.fortschrittOhneBuch)

        // Danach ist --echt wieder frei.
        jetzt += 1_000
        echtOk()
        mitDb { db -> assertEquals(AbsFixture.TESTHASH, KontenDb(db).nachName("leser1")?.second) }
    }

    @Test
    fun harterAbbruchNachBenutzernZuruecknehmbar() = harterAbbruchNach(Schritt.BENUTZER, umgeschluesselt = false)

    @Test
    fun harterAbbruchNachUmschluesselnZuruecknehmbar() = harterAbbruchNach(Schritt.UMSCHLUESSELN, umgeschluesselt = true)

    @Test
    fun zurueckOhneLaufMeldet() {
        bestand()
        val vor = liberDateien()

        val (code, _) = befehl("--zurueck")

        assertEquals(Ausgang.ABWEICHUNG, code)
        assertTrue(fehler.toString(Charsets.UTF_8).contains(KEIN_LAUF), fehler.toString(Charsets.UTF_8))
        assertEquals(vor, liberDateien())
        assertEquals(emptyList(), dateien("vor-zurueck-"))
        assertFailsWith<UebernahmeFehler> { zurueck(ort, einst, uhr) }
    }

    @Test
    fun zurueckVerweigertBeiLaufendemServer() {
        bestand()
        echtOk()
        jetzt += 60_000
        val vor = liberDateien()

        Dienstsperre.nehmen(stateDir)!!.use {
            assertEquals(Ausgang.SERVER_LAEUFT, befehl("--zurueck").first)
        }

        assertTrue(fehler.toString(Charsets.UTF_8).contains(SERVER_LAEUFT_TEXT), fehler.toString(Charsets.UTF_8))
        assertEquals(vor, liberDateien())
        assertEquals(emptyList(), dateien("vor-zurueck-"))
    }

    @Test
    fun zurueckFasstKopieNichtAn() {
        bestand()
        echtOk()
        val kopieVor = sha(ort.kopie)
        val coverVor = baum(ort.coverKopie)
        jetzt += 60_000

        val (code, text) = befehl("--zurueck")

        assertEquals(Ausgang.OK, code, fehler.toString(Charsets.UTF_8) + text)
        assertEquals(kopieVor, sha(ort.kopie))
        assertEquals(coverVor, baum(ort.coverKopie))
        assertTrue(text.trimEnd().endsWith(RUECKFALL_SCHRITTE), text)
    }

    // --- Aufräumen ---

    @Test
    fun aufraeumenLoeschtKopie() {
        bestand()
        echtOk()
        Files.writeString(ort.kopie.resolveSibling("absdatabase.sqlite-wal"), "wal")
        // Fix-Welle M6: Reste abgebrochener Läufe (Kopien mit Hashes) gehen mit.
        Files.writeString(ort.ordner.resolve(".probe-1800000000000.db"), "probe")
        Files.createDirectories(ort.ordner.resolve(".probe-1800000000000-state/cover"))
        Files.writeString(ort.ordner.resolve(".probe-1800000000000-state/cover/x.png"), "x")
        Files.writeString(ort.ordner.resolve(".lauf-$stempel.json.tmp"), "{}")
        Files.writeString(ort.ordner.resolve(".vor-zurueck-$stempel.db.tmp"), "halb")
        Files.writeString(ort.ordner.resolve(".vor-zurueck-$stempel.db.tmp-wal"), "wal")
        val bleiben = dateien("vorher-") + dateien("lauf-")
        assertTrue(bleiben.isNotEmpty())

        val (code, text) = befehl("--aufraeumen")

        assertEquals(Ausgang.OK, code, fehler.toString(Charsets.UTF_8) + text)
        assertFalse(Files.exists(ort.kopie))
        assertFalse(Files.exists(ort.kopie.resolveSibling("absdatabase.sqlite-wal")))
        assertFalse(Files.exists(ort.coverKopie), text)
        // Genau diese drei, sonst nichts (kein Namensteil eines Pfads, kein Vorher-Stand).
        val geloescht = text.lines().filter { it.startsWith("Gelöscht: ") }
        assertEquals(
            listOf(
                "Gelöscht: uebernahme/absdatabase.sqlite", "Gelöscht: uebernahme/absdatabase.sqlite-wal", "Gelöscht: uebernahme/cover",
                "Gelöscht: uebernahme/.lauf-$stempel.json.tmp", "Gelöscht: uebernahme/.probe-1800000000000-state",
                "Gelöscht: uebernahme/.probe-1800000000000.db", "Gelöscht: uebernahme/.vor-zurueck-$stempel.db.tmp",
                "Gelöscht: uebernahme/.vor-zurueck-$stempel.db.tmp-wal",
            ),
            geloescht,
        )
        assertEquals(emptyList(), dateien("."))
        assertEquals(bleiben, dateien("vorher-") + dateien("lauf-"))
        assertTrue(text.contains("absdatabase.sqlite") && text.contains("vorher-"), text)
        assertFalse(text.contains(stateDir.toString()), "keine absoluten Pfade")

        // Zweiter Lauf: nichts mehr da, trotzdem ok.
        val (code2, _) = befehl("--aufraeumen")
        assertEquals(Ausgang.OK, code2)
        assertEquals(emptyList(), aufraeumen(ort))
        // --zurueck braucht die Kopie nicht.
        jetzt += 60_000
        assertEquals(start, zurueck(ort, einst, uhr).lauf)
    }

    @Test
    fun aufraeumenVerweigertBeiLaufendemServer() {
        bestand()
        Dienstsperre.nehmen(stateDir)!!.use {
            assertEquals(Ausgang.SERVER_LAEUFT, befehl("--aufraeumen").first)
        }
        assertTrue(Files.isRegularFile(ort.kopie))
    }

    /** F25, F28: Die Hilfe sagt, dass ABS nie beschrieben wird und was nach dem Aufräumen liegen bleibt. */
    @Test
    fun hilfeNenntListeUndWasBleibt() {
        val (code, text) = befehl("--hilfe")
        assertEquals(Ausgang.OK, code)
        assertTrue(text.contains(ZURUECK_NUR_LISTE), text)
        assertTrue(text.contains(AUFRAEUMEN_BLEIBT), text)
    }
}
