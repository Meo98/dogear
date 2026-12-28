package app.liber.server.bibliothek.lesen

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** [ausfuehren] selbst; braucht weder ffmpeg noch ffprobe (darum nicht im [AudioLeserTest]). */
class ProzessTest {
    private val ordner: Path = Files.createTempDirectory("liber-prozess")

    @AfterTest
    fun aufraeumen() {
        ordner.toFile().deleteRecursively()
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
}
