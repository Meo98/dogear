package app.liber.app.verwaltung

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CoverVorbereitenTest {
    @Test
    fun `heicWirdUmgewandelt`() {
        assertTrue(brauchtUmwandlung("image/heic", 3_000_000))
        assertTrue(brauchtUmwandlung("image/heif", 1_000))
    }

    @Test
    fun `grossesJpegWirdUmgewandelt`() {
        assertTrue(brauchtUmwandlung("image/jpeg", MAX_COVER_BYTES + 1))
        // Genau an der Grenze geht es unverändert durch (wie am Server: höchstens 10 MiB).
        assertFalse(brauchtUmwandlung("image/jpeg", MAX_COVER_BYTES))
    }

    @Test
    fun `kleinesPngBleibt`() {
        assertFalse(brauchtUmwandlung("image/png", 500_000))
        assertFalse(brauchtUmwandlung("image/webp", 500_000))
        assertEquals(10L * 1024 * 1024, MAX_COVER_BYTES)
    }

    @Test
    fun `ohneMimeWirdUmgewandelt`() {
        assertTrue(brauchtUmwandlung(null, 1_000))
        assertTrue(brauchtUmwandlung("image/gif", 1_000))
    }
}
