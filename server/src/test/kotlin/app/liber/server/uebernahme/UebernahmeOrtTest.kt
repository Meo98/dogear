package app.liber.server.uebernahme

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UebernahmeOrtTest {

    private val stateDir: Path = Files.createTempDirectory("liber-ort-state")
    private val ort = UebernahmeOrt(stateDir)
    private val verboten = listOf(Files.createTempDirectory("liber-ort-verboten"))

    /** Legt den Ordner mit [rechte] und (wenn [mitKopie]) eine Kopie an. */
    private fun richten(rechte: String = "rwx------", mitKopie: Boolean = true) {
        Files.createDirectory(ort.ordner)
        Files.setPosixFilePermissions(ort.ordner, PosixFilePermissions.fromString(rechte))
        if (mitKopie) Files.write(ort.kopie, byteArrayOf(1, 2, 3))
    }

    private fun unsicher(block: () -> Unit): UebernahmeFehler {
        val f = assertFailsWith<UebernahmeFehler> { block() }
        assertTrue(f.message!!.startsWith("ABS-Kopie liegt nicht sicher"), f.message)
        assertEquals(Ausgang.ABWEICHUNG, f.ausgang)
        return f
    }

    @Test
    fun festeNamen() {
        assertEquals(stateDir.resolve("uebernahme"), ort.ordner)
        assertEquals(stateDir.resolve("uebernahme/absdatabase.sqlite"), ort.kopie)
        assertEquals(stateDir.resolve("uebernahme/cover"), ort.coverKopie)
    }

    @Test
    fun fehlendeKopieMeldet() {
        val ohneOrdner = assertFailsWith<UebernahmeFehler> { ort.pruefen(verboten) }
        assertTrue(ohneOrdner.message!!.contains("liber-uebernahme-kopie"), ohneOrdner.message)

        richten(mitKopie = false)
        val ohneKopie = assertFailsWith<UebernahmeFehler> { ort.pruefen(verboten) }
        assertTrue(ohneKopie.message!!.contains("liber-uebernahme-kopie"), ohneKopie.message)
        assertTrue(ohneKopie.message!!.contains(ort.kopie.toString()), ohneKopie.message)
    }

    @Test
    fun ordnerNicht0700Abgelehnt() {
        richten(rechte = "rwxr-x---")
        unsicher { ort.pruefen(verboten) }
    }

    @Test
    fun ordnerAlsSymlinkAbgelehnt() {
        val woanders = Files.createTempDirectory("liber-ort-woanders")
        Files.setPosixFilePermissions(woanders, PosixFilePermissions.fromString("rwx------"))
        Files.write(woanders.resolve("absdatabase.sqlite"), byteArrayOf(1))
        Files.createSymbolicLink(ort.ordner, woanders)
        val f = unsicher { ort.pruefen(verboten) }
        assertFalse(f.message!!.contains(woanders.toString()), f.message)
    }

    @Test
    fun kopieAlsSymlinkAbgelehnt() {
        richten(mitKopie = false)
        val aussen = Files.createTempDirectory("liber-ort-aussen").resolve("live.sqlite")
        Files.write(aussen, byteArrayOf(1, 2, 3))
        Files.createSymbolicLink(ort.kopie, aussen)
        val f = unsicher { ort.pruefen(verboten) }
        // Nie den Pfad nennen, auf den der Link zeigt (F17).
        assertFalse(f.message!!.contains(aussen.toString()), f.message)
    }

    @Test
    fun kopieImSyncOrdnerAbgelehnt() {
        richten()
        Files.createDirectory(stateDir.resolve(".stfolder"))
        unsicher { ort.pruefen(verboten) }
    }

    @Test
    fun unterVerbotenemPfadAbgelehnt() {
        richten()
        unsicher { ort.pruefen(listOf(stateDir)) }
        unsicher { ort.pruefen(listOf(stateDir.parent)) }
    }

    @Test
    fun richtigerOrtGeht() {
        richten()
        assertEquals(ort.kopie, ort.pruefen(verboten))
    }
}
