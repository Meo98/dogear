package app.liber.server.backend

import app.liber.server.abs.AbsClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.slf4j.LoggerFactory
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.Paths
import java.text.Normalizer

private val log = LoggerFactory.getLogger("app.liber.server.backend.AbsIdQuelle")

/** So lange darf das Holen der ABS-Items dauern; danach scannt der Lauf ohne neue Bücher weiter. */
internal const val ABS_IDS_ZEIT_MS = 120_000L

/** Ein ABS-Item für die ID-Übernahme: seine ID und sein absoluter Pfad (nur intern, geht nie nach aussen). */
data class AbsItemPfad(val id: String, val pfad: String)

/**
 * Woher der Scanner die ABS-Items für die ID-Übernahme holt (E19). Nur lesend; wirft, wenn ABS nicht
 * erreichbar ist (der Scanner fängt das ab und legt dann in diesem Lauf keine neuen Bücher an).
 */
fun interface AbsIdQuelle {
    suspend fun items(): List<AbsItemPfad>
}

/**
 * Über Audiobookshelf: alle Items der Buch-Bibliotheken (`GET /api/libraries`, `GET /api/libraries/{id}/items`)
 * mit dem Lese-Schlüssel [token], das zur Laufzeit aus `ABS_ADMIN_TOKEN_FILE` kommt. Nur GET, nie schreibend.
 */
class AbsItemQuelle(private val abs: AbsClient, private val token: String) : AbsIdQuelle {
    override suspend fun items(): List<AbsItemPfad> =
        abs.itemsRoh(token).filter { it.path.isNotBlank() }.map { AbsItemPfad(it.id, it.path) }
}

/** Erlaubte ABS-IDs: dieselben Zeichen wie Libers eigene IDs (Cover-Ordner, URLs), höchstens 64. */
private val ID_ERLAUBT = Regex("[A-Za-z0-9_-]{1,64}")

/**
 * Normalisierter Vergleichsschlüssel eines absoluten Pfads: `normalize()` (ohne `.`, `..`, doppelte und
 * abschliessende `/`) und Unicode NFC, damit dieselbe Datei auf beiden Seiten gleich heisst.
 */
internal fun pfadSchluessel(pfad: Path): String =
    Normalizer.normalize(pfad.toAbsolutePath().normalize().toString(), Normalizer.Form.NFC)

/**
 * Die ABS-Items eines Laufs nach Pfadschlüssel. [idFuer] liefert eine ID nur, wenn genau ein ABS-Item
 * zu den Pfaden eines Kandidaten passt; mehrdeutig oder unbekannt heisst null (dann neue ID).
 */
class AbsIdIndex private constructor(private val nachPfad: Map<String, Set<String>>) {

    val groesse: Int get() = nachPfad.size

    /** Die ABS-ID für [pfade] (dieselbe Stelle, z. B. lexikalisch und real aufgelöst), oder null. */
    fun idFuer(pfade: Collection<Path>): String? = ids(pfade).singleOrNull()

    /** Alle ABS-IDs zu [pfade]; leer = ABS kennt die Stelle nicht, mehr als eine = mehrdeutig. */
    fun ids(pfade: Collection<Path>): Set<String> = pfade.flatMapTo(HashSet()) { nachPfad[pfadSchluessel(it)].orEmpty() }

    companion object {
        val LEER = AbsIdIndex(emptyMap())

        /** Index aus [items]; Items ohne gültige ID oder mit unbrauchbarem Pfad fallen weg. */
        fun aus(items: List<AbsItemPfad>): AbsIdIndex {
            val nach = HashMap<String, MutableSet<String>>()
            for (item in items) {
                if (!ID_ERLAUBT.matches(item.id)) continue
                val pfad = try {
                    Paths.get(item.pfad)
                } catch (e: InvalidPathException) {
                    continue
                }
                if (!pfad.isAbsolute) continue
                // Lexikalisch und real aufgelöst (ABS sieht die Bibliothek vielleicht über einen Symlink).
                val real = runCatching { pfad.toRealPath() }.getOrNull()
                for (p in setOfNotNull(pfad, real)) nach.getOrPut(pfadSchluessel(p)) { HashSet() } += item.id
            }
            return AbsIdIndex(nach)
        }
    }
}

/**
 * Lädt den Index aus [quelle] (höchstens [zeitMs]). Ohne Quelle, bei Ausfall oder Zeitüberschreitung
 * ein leerer Index mit Warnung: Der Scan läuft dann mit neuen IDs weiter und bricht nie ab.
 */
suspend fun absIdIndexLaden(quelle: AbsIdQuelle?, zeitMs: Long = ABS_IDS_ZEIT_MS): AbsIdIndex {
    if (quelle == null) return AbsIdIndex.LEER
    return absIdIndexVersuchen(quelle, zeitMs) ?: AbsIdIndex.LEER
}

/**
 * Wie [absIdIndexLaden], aber null bei Ausfall oder Zeitüberschreitung (mit Warnung): Der Scanner legt dann in
 * diesem Lauf keine neuen Bücher an (Fix-Welle C, I1), damit keine ID-Übernahme verloren geht.
 */
suspend fun absIdIndexVersuchen(quelle: AbsIdQuelle, zeitMs: Long = ABS_IDS_ZEIT_MS): AbsIdIndex? =
    try {
        AbsIdIndex.aus(withTimeout(zeitMs) { quelle.items() })
    } catch (e: TimeoutCancellationException) {
        log.warn("ABS-Items nicht rechtzeitig geholt ({} ms): neue Bücher warten auf den nächsten Lauf", zeitMs)
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.warn("ABS nicht erreichbar ({}): neue Bücher warten auf den nächsten Lauf", e.toString())
        null
    }
