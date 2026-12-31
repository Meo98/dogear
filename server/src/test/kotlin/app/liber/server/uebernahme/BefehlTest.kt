package app.liber.server.uebernahme

import app.liber.server.Einstellungen
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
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
        for (option in listOf("--probe", "--json", "--echt", "--zurueck", "--aufraeumen", "--neu-lesen", "--hilfe")) {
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
}
