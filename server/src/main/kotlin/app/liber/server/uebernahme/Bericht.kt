package app.liber.server.uebernahme

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Art einer Abweichung (Entscheid 12). */
@Serializable
enum class Art {
    /** `--echt` verweigert, Exit 1. */
    BLOCKIERT,

    /** Der ABS-Wert wird (bzw. wurde) geschrieben. */
    UEBERNOMMEN,

    /** Der Liber-Wert bleibt (z. B. neuerer Fortschritt). */
    BEHALTEN,

    /** Nur zur Kenntnis: Dauer, Spurdauer, Kapitel, Format, Cover, nur in Liber, ausgeblendet, «Weiter». */
    HINWEIS,
}

/**
 * Eine Zeile des Berichts. [wo] ist «Wurzelname/relpfad», ein Benutzername oder «Benutzer: Wurzelname/relpfad»;
 * [abs] und [liber] sind Werte zum Lesen. Nie Hashes, Tokens oder absolute Pfade (Review Focus 5).
 */
@Serializable
data class Abweichung(val art: Art, val wo: String, val feld: String, val abs: String?, val liber: String?)

/** Bericht eines Probelaufs ([echt] false) bzw. eines echten Laufs. [erstellt] in ms UTC. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class UebernahmeBericht(
    val erstellt: Long,
    val echt: Boolean,
    val buecherAbs: Int,
    val buecherLiber: Int,
    val zugeordnet: Int,
    val umgeschluesselt: Int,
    val benutzer: Int,
    val fortschritte: Int,
    val weiterGleich: Boolean,
    val abweichungen: List<Abweichung>,
) {
    /** Steht ausdrücklich im JSON (Fix-Welle J1): mit Backing-Feld und [EncodeDefault], auch wenn es false ist. */
    @SerialName("blockiert")
    @EncodeDefault
    val blockiert: Boolean = abweichungen.any { it.art == Art.BLOCKIERT }
}

private val BERICHT_JSON = Json { prettyPrint = true }

/** Der Bericht als JSON (für `--probe --json`). */
fun UebernahmeBericht.alsJson(): String = BERICHT_JSON.encodeToString(UebernahmeBericht.serializer(), this)

/** Kopfzeilen mit den Zahlen, dann je Abweichung `ART feld – wo: ABS «…» / Liber «…»`. */
fun UebernahmeBericht.alsText(): String = buildString {
    appendLine(if (echt) "Übernahme aus ABS (echter Lauf)" else "Übernahme aus ABS (Probelauf, schreibt nichts)")
    appendLine("Bücher: ABS $buecherAbs, Liber $buecherLiber, zugeordnet $zugeordnet, umgeschlüsselt $umgeschluesselt")
    appendLine("Benutzer: $benutzer, Fortschritte: $fortschritte, «Weiter» wie ABS: ${if (weiterGleich) "ja" else "nein"}")
    val zahl = Art.entries.joinToString(", ") { a -> "${a.name.lowercase()} ${abweichungen.count { it.art == a }}" }
    appendLine("Abweichungen: ${abweichungen.size} ($zahl)")
    if (blockiert) appendLine("Blockierende Abweichungen: --echt verweigert die Übernahme, bis sie behoben sind")
    for (a in abweichungen) {
        appendLine("${a.art.name} ${a.feld} – ${a.wo}: ABS «${a.abs ?: "–"}» / Liber «${a.liber ?: "–"}»")
    }
}.trimEnd()
