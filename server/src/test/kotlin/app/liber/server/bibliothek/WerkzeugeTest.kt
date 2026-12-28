package app.liber.server.bibliothek

import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class WerkzeugeTest {

    @Test
    fun ffprobeUndFfmpegLaufen() {
        braucht(Werkzeuge.ffprobe)
        braucht(Werkzeuge.ffmpeg)
    }

    @Test
    fun fehlendesProgrammIstNichtVorhanden() {
        assertFalse(Werkzeuge.vorhanden("liber-gibt-es-nicht-${System.nanoTime()}"))
    }

    @Test
    fun leereUmgebungGibtVorgabe() {
        // `FFPROBE=` (leer) oder nur Leerzeichen: das Programm im PATH, nicht "" als Programmname.
        assertEquals("ffprobe", Werkzeuge.programm(null, "ffprobe"))
        assertEquals("ffprobe", Werkzeuge.programm("", "ffprobe"))
        assertEquals("unrar", Werkzeuge.programm("  ", "unrar"))
        assertEquals("/nix/store/x/bin/ffmpeg", Werkzeuge.programm("/nix/store/x/bin/ffmpeg", "ffmpeg"))
    }

    @Test
    fun pdfboxLaedt() {
        val bytes = ByteArrayOutputStream().use { aus ->
            PDDocument().use { dok ->
                dok.addPage(PDPage())
                dok.save(aus)
            }
            aus.toByteArray()
        }
        Loader.loadPDF(bytes).use { assertEquals(1, it.numberOfPages) }
    }
}
