package app.liber.server.uebernahme

import app.liber.server.Dienstsperre
import app.liber.server.Einstellungen
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.WurzelArt
import app.liber.server.bibliothek.ftsText
import app.liber.server.bibliothek.lesen.Extraktion
import app.liber.server.bibliothek.scan.Scanner
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BefehlTest {

    private val stateDir = Files.createTempDirectory("liber-befehl")
    private val einst = Einstellungen(port = 0, absUrl = "", medienDir = stateDir, cacheDir = stateDir, stateDir = stateDir)
    private val aus = ByteArrayOutputStream()
    private val fehler = ByteArrayOutputStream()

    private fun aufrufen(vararg args: String): Int =
        uebernahmeBefehl(args.toList(), einst, PrintStream(aus, true, Charsets.UTF_8), fehler = PrintStream(fehler, true, Charsets.UTF_8))

    @Test
    fun ohneArgumentHilfe() {
        assertEquals(Ausgang.AUFRUF, aufrufen())
        val text = aus.toString(Charsets.UTF_8)
        assertTrue(text.contains("nie in Syncthing"), text)
        assertTrue(
            text.contains(
                "Die Kopie enthält Passwort-Hashes und Tokens: nie ins Repo, nie in Syncthing, " +
                    "nach dem Umschalten mit --aufraeumen löschen.",
            ),
            text,
        )
        assertTrue(text.contains(UebernahmeOrt(stateDir).kopie.toString()), text)
        for (option in listOf("--probe", "--json", "--echt", "--zurueck", "--aufraeumen", "--neu-lesen", "--sperre-pruefen", "--hilfe")) {
            assertTrue(text.contains(option), option)
        }
    }

    @Test
    fun unbekanntesArgumentGibtHilfe() {
        assertEquals(Ausgang.AUFRUF, aufrufen("--quatsch"))
        assertTrue(aus.toString(Charsets.UTF_8).contains("nie in Syncthing"))
        assertTrue(fehler.toString(Charsets.UTF_8).contains("--quatsch"))
        assertEquals(Ausgang.AUFRUF, aufrufen("--json"))
    }

    @Test
    fun hilfeGibtOk() {
        assertEquals(Ausgang.OK, aufrufen("--hilfe"))
        assertTrue(aus.toString(Charsets.UTF_8).contains("nie in Syncthing"))
    }

    @Test
    fun ausgangsCodes() {
        assertEquals(listOf(0, 1, 2, 3), listOf(Ausgang.OK, Ausgang.ABWEICHUNG, Ausgang.AUFRUF, Ausgang.SERVER_LAEUFT))
    }

    /**
     * Fix-Welle I2: `--sperre-pruefen` prüft nur die Dienstsperre (Rauchtest des Exit-Codes): 3 bei laufendem
     * Server, sonst 0. Es liest keine Kopie und schreibt nichts in den Übernahme-Ordner oder nach `liber.db`.
     */
    @Test
    fun sperrePruefenNurDieSperre() {
        Dienstsperre.nehmen(stateDir)!!.use {
            assertEquals(Ausgang.SERVER_LAEUFT, aufrufen("--sperre-pruefen"))
        }
        assertEquals(SERVER_LAEUFT_TEXT, fehler.toString(Charsets.UTF_8).trim())
        assertEquals(Ausgang.OK, aufrufen("--sperre-pruefen"))
        assertEquals(SPERRE_FREI, aus.toString(Charsets.UTF_8).trim())
        assertFalse(Files.exists(UebernahmeOrt(stateDir).ordner))
        assertFalse(Files.exists(stateDir.resolve("liber.db")))
        // Die Sperre ist danach wieder frei.
        Dienstsperre.nehmen(stateDir)!!.close()
    }

    /**
     * Fix-Welle M2: Ein unerwarteter Fehler (hier AccessDeniedException beim Löschen, ihre Meldung ist der absolute
     * Pfad) endet mit Exit 1 und nur der Fehlerart auf stderr, ohne Pfad und ohne Stacktrace (Review Focus 5).
     */
    @Test
    fun unerwarteterFehlerNurMitFehlerart() {
        val ort = UebernahmeOrt(stateDir)
        Files.createDirectory(ort.ordner)
        Files.writeString(ort.kopie, "kopie")
        Files.setPosixFilePermissions(ort.ordner, PosixFilePermissions.fromString("r-x------"))
        try {
            assertEquals(Ausgang.ABWEICHUNG, aufrufen("--aufraeumen"))
        } finally {
            Files.setPosixFilePermissions(ort.ordner, PosixFilePermissions.fromString("rwx------"))
        }
        val text = fehler.toString(Charsets.UTF_8)
        assertEquals(UNERWARTET_TEXT.format("AccessDeniedException"), text.trim())
        assertFalse(text.contains(stateDir.toString()), text)
        assertTrue(Files.exists(ort.kopie))
    }

    // --- --neu-lesen (Task 2) ---

    /** Medien unter einem eigenen Temp-Ordner, `liber.db` im State (wie im Betrieb: der Server hat sie angelegt). */
    private val medien: Path = Files.createDirectories(stateDir.resolve("medien"))
    private val buecherPfad: Path = Files.createDirectories(medien.resolve("buecher"))
    private val einstMedien = einst.copy(medienDir = medien, buecherDir = buecherPfad, hoerbuecherDir = medien.resolve("hoerbuecher"))

    private fun neuLesen(): Int =
        uebernahmeBefehl(listOf("--neu-lesen"), einstMedien, PrintStream(aus, true, Charsets.UTF_8), fehler = PrintStream(fehler, true, Charsets.UTF_8))

    /** Erster Scan wie durch den Server; danach veraltete Autoren in der Zeile. Gibt die Buch-ID. */
    private fun bibliothekMitVeraltetemBuch(): String = AnfrageDb(stateDir.resolve("liber.db")).use { anfragen ->
        val db = BibliothekDb(anfragen)
        TestMedien.epub(buecherPfad.resolve("Leuchtfeuer.epub"), autor = "Ada Beispiel")
        val scanner = Scanner(db, listOf(db.wurzel(buecherPfad, WurzelArt.BUECHER)), Extraktion(), CoverAblage(stateDir, stateDir.resolve("cache")))
        runBlocking { scanner.vollscan() }
        val z = db.zeilen().single()
        db.speichern(z.copy(buch = z.buch.copy(autoren = listOf("Veraltet"))), db.dateien(z.buch.id), null, null, ftsText(z.buch))
        z.buch.id
    }

    private fun autoren(id: String): List<String> = AnfrageDb(stateDir.resolve("liber.db")).use { BibliothekDb(it).zeile(id)!!.buch.autoren }

    @Test
    fun neuLesenVerweigertBeiLaufendemServer() {
        val id = bibliothekMitVeraltetemBuch()
        Dienstsperre.nehmen(stateDir)!!.use {
            assertEquals(Ausgang.SERVER_LAEUFT, neuLesen())
        }
        assertTrue(fehler.toString(Charsets.UTF_8).contains(SERVER_LAEUFT_TEXT), fehler.toString(Charsets.UTF_8))
        assertEquals(listOf("Veraltet"), autoren(id), "nichts geändert")
    }

    @Test
    fun neuLesenLiestAllesNeu() {
        val id = bibliothekMitVeraltetemBuch()
        TestMedien.epub(buecherPfad.resolve("Dazu.epub"), titel = "Dazu")
        assertEquals(Ausgang.OK, neuLesen(), fehler.toString(Charsets.UTF_8))
        assertEquals(listOf("Ada Beispiel"), autoren(id))
        val bericht = aus.toString(Charsets.UTF_8)
        assertTrue(bericht.contains("geändert 1"), bericht)
        assertTrue(bericht.contains("neu 0"), bericht)
        assertTrue(bericht.contains("zurückgestellt 1"), bericht)
        assertFalse(bericht.contains(stateDir.toString()), "keine absoluten Pfade im Bericht")
        // Kein neues Buch, und die Sperre ist danach wieder frei.
        assertEquals(1, AnfrageDb(stateDir.resolve("liber.db")).use { BibliothekDb(it).zeilen().size })
        Dienstsperre.nehmen(stateDir)!!.close()
    }

    @Test
    fun neuLesenUngueltigGibtAbweichung() {
        bibliothekMitVeraltetemBuch()
        Files.writeString(buecherPfad.resolve("Kaputt.epub"), "kein zip")
        // Das kaputte Buch erst über einen Scan anlegen, sonst wartet es nur.
        AnfrageDb(stateDir.resolve("liber.db")).use { anfragen ->
            val db = BibliothekDb(anfragen)
            val scanner = Scanner(db, listOf(db.wurzel(buecherPfad, WurzelArt.BUECHER)), Extraktion(), CoverAblage(stateDir, stateDir.resolve("cache")))
            runBlocking { scanner.vollscan() }
        }
        assertEquals(Ausgang.ABWEICHUNG, neuLesen())
        assertTrue(aus.toString(Charsets.UTF_8).contains("ungültig 1"), aus.toString(Charsets.UTF_8))
    }

    @Test
    fun neuLesenOhneDatenbank() {
        assertEquals(Ausgang.ABWEICHUNG, neuLesen())
        assertFalse(Files.exists(stateDir.resolve("liber.db")), "legt keine leere liber.db an")
        assertTrue(fehler.toString(Charsets.UTF_8).contains("liber.db"))
    }
}
