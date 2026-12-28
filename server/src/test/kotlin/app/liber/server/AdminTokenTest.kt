package app.liber.server

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** `ABS_ADMIN_TOKEN_FILE`: höchstens 4 KB, getrimmt, leer oder unlesbar = kein Token. */
class AdminTokenTest {
    private val ordner: Path = Files.createTempDirectory("liber-token")

    @AfterTest
    fun aufraeumen() {
        ordner.toFile().deleteRecursively()
    }

    private fun datei(inhalt: String, rechte: String = "rw-------"): Path {
        val p = ordner.resolve("token")
        Files.writeString(p, inhalt)
        Files.setPosixFilePermissions(p, PosixFilePermissions.fromString(rechte))
        return p
    }

    @Test
    fun liestGetrimmt() {
        assertEquals("TEST-TOKEN", adminTokenLesen(datei("  TEST-TOKEN\n")))
    }

    @Test
    fun leerFehltOderZuGross() {
        assertNull(adminTokenLesen(datei(" \n")))
        assertNull(adminTokenLesen(ordner.resolve("gibt-es-nicht")))
        assertNull(adminTokenLesen(datei("x".repeat(4097))))
        assertEquals(4096, adminTokenLesen(datei("x".repeat(4096)))?.length)
    }

    @Test
    fun fuerAlleLesbarGehtMitWarnung() {
        // Nur eine Warnung im Log; der Betrieb läuft weiter.
        assertEquals("TEST-TOKEN", adminTokenLesen(datei("TEST-TOKEN", "rw-r--r--")))
    }
}
