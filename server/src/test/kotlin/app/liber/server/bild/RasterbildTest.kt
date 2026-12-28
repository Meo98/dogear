package app.liber.server.bild

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Magic-Bytes-Prüfung für Cover (E5), gemeinsam für alle Leser. */
class RasterbildTest {

    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    @Test
    fun jpegPngGifWebpSindRasterbilder() {
        assertTrue(istRasterbild(bytes(0xFF, 0xD8, 0xFF, 0xE0)))
        assertTrue(istRasterbild(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)))
        assertTrue(istRasterbild("GIF89a".toByteArray()))
        assertTrue(istRasterbild("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1)))
    }

    @Test
    fun svgKurzUndUnbekanntNicht() {
        assertFalse(istRasterbild("<svg xmlns=\"http://www.w3.org/2000/svg\"/>".toByteArray()))
        assertFalse(istRasterbild(ByteArray(0)))
        assertFalse(istRasterbild(bytes(0xFF, 0xD8)))
        // RIFF ohne WEBP (z. B. WAV) ist kein Bild.
        assertFalse(istRasterbild("RIFF\u0000\u0000\u0000\u0000WAVEfmt ".toByteArray(Charsets.ISO_8859_1)))
    }
}
