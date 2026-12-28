package app.liber.server.bibliothek.lesen

import app.liber.server.bibliothek.Werkzeuge
import app.liber.server.bild.istRasterbild
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.nio.file.Path

/** Ein eingebettetes Kapitel einer Audiodatei (Sekunden ab Dateianfang). */
data class ProbeKapitel(val start: Double, val ende: Double, val titel: String)

/**
 * Was ffprobe über eine Audiodatei sagt. [tags] haben kleine Schlüssel und getrimmte, nicht leere
 * Werte (Format-Tags vor Tags der Audiospur, z. B. bei Ogg/Opus). [track]/[disc] aus `"3/20"` → 3.
 */
data class AudioProbe(
    val dauer: Double,
    val tags: Map<String, String>,
    val kapitel: List<ProbeKapitel>,
    val hatBild: Boolean,
    val track: Int?,
    val disc: Int?,
)

/** Höchstgrösse eines eingebetteten Covers (Ruling 16). */
private const val MAX_BILD_BYTES = 10 * 1024 * 1024

/**
 * Liest Audiodateien über `ffprobe` und holt eingebettete Bilder über `ffmpeg`, beide als
 * Kindprozess mit Zeitlimit (Ruling 14). Pfade gehen absolut und hinter `--` bzw. als Wert von `-i`,
 * damit ein Name mit `-` am Anfang keine Option und ein `xyz:` kein Protokoll wird. Offen, damit Tests
 * Fehler einschleusen können.
 */
open class AudioLeser(
    private val ffprobe: String = Werkzeuge.ffprobe,
    private val ffmpeg: String = Werkzeuge.ffmpeg,
    private val zeitlimitMs: Long = 30_000,
    private val bildZeitlimitMs: Long = 15_000,
) {
    /** Fehler, Zeitablauf, keine Audiospur oder Dauer ≤ 0 → [UngueltigeDatei]. */
    open fun proben(pfad: Path): AudioProbe {
        val befehl = listOf(
            ffprobe, "-v", "quiet", "-print_format", "json",
            "-show_format", "-show_chapters", "-show_streams",
            "--", pfad.toAbsolutePath().toString(),
        )
        val json = ausfuehren(befehl, zeitlimitMs).toString(Charsets.UTF_8)
        return probeAusJson(json)
    }

    /**
     * Das erste Videobild (bei Audio das `attached_pic`) unverändert, nur wenn es nach Magic Bytes
     * JPEG, PNG, GIF oder WebP ist (E5) und höchstens 10 MiB hat. Sonst oder bei Fehler null.
     */
    open fun bild(pfad: Path): ByteArray? {
        val befehl = listOf(
            ffmpeg, "-nostdin", "-v", "quiet", "-i", pfad.toAbsolutePath().toString(),
            "-an", "-map", "0:v:0", "-frames:v", "1", "-c", "copy", "-f", "image2pipe", "-",
        )
        val bytes = try {
            ausfuehren(befehl, bildZeitlimitMs, maxBytes = MAX_BILD_BYTES)
        } catch (e: UngueltigeDatei) {
            return null
        }
        return bytes.takeIf { it.isNotEmpty() && istRasterbild(it) }
    }
}

private val FFPROBE_JSON = Json { ignoreUnknownKeys = true }

/** Wertet die JSON-Ausgabe von ffprobe aus. Kaputtes JSON, keine Audiospur oder Dauer ≤ 0 → [UngueltigeDatei]. */
internal fun probeAusJson(json: String): AudioProbe {
    val wurzel = try {
        FFPROBE_JSON.parseToJsonElement(json) as? JsonObject
    } catch (e: Exception) {
        null
    } ?: throw UngueltigeDatei("ffprobe-Ausgabe ist kein JSON-Objekt")

    val format = wurzel["format"] as? JsonObject
    val streams = (wurzel["streams"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    val audio = streams.firstOrNull { it.text("codec_type") == "audio" }
        ?: throw UngueltigeDatei("Keine Audiospur")

    val dauer = format?.text("duration")?.toDoubleOrNull() ?: audio.text("duration")?.toDoubleOrNull()
    if (dauer == null || !dauer.isFinite() || dauer <= 0.0) throw UngueltigeDatei("Dauer fehlt oder ist ≤ 0")

    // Format-Tags gewinnen; Spur-Tags (Vorbis-Kommentare in Ogg/Opus) füllen Lücken.
    val tags = linkedMapOf<String, String>()
    for (quelle in listOf(format, audio)) {
        val t = quelle?.get("tags") as? JsonObject ?: continue
        for ((k, v) in t) {
            val wert = (v as? JsonPrimitive)?.contentOrNull?.trim()
            if (!wert.isNullOrEmpty()) tags.putIfAbsent(k.lowercase(), wert)
        }
    }

    // Der Ersatztitel zählt nur die ausgegebenen Kapitel, nicht die verworfenen Einträge.
    val kapitel = ArrayList<ProbeKapitel>()
    for (k in (wurzel["chapters"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
        val start = k.text("start_time")?.toDoubleOrNull() ?: continue
        val ende = k.text("end_time")?.toDoubleOrNull() ?: continue
        if (!start.isFinite() || !ende.isFinite()) continue
        val titel = ((k["tags"] as? JsonObject)?.entries
            ?.firstOrNull { it.key.equals("title", ignoreCase = true) }?.value as? JsonPrimitive)
            ?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "Kapitel ${kapitel.size + 1}"
        kapitel += ProbeKapitel(start, ende, titel)
    }

    val hatBild = streams.any { s ->
        s.text("codec_type") == "video" &&
            ((s["disposition"] as? JsonObject)?.get("attached_pic") as? JsonPrimitive)?.intOrNull == 1
    }

    return AudioProbe(
        dauer = dauer,
        tags = tags,
        kapitel = kapitel,
        hatBild = hatBild,
        track = nummer(tag(tags, "track", "trck", "trk")),
        disc = nummer(tag(tags, "discnumber", "disc", "disk", "tpos", "tpa")),
    )
}

/** Erster vorhandener Tag unter [namen] (Schlüssel sind schon klein, wie ABS `tryGrabTags`). */
internal fun tag(tags: Map<String, String>, vararg namen: String): String? =
    namen.firstNotNullOfOrNull { tags[it] }

/** `"3/20"` → 3, `"07"` → 7; ohne führende Zahl null. */
private fun nummer(wert: String?): Int? =
    wert?.trim()?.let { Regex("^\\d{1,6}").find(it)?.value?.toIntOrNull() }

private fun JsonObject.text(feld: String): String? = (this[feld] as? JsonPrimitive)?.contentOrNull

/** MIME-Typ einer Audiodatei nach Endung (ohne Punkt, Gross/Klein egal). */
fun audioMime(endung: String): String = when (endung.lowercase().removePrefix(".")) {
    "mp3" -> "audio/mpeg"
    "m4a", "m4b", "mp4" -> "audio/mp4"
    "aac" -> "audio/aac"
    "flac" -> "audio/flac"
    "ogg", "oga", "opus" -> "audio/ogg"
    "wav" -> "audio/wav"
    "webm" -> "audio/webm"
    "mka" -> "audio/x-matroska"
    "wma" -> "audio/x-ms-wma"
    "aiff" -> "audio/aiff"
    else -> "application/octet-stream"
}
