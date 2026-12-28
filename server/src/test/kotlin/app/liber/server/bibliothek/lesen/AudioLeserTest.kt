package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.Reihe
import app.liber.server.bibliothek.TestMedien
import app.liber.server.bibliothek.braucht
import app.liber.server.bibliothek.scan.DateiArt
import app.liber.server.bibliothek.scan.GefundeneDatei
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AudioLeserTest {
    private val ordner: Path = Files.createTempDirectory("liber-audio")
    private val leser = AudioLeser()

    @BeforeTest
    fun werkzeuge() {
        braucht("ffmpeg")
        braucht("ffprobe")
    }

    @AfterTest
    fun aufraeumen() {
        ordner.toFile().deleteRecursively()
    }

    @Test
    fun m4bMitKapitelnEchtGeprobt() {
        val datei = TestMedien.audio(
            ordner.resolve("buch.m4b"),
            sekunden = 3.0,
            tags = mapOf("album" to "Die Gezeitenuhr", "artist" to "Ada Beispiel", "narrator" to "Nora Sprecherin"),
            kapitel = listOf(0.0 to "Anfang", 1.0 to "Mitte; mit = Zeichen", 2.0 to "Schluss"),
        )
        val p = leser.proben(datei)
        assertEquals(3.0, p.dauer, 0.1)
        assertEquals(listOf("Anfang", "Mitte; mit = Zeichen", "Schluss"), p.kapitel.map { it.titel })
        assertEquals(1.0, p.kapitel[1].start, 0.01)
        assertEquals(2.0, p.kapitel[1].ende, 0.01)
        assertFalse(p.hatBild)

        val aufbau = hoerbuchBauen(listOf(gefunden(datei) to p))
        assertEquals("Die Gezeitenuhr", aufbau.meta.titel)
        assertEquals(listOf("Ada Beispiel"), aufbau.meta.autoren)
        assertEquals(listOf("Nora Sprecherin"), aufbau.meta.sprecher)
        assertEquals(3, aufbau.kapitel.size)
    }

    @Test
    fun mp3TagsEchtGeprobt() {
        val datei = TestMedien.audio(
            ordner.resolve("-07 Teil.mp3"),
            tags = mapOf(
                "album" to "Der Leuchtturm", "title" to "Teil sieben", "album_artist" to "Carla Muster",
                "narrator" to "Emil Stimme", "track" to "7/12", "disc" to "2/3",
                "series" to "Küstenreihe", "series-part" to "4", "date" to "2021",
            ),
        )
        val p = leser.proben(datei)
        assertEquals(2.0, p.dauer, 0.1)
        assertEquals(7, p.track)
        assertEquals(2, p.disc)
        assertEquals("Emil Stimme", p.tags["narrator"])
        assertTrue(p.kapitel.isEmpty())

        val meta = hoerbuchBauen(listOf(gefunden(datei) to p)).meta
        assertEquals("Der Leuchtturm", meta.titel)
        assertEquals(listOf("Carla Muster"), meta.autoren)
        assertEquals(listOf("Emil Stimme"), meta.sprecher)
        assertEquals(listOf(Reihe("Küstenreihe", "4")), meta.reihen)
        assertEquals("2021", meta.jahr)
    }

    @Test
    fun eingebettetesBildKommt() {
        for (endung in listOf("mp3", "m4b")) {
            val datei = TestMedien.audio(ordner.resolve("bild.$endung"), mitBild = true)
            val p = leser.proben(datei)
            assertTrue(p.hatBild, endung)
            assertContentEquals(TestMedien.audioBildBytes, leser.bild(datei), endung)
        }
        val ohne = TestMedien.audio(ordner.resolve("ohne.mp3"))
        assertFalse(leser.proben(ohne).hatBild)
        assertNull(leser.bild(ohne))
    }

    @Test
    fun muellIstUngueltig() {
        val muell = ordner.resolve("kaputt.mp3")
        Files.write(muell, ByteArray(4096) { (it * 31 % 251).toByte() })
        assertFailsWith<UngueltigeDatei> { leser.proben(muell) }
        assertNull(leser.bild(muell))
        assertFailsWith<UngueltigeDatei> { leser.proben(ordner.resolve("fehlt.mp3")) }
        val leer = Files.createFile(ordner.resolve("leer.m4b"))
        assertFailsWith<UngueltigeDatei> { leser.proben(leer) }
    }

    @Test
    fun ffprobeZeitlimitWirdUngueltig() {
        val pidDatei = ordner.resolve("pid")
        val kindDatei = ordner.resolve("kind")
        val skript = ordner.resolve("haengt.sh")
        Files.writeString(
            skript,
            "#!/bin/sh\necho \$\$ > '$pidDatei'\nsleep 60 &\necho \$! > '$kindDatei'\nwait\n",
        )
        Files.setPosixFilePermissions(skript, PosixFilePermissions.fromString("rwx------"))
        val haengend = AudioLeser(ffprobe = skript.toString(), zeitlimitMs = 500)
        val datei = TestMedien.audio(ordner.resolve("gut.mp3"))

        val beginn = System.nanoTime()
        assertFailsWith<UngueltigeDatei> { haengend.proben(datei) }
        val dauerMs = (System.nanoTime() - beginn) / 1_000_000
        assertTrue(dauerMs < 5_000, "dauerte $dauerMs ms")

        for (pid in listOf(Files.readString(pidDatei).trim().toLong(), Files.readString(kindDatei).trim().toLong())) {
            val handle = ProcessHandle.of(pid)
            // Kurz Zeit lassen, bis der Kernel das Ende meldet.
            val frist = System.nanoTime() + 2_000_000_000L
            while (handle.map { it.isAlive }.orElse(false) && System.nanoTime() < frist) Thread.sleep(20)
            assertFalse(handle.map { it.isAlive }.orElse(false), "Prozess $pid läuft noch")
        }
    }

    @Test
    fun zuVielAusgabeIstUngueltig() {
        val skript = ordner.resolve("viel.sh")
        Files.writeString(skript, "#!/bin/sh\nexec yes\n")
        Files.setPosixFilePermissions(skript, PosixFilePermissions.fromString("rwx------"))
        val beginn = System.nanoTime()
        assertFailsWith<UngueltigeDatei> { ausfuehren(listOf(skript.toString()), zeitlimitMs = 10_000, maxBytes = 1024) }
        assertTrue((System.nanoTime() - beginn) / 1_000_000 < 5_000)
    }

    private fun gefunden(datei: Path) =
        GefundeneDatei(datei.fileName.toString(), datei, DateiArt.AUDIO, Files.size(datei), 0, null, null)
}
