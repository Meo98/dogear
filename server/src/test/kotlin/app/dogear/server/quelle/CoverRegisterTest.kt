package app.dogear.server.quelle

import app.dogear.server.anfrage.AnfrageDb
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CoverRegisterTest {

    private val pfad = "/api/covers/hardcover_1001?url=aHR0cHM6Ly9leGFtcGxlLnRlc3QvY292ZXIuanBn"

    @Test
    fun nachNeustartBleibtCoverAbrufbar() {
        // Neustart-Szenario: gleicher STATE_DIR, aber neues Register (leerer Speicher, neuer Prozess).
        val dir = Files.createTempDirectory("dogear-cover")
        val db1 = AnfrageDb(dir.resolve("dogear.db"))
        val id = checkNotNull(CoverRegister(coverSchluessel(dir), CoverDb(db1)).merken(pfad))
        db1.close()

        val db2 = AnfrageDb(dir.resolve("dogear.db"))
        val neu = CoverRegister(coverSchluessel(dir), CoverDb(db2))
        assertEquals(pfad, neu.pfad(id))
        // Stabiler Schlüssel: derselbe Pfad bekommt nach dem Neustart dieselbe ID (App-Bildcache bleibt gültig).
        assertEquals(id, neu.merken(pfad))
        db2.close()
    }

    @Test
    fun ohneSpeicherNachNeustartUnbekannt() {
        val id = checkNotNull(CoverRegister().merken(pfad))
        assertNull(CoverRegister().pfad(id))
    }

    @Test
    fun schluesselDateiNurFuerBesitzer() {
        val dir = Files.createTempDirectory("dogear-cover")
        val a = coverSchluessel(dir)
        val datei = dir.resolve(COVER_SCHLUESSEL_DATEI)
        assertEquals(
            setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            Files.getPosixFilePermissions(datei),
        )
        assertEquals(32, a.size)
        assertContentEquals(a, coverSchluessel(dir))
    }

    @Test
    fun kaputteSchluesselDateiWirdErsetzt() {
        val dir = Files.createTempDirectory("dogear-cover")
        Files.write(dir.resolve(COVER_SCHLUESSEL_DATEI), byteArrayOf(1, 2, 3))
        val a = coverSchluessel(dir)
        assertEquals(32, a.size)
        assertContentEquals(a, coverSchluessel(dir))
    }

    @Test
    fun fremdePfadeWerdenNichtGemerkt() {
        val dir = Files.createTempDirectory("dogear-cover")
        val db = AnfrageDb(dir.resolve("dogear.db"))
        val reg = CoverRegister(coverSchluessel(dir), CoverDb(db))
        assertNull(reg.merken("https://evil.test/x.jpg"))
        assertNull(reg.pfad("unbekannt"))
        db.close()
    }
}
