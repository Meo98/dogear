package app.liber.app.verwaltung

import kotlin.test.Test
import kotlin.test.assertEquals

class CoverVorbereitenTest {
    // Jedes Bild wird neu kodiert, damit EXIF (GPS, Kamera, Aufnahmezeit) nie an ABS geht.

    @Test
    fun `jpegBleibtJpeg`() {
        assertEquals("image/jpeg", coverZielTyp("image/jpeg", hatAlpha = false))
        assertEquals("image/jpeg", coverZielTyp("IMAGE/JPEG", hatAlpha = false))
    }

    @Test
    fun `pngBleibtPng`() {
        // Auch ohne Transparenz: ein PNG (z. B. ein gezeichnetes Cover) nicht verlustbehaftet machen.
        assertEquals("image/png", coverZielTyp("image/png", hatAlpha = false))
        assertEquals("image/png", coverZielTyp("image/png", hatAlpha = true))
    }

    @Test
    fun `webpNachTransparenz`() {
        assertEquals("image/png", coverZielTyp("image/webp", hatAlpha = true))
        assertEquals("image/jpeg", coverZielTyp("image/webp", hatAlpha = false))
    }

    @Test
    fun `heicUndUnbekanntWerdenJpeg`() {
        for (mime in listOf("image/heic", "image/heif", "image/gif", null)) {
            // Transparenz geht dabei auf Weiss (JPEG kennt keine).
            assertEquals("image/jpeg", coverZielTyp(mime, hatAlpha = false), "$mime")
            assertEquals("image/jpeg", coverZielTyp(mime, hatAlpha = true), "$mime")
        }
    }

    @Test
    fun `grenzeWieServer`() {
        assertEquals(10L * 1024 * 1024, MAX_COVER_BYTES)
    }
}
