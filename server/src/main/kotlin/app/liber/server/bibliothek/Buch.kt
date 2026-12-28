package app.liber.server.bibliothek

import app.liber.shared.BuchFormat
import app.liber.shared.BuchKurz
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Eine Reihe mit optionaler Folgenummer (Text, z. B. «1.5»). */
data class Reihe(val name: String, val folge: String?)

/**
 * Ein Buch, unabhängig davon, ob es aus ABS oder aus der eigenen Bibliothek kommt.
 * `titel` ist roh (Unterstriche bleiben), `beschreibung` ist reiner Text,
 * `gruppe` ist die ABS-`libraryId` bzw. die ID der nativen Wurzel als Text.
 */
data class Buch(
    val id: String,
    val titel: String,
    val untertitel: String?,
    val autoren: List<String>,
    val sprecher: List<String>,
    val reihen: List<Reihe>,
    val format: BuchFormat,
    val hinzugefuegt: Long,
    val geaendert: Long,
    val dauer: Double?,
    val groesse: Long?,
    val beschreibung: String?,
    val isbn: String?,
    val genres: List<String>,
    val gruppe: String,
    val relPfad: String,
    val fehlt: Boolean,
    val ungueltig: Boolean,
)

/** Autoren wie ABS-`authorName`: mit «, » verbunden, null wenn leer. */
fun Buch.autorText(): String? = autoren.joinToString(", ").takeIf { it.isNotBlank() }

/** Reihen wie ABS-`seriesName`: «Name #Folge» bzw. «Name», mit «, » verbunden, null wenn leer. */
fun Buch.reiheText(): String? =
    reihen.joinToString(", ") { r -> if (r.folge != null) "${r.name} #${r.folge}" else r.name }
        .takeIf { it.isNotBlank() }

/** Kurzform für Listen; Dauer nur bei Hörbüchern mit positiver Länge. */
fun Buch.zuKurz(anteil: Double?): BuchKurz = BuchKurz(
    id = id,
    titel = anzeigeTitel(titel),
    autor = autorText(),
    reihe = reiheText(),
    format = format,
    hinzugefuegt = hinzugefuegt,
    fortschritt = anteil,
    dauerSekunden = dauer?.takeIf { it > 0 && format == BuchFormat.HOERBUCH },
)

/** Lesestand eines Benutzers zu einem Buch; `anteil` 0..1, `locator` Readium-JSON bzw. Comic-Seite. */
data class Lesestand(
    val buchId: String,
    val anteil: Double,
    val locator: String?,
    val fertig: Boolean,
    val fertigAm: Long?,
    val sekunden: Double?,
    val aktualisiert: Long,
)

fun Lesestand.gelesen(): Boolean = anteil > 0 || fertig

/** Wer hinter einer Anfrage steht. */
data class Ich(val id: String, val name: String)

/** Der Aufrufer einer Anfrage; `ich()` wird höchstens einmal geladen und dann gemerkt. */
class Aufrufer(val token: String, private val laden: suspend (String) -> Ich) {
    private val sperre = Mutex()
    private var gemerkt: Ich? = null

    suspend fun ich(): Ich = gemerkt ?: sperre.withLock {
        gemerkt ?: laden(token).also { gemerkt = it }
    }
}

/**
 * Anzeige-Titel: Dateinamen-Titel ohne Leerzeichen, aber mit Unterstrichen («Die_Stadt_der_…»)
 * bekommen Leerzeichen; Titel mit Leerzeichen bleiben wie sie sind («Jede_ Frau» ist echt).
 */
internal fun anzeigeTitel(titel: String): String {
    if (titel.contains(' ') || !titel.contains('_')) return titel
    return titel.replace('_', ' ').replace(Regex(" {2,}"), " ").trim().ifEmpty { titel }
}
