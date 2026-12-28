package app.liber.app.verwaltung

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.max

/** Wie `MAX_COVER_BYTES` am Server: 10 MiB. */
const val MAX_COVER_BYTES = 10L * 1024 * 1024

/** Gleiche Texte wie Server und Web (413/415). */
const val COVER_ZU_GROSS = "Cover zu gross (höchstens 10 MB)"
const val COVER_FALSCHER_TYP = "Nur JPEG, PNG oder WebP"

/** Was ABS als Cover kennt (`globals.SupportedImageTypes`); alles andere wandelt die App in JPEG um. */
private val COVER_TYPEN = setOf("image/jpeg", "image/png", "image/webp")

/** Längste Kante eines umgewandelten Covers. */
private const val MAX_KANTE = 2000

/** Ein Cover lässt sich nicht vorbereiten; [message] ist der Text für den Benutzer. */
class CoverFehler(meldung: String) : Exception(meldung)

/** true, wenn das Bild nicht so hochgeladen werden kann: anderer Typ (HEIC, ohne Typ …) oder grösser als 10 MiB. */
fun brauchtUmwandlung(mime: String?, groesse: Long): Boolean =
    mime?.lowercase() !in COVER_TYPEN || groesse > MAX_COVER_BYTES

/**
 * Bytes und Typ für den Cover-Upload aus [uri]. JPEG/PNG/WebP bis 10 MiB gehen unverändert; sonst wird das Bild
 * dekodiert (längste Kante höchstens 2000) und als JPEG (Qualität 90) neu geschrieben. Wirft [CoverFehler].
 */
suspend fun coverVorbereiten(kontext: Context, uri: Uri): Pair<ByteArray, String> = withContext(Dispatchers.IO) {
    val aufloeser = kontext.contentResolver
    val mime = aufloeser.getType(uri)
    if (mime?.lowercase() in COVER_TYPEN) {
        // Höchstens eine Byte über der Grenze lesen: grösser heisst ohnehin umwandeln.
        val bytes = try {
            aufloeser.openInputStream(uri)?.use { it.hoechstens(MAX_COVER_BYTES + 1) }
        } catch (e: IOException) {
            null
        } ?: throw CoverFehler("Bild konnte nicht gelesen werden")
        if (!brauchtUmwandlung(mime, bytes.size.toLong())) return@withContext bytes to mime!!.lowercase()
    }
    val bild = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(aufloeser, uri)) { decoder, info, _ ->
            val gross = max(info.size.width, info.size.height)
            if (gross > MAX_KANTE) {
                val faktor = MAX_KANTE.toDouble() / gross
                decoder.setTargetSize(
                    (info.size.width * faktor).toInt().coerceAtLeast(1),
                    (info.size.height * faktor).toInt().coerceAtLeast(1),
                )
            }
            // Bitmap.compress braucht ein Software-Bitmap.
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } catch (e: IOException) {
        throw CoverFehler("Bild konnte nicht gelesen werden")
    } catch (e: IllegalArgumentException) {
        throw CoverFehler("Bild konnte nicht gelesen werden")
    }
    // JPEG kennt keine Transparenz: auf Weiss legen statt auf Schwarz.
    val flach = Bitmap.createBitmap(bild.width, bild.height, Bitmap.Config.ARGB_8888)
    Canvas(flach).apply {
        drawColor(Color.WHITE)
        drawBitmap(bild, 0f, 0f, null)
    }
    bild.recycle()
    val aus = ByteArrayOutputStream()
    flach.compress(Bitmap.CompressFormat.JPEG, 90, aus)
    flach.recycle()
    val jpeg = aus.toByteArray()
    if (jpeg.size > MAX_COVER_BYTES) throw CoverFehler(COVER_ZU_GROSS)
    jpeg to "image/jpeg"
}

/** Liest höchstens [grenze] Bytes. */
private fun InputStream.hoechstens(grenze: Long): ByteArray {
    val aus = ByteArrayOutputStream()
    val puffer = ByteArray(64 * 1024)
    var gelesen = 0L
    while (gelesen < grenze) {
        val n = read(puffer, 0, minOf(puffer.size.toLong(), grenze - gelesen).toInt())
        if (n < 0) break
        aus.write(puffer, 0, n)
        gelesen += n
    }
    return aus.toByteArray()
}
