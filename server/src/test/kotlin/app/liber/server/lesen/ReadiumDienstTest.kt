package app.liber.server.lesen

import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReadiumDienstTest {

    private val ordner: Path = Files.createTempDirectory("liber-readium")
    private val dienste = mutableListOf<ReadiumDienst>()

    @AfterTest
    fun aufraeumen() {
        dienste.forEach { it.stoppen() }
        ordner.toFile().deleteRecursively()
    }

    private fun dienst(programm: String, uhr: () -> Long = System::currentTimeMillis) =
        ReadiumDienst(programm, ordner, uhr).also { dienste += it }

    @Test
    fun pubPfadWieGemessen() {
        val datei = Files.createFile(ordner.resolve("Die_Verwandlung.epub"))
        assertEquals("RGllX1ZlcndhbmRsdW5nLmVwdWI", pubPfad(ordner, datei))
    }

    @Test
    fun pubPfadUnterordnerUndUmlaut() {
        val datei = Files.createDirectories(ordner.resolve("buecher/Kafka")).resolve("Schloß – Ä.epub")
        Files.createFile(datei)
        val pfad = pubPfad(ordner, datei)
        assertTrue(pfad.none { it == '=' || it == '+' || it == '/' }, pfad)
        val zurueck = String(java.util.Base64.getUrlDecoder().decode(pfad), Charsets.UTF_8)
        assertEquals("buecher/Kafka/Schloß – Ä.epub", zurueck)
    }

    @Test
    fun pubPfadAusserhalbVerboten() {
        val draussen = Files.createTempFile("liber-draussen", ".epub")
        try {
            assertFailsWith<PfadVerboten> { pubPfad(ordner, draussen) }
            // Auch über `..` aus dem Ordner hinaus.
            assertFailsWith<PfadVerboten> { pubPfad(ordner, ordner.resolve("..").resolve(draussen.fileName)) }
        } finally {
            Files.deleteIfExists(draussen)
        }
    }

    @Test
    fun ohneProgrammNull() = runBlocking {
        var jetzt = 1_000_000L
        val d = dienst("/gibt/es/nicht") { jetzt }
        assertNull(d.basis())
        assertEquals(1, d.startVersuche)
        jetzt += 29_000
        assertNull(d.basis())
        assertEquals(1, d.startVersuche, "vor 30 s kein neuer Startversuch")
        jetzt += 1_000
        assertNull(d.basis())
        assertEquals(2, d.startVersuche, "nach 30 s neuer Startversuch")
    }

    @Test
    fun startetEchtesReadium() = runBlocking {
        val programm = readiumProgramm()
        val epub = TestEpub.schreiben(ordner.resolve("Laterne.epub"))
        val basis = assertNotNull(dienst(programm).basis())
        assertTrue(basis.matches(Regex("http://127\\.0\\.0\\.1:\\d+/webpub")), basis)
        val (status, manifest) = holen("$basis/${pubPfad(ordner, epub)}/manifest.json")
        assertEquals(200, status, manifest)
        val readingOrder = manifest.substringAfter("\"readingOrder\"").substringBefore("]")
        assertTrue("\"href\":\"$KAPITEL_HREF\"" in readingOrder.replace(" ", ""), manifest)
    }

    @Test
    fun ohneMedienordnerNullMitWartezeit() = runBlocking {
        var jetzt = 1_000_000L
        // Programm egal: der Start scheitert schon am fehlenden Ordner, ohne Ausnahme nach aussen.
        val d = ReadiumDienst("/bin/true", ordner.resolve("fehlt"), { jetzt }).also { dienste += it }
        assertNull(d.basis())
        assertEquals(1, d.startVersuche)
        jetzt += 29_000
        assertNull(d.basis())
        assertEquals(1, d.startVersuche, "vor 30 s kein neuer Startversuch")
        jetzt += 1_000
        assertNull(d.basis())
        assertEquals(2, d.startVersuche, "nach 30 s neuer Startversuch")
    }

    @Test
    fun nachAbsturzNeuGestartet() = runBlocking {
        val programm = readiumProgramm()
        var jetzt = 1_000_000L
        val d = dienst(programm) { jetzt }
        assertNotNull(d.basis())
        val pid = assertNotNull(d.pid())
        // Lief der Prozess lange genug, startet der nächste Aufruf sofort neu.
        jetzt += 60_000
        abschiessen(pid)
        val neu = assertNotNull(d.basis(), "nach dem Absturz wieder gestartet")
        assertNotEquals(pid, d.pid())
        assertEquals(2, d.startVersuche)
        // Der neue Prozess antwortet; jede HTTP-Statusnummer genügt.
        assertTrue(holen(neu.removeSuffix("/webpub") + "/").first in 100..599)
    }

    @Test
    fun fruehAbsturzKurzeWartezeit() = runBlocking {
        val programm = readiumProgramm()
        var jetzt = 1_000_000L
        val d = dienst(programm) { jetzt }
        assertNotNull(d.basis())
        // Absturz kurz nach dem Start: 5 s Pause, damit nicht jede Anfrage einen Start bezahlt.
        jetzt += 1_000
        abschiessen(assertNotNull(d.pid()))
        assertNull(d.basis())
        assertEquals(1, d.startVersuche, "kein sofortiger Neustart nach frühem Absturz")
        jetzt += 4_900
        assertNull(d.basis())
        assertEquals(1, d.startVersuche)
        jetzt += 100
        assertNotNull(d.basis(), "nach 5 s wieder gestartet")
        assertEquals(2, d.startVersuche)
    }

    /** Ausführbares Shell-Skript als Ersatz für `readium`. */
    private fun skript(name: String, inhalt: String): String {
        val datei = Files.createTempDirectory("liber-skript").resolve(name)
        Files.writeString(datei, "#!/bin/sh\n$inhalt\n")
        datei.toFile().setExecutable(true)
        return datei.toString()
    }

    @Test
    fun fassungAusVersion() {
        val programm = skript("readium", "echo \"readium version v9.9.9 (test)\"; echo zweite Zeile")
        assertEquals("readium version v9.9.9 (test)", dienst(programm).fassung())
    }

    @Test
    fun fassungOhneProgrammIstDerPfad() {
        assertEquals("/gibt/es/nicht", dienst("/gibt/es/nicht").fassung())
        // Antwortet nicht mit Erfolg: ebenfalls der (echte) Pfad.
        val kaputt = skript("readium", "exit 3")
        assertEquals(Path.of(kaputt).toRealPath().toString(), dienst(kaputt).fassung())
    }

    @Test
    fun fassungEchtesReadium() {
        val programm = readiumProgramm()
        assertTrue(dienst(programm).fassung().startsWith("readium version v"), dienst(programm).fassung())
    }

    @Test
    fun unterbrochenerStartBehaeltInterrupt() {
        // Lauscht nie: der Start wartet bis zu 10 s auf eine Antwort.
        val programm = skript("readium", "read x")
        val d = dienst(programm)
        var ergebnis: Boolean? = null
        var unterbrochen = false
        val t = Thread {
            ergebnis = d.startenOderFalse()
            unterbrochen = Thread.currentThread().isInterrupted
        }
        t.start()
        Thread.sleep(500)
        t.interrupt()
        t.join(5_000)
        assertTrue(!t.isAlive, "Start hängt trotz Interrupt")
        assertEquals(false, ergebnis)
        assertTrue(unterbrochen, "Interrupt-Flag geschluckt")
        // Kein halb gestarteter Prozess bleibt zurück.
        assertTrue(ProcessHandle.current().children().noneMatch { it.info().commandLine().orElse("").contains(programm) })
    }

    private fun abschiessen(pid: Long) {
        ProcessHandle.of(pid).ifPresent { it.destroyForcibly(); it.onExit().get() }
    }

    private fun readiumProgramm(): String {
        val programm = System.getProperty("liber.readium")
        assumeTrue("liber.readium nicht gesetzt (READIUM=…/bin/readium)", !programm.isNullOrBlank())
        return programm!!
    }

    private fun holen(url: String): Pair<Int, String> {
        val verbindung = URI(url).toURL().openConnection() as HttpURLConnection
        return try {
            val status = verbindung.responseCode
            val strom = if (status < 400) verbindung.inputStream else verbindung.errorStream
            status to (strom?.bufferedReader()?.readText() ?: "")
        } finally {
            verbindung.disconnect()
        }
    }
}
