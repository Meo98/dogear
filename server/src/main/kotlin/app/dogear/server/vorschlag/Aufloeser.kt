package app.dogear.server.vorschlag

import app.dogear.server.anfrage.autorPasst
import app.dogear.server.anfrage.normalisiert
import app.dogear.server.quelle.ShelfmarkClient
import app.dogear.shared.Anfrage
import app.dogear.shared.BuchKurz
import app.dogear.shared.Fund
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Gemerktes Ergebnis einer Auflösung (`Fund` null = kein Treffer) samt Zeitpunkt in ms. */
interface AufloesungsCache {
    fun holen(schluessel: String): Pair<Fund?, Long>?
    fun merken(schluessel: String, fund: Fund?)
}

private const val CACHE_MS = 30L * 24 * 3600 * 1000
private const val MAX_GLEICHZEITIG = 2
private val UNTERTITEL = Regex(""":| – | - |\(""")

/** Normalisierter Teil des Titels vor dem ersten `:`, ` – `, ` - ` oder `(`. */
fun kernTitel(titel: String): String = normalisiert(titel.split(UNTERTITEL, limit = 2).first())

private fun nachnamen(autoren: List<String>): Set<String> =
    autoren.mapNotNull { normalisiert(it).split(' ').lastOrNull()?.takeIf { n -> n.isNotEmpty() } }.toSet()

/**
 * Hat der Benutzer [f] schon? Wahr bei gleicher `quelleId` einer Anfrage, sonst bei gleichem Kerntitel
 * mit passendem Autor (Bibliothek: `autorPasst`; Anfragen: gemeinsamer Nachname oder beide ohne Autor).
 */
fun schonDa(f: Fund, buecher: List<BuchKurz>, anfragen: List<Anfrage>): Boolean {
    if (anfragen.any { it.quelleId == f.quelleId }) return true
    val kern = kernTitel(f.titel)
    if (kern.isEmpty()) return false
    if (buecher.any { kernTitel(it.titel) == kern && autorPasst(f.autoren, it) }) return true
    val namen = nachnamen(f.autoren)
    return anfragen.any { a ->
        kernTitel(a.titel) == kern && nachnamen(a.autoren).let { andere ->
            if (namen.isEmpty() || andere.isEmpty()) namen.isEmpty() && andere.isEmpty() else (namen intersect andere).isNotEmpty()
        }
    }
}

/** Dublettenschlüssel: Kerntitel plus normalisierter erster Autor. */
internal fun dublettenSchluessel(f: Fund): String = kernTitel(f.titel) + "|" + normalisiert(f.autoren.firstOrNull().orEmpty())

/** Je Kerntitel und erstem Autor nur der erste Fund (Ausgaben, Übersetzungen mit gleichem Titel). */
fun ohneDubletten(funde: List<Fund>): List<Fund> = funde.distinctBy(::dublettenSchluessel)

/** Ohne Autoren genügt der Titel; sonst muss ein Nachname des Kandidaten bei den Autoren oder im Titel des Funds stehen. */
private fun autorPasstFund(autoren: List<String>, f: Fund): Boolean {
    if (autoren.isEmpty()) return true
    val woerter = normalisiert("${f.autoren.joinToString(" ")} ${f.titel}").split(' ').toSet()
    return autoren.any { a -> normalisiert(a).split(' ').lastOrNull()?.let { it in woerter } == true }
}

/**
 * Macht aus einem fremden Vorschlag einen anforderbaren Shelfmark-Fund. Was Shelfmark nicht (mit passendem
 * Autor) kennt, fällt weg. Ergebnisse, auch «kein Treffer», halten 30 Tage im [cache]; höchstens 2 Anfragen
 * gleichzeitig (Hardcover-Grenze: 60/min, 5000/Tag, geteilt mit Shelfmark). Fehler von Shelfmark werden
 * nicht gemerkt, sondern weitergereicht.
 */
class Aufloeser(
    private val shelfmark: ShelfmarkClient,
    private val cache: AufloesungsCache,
    private val uhr: () -> Long = System::currentTimeMillis,
) {
    private val gleichzeitig = Semaphore(MAX_GLEICHZEITIG)

    /** Fehler: `ShelfmarkFehler`. Ohne Autor oder ohne Kerntitel gibt es kein Auflösen (zu unsicher). */
    suspend fun fund(k: Kandidat): Fund? {
        k.fund?.let { return it }
        val autor = k.autoren.firstOrNull { it.isNotBlank() } ?: return null
        val kern = kernTitel(k.titel).takeIf { it.isNotEmpty() } ?: return null
        val schluessel = kern + "|" + normalisiert(autor)
        cache.holen(schluessel)?.let { (fund, zeit) -> if (uhr() - zeit < CACHE_MS) return fund }
        val treffer = gleichzeitig.withPermit {
            shelfmark.finden(k.titel, autor).firstOrNull { kernTitel(it.titel) == kern && autorPasstFund(k.autoren, it) }
        }
        cache.merken(schluessel, treffer)
        return treffer
    }
}
