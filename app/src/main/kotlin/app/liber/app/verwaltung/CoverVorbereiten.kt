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
import kotlin.math.max

/** Wie `MAX_COVER_BYTES` am Server: 10 MiB. */
const val MAX_COVER_BYTES = 10L * 1024 * 1024

/** Gleiche Texte wie Server und Web (413/415). */
const val COVER_ZU_GROSS = "Cover zu gross (höchstens 10 MB)"
const val COVER_FALSCHER_TYP = "Nur JPEG, PNG oder WebP"

/** Längste Kante eines Covers nach dem Neu-Kodieren. */
private const val MAX_KANTE = 2000

/** Ein Cover lässt sich nicht vorbereiten; [message] ist der Text für den Benutzer. */
class CoverFehler(meldung: String) : Exception(meldung)

private const val NICHT_LESBAR = "Bild konnte nicht gelesen werden"

/**
 * Typ, in den ein Bild vom Typ [mime] neu kodiert wird: PNG bleibt PNG, WebP mit Transparenz wird PNG,
 * alles andere (JPEG, WebP ohne Transparenz, HEIC, unbekannt) wird JPEG.
 */
fun coverZielTyp(mime: String?, hatAlpha: Boolean): String = when (mime?.lowercase()) {
    "image/png" -> "image/png"
    "image/webp" -> if (hatAlpha) "image/png" else "image/jpeg"
    else -> "image/jpeg"
}

/**
 * Bytes und Typ für den Cover-Upload aus [uri]. Jedes Bild wird dekodiert (längste Kante höchstens 2000,
 * EXIF-Drehung angewandt) und neu geschrieben (siehe [coverZielTyp]); so gehen EXIF-Daten wie GPS-Position
 * oder Kamera nie mit. JPEG mit Qualität 90; ein PNG über 10 MiB wird doch JPEG. Wirft [CoverFehler].
 */
suspend fun coverVorbereiten(kontext: Context, uri: Uri): Pair<ByteArray, String> = withContext(Dispatchers.IO) {
    val aufloeser = kontext.contentResolver
    val (mime, bild) = try {
        val mime = aufloeser.getType(uri)
        val bild = ImageDecoder.decodeBitmap(ImageDecoder.createSource(aufloeser, uri)) { decoder, info, _ ->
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
        mime to bild
    } catch (e: IOException) {
        throw CoverFehler(NICHT_LESBAR)
    } catch (e: SecurityException) {
        // Die Leseberechtigung für die gewählte Datei ist weg (z. B. nach einem Neustart der Auswahl).
        throw CoverFehler(NICHT_LESBAR)
    } catch (e: RuntimeException) {
        // IllegalArgumentException, IllegalStateException und Ähnliches vom Decoder: kein Absturz.
        throw CoverFehler(NICHT_LESBAR)
    }
    try {
        kodieren(bild, coverZielTyp(mime, bild.hasAlpha()))
    } catch (e: CoverFehler) {
        throw e
    } catch (e: RuntimeException) {
        throw CoverFehler(NICHT_LESBAR)
    } finally {
        bild.recycle()
    }
}

/** Schreibt [bild] als [typ]; ein zu grosses PNG wird JPEG, ein zu grosses JPEG ist ein [CoverFehler]. */
private fun kodieren(bild: Bitmap, typ: String): Pair<ByteArray, String> {
    if (typ == "image/png") {
        val aus = ByteArrayOutputStream()
        bild.compress(Bitmap.CompressFormat.PNG, 100, aus)
        if (aus.size() <= MAX_COVER_BYTES) return aus.toByteArray() to "image/png"
    }
    // JPEG kennt keine Transparenz: auf Weiss legen statt auf Schwarz.
    val flach = Bitmap.createBitmap(bild.width, bild.height, Bitmap.Config.ARGB_8888)
    try {
        Canvas(flach).apply {
            drawColor(Color.WHITE)
            drawBitmap(bild, 0f, 0f, null)
        }
        val aus = ByteArrayOutputStream()
        flach.compress(Bitmap.CompressFormat.JPEG, 90, aus)
        if (aus.size() > MAX_COVER_BYTES) throw CoverFehler(COVER_ZU_GROSS)
        return aus.toByteArray() to "image/jpeg"
    } finally {
        flach.recycle()
    }
}
