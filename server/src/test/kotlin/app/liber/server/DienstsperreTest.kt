package app.liber.server

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DienstsperreTest {

    private val stateDir = Files.createTempDirectory("liber-sperre")

    @Test
    fun zweiteSperreScheitert() {
        val erste = assertNotNull(Dienstsperre.nehmen(stateDir))
        erste.use {
            assertTrue(Files.exists(stateDir.resolve(Dienstsperre.DATEI)))
            assertNull(Dienstsperre.nehmen(stateDir))
        }
    }

    @Test
    fun nachSchliessenFrei() {
        assertNotNull(Dienstsperre.nehmen(stateDir)).close()
        val wieder = Dienstsperre.nehmen(stateDir)
        assertNotNull(wieder)
        wieder.close()
    }

    /**
     * Unter Linux gibt das Schliessen irgendeines Kanals auf die Datei alle Sperren des Prozesses frei. Ein
     * gescheitertes zweites `nehmen` darf die erste Sperre darum nicht lösen: Ein anderer Prozess scheitert weiter.
     */
    @Test
    fun zweiterVersuchLoestSperreNicht() {
        val erste = assertNotNull(Dienstsperre.nehmen(stateDir))
        erste.use {
            assertNull(Dienstsperre.nehmen(stateDir))
            assertEquals(0, kindVersucht(stateDir), "anderer Prozess bekam die Sperre")
        }
        assertEquals(1, kindVersucht(stateDir), "nach close() muss ein anderer Prozess sie bekommen")
    }

    /** Startet eine zweite JVM mit [sperreVersuchen]; 0 = Sperre besetzt, 1 = bekommen. */
    private fun kindVersucht(ordner: Path): Int {
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val kind = ProcessBuilder(
            java, "-cp", System.getProperty("java.class.path"), "app.liber.server.DienstsperreTestKt", ordner.toString(),
        ).redirectErrorStream(true).start()
        check(kind.waitFor(60, TimeUnit.SECONDS)) { "Kindprozess hängt" }
        return kind.exitValue()
    }

    @Test
    fun legtFehlendenOrdnerAn() {
        val neu = stateDir.resolve("neu")
        assertNotNull(Dienstsperre.nehmen(neu)).close()
    }
}

/** Einstieg des Kindprozesses in [DienstsperreTest.zweiterVersuchLoestSperreNicht]. */
fun main(args: Array<String>) {
    val sperre = Dienstsperre.nehmen(Path.of(args[0]))
    sperre?.close()
    kotlin.system.exitProcess(if (sperre == null) 0 else 1)
}
