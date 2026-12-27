package app.dogear.server.anfrage

import app.dogear.server.abs.AbsClient
import app.dogear.server.quelle.ShelfmarkAufgabe
import app.dogear.server.quelle.ShelfmarkClient
import app.dogear.shared.AnfrageStand
import app.dogear.shared.BuchKurz
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.text.Normalizer

/** Klein, ohne Satzzeichen und Unterstriche, Leerraum zusammengefasst (Umlaute bleiben). */
fun normalisiert(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFC)
        .lowercase()
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()

/**
 * Gleicht offene Anfragen alle [takt] ms mit der Shelfmark-Aktivität ab und ordnet fertige
 * Downloads einem ABS-Eintrag zu. Mit [adminToken] im Hintergrund (inkl. Bibliotheks-Scan),
 * sonst beim Abruf der Anfragen mit dem Token des Benutzers ([zuordnenFuer]).
 * Fehler werden geloggt, nie geworfen.
 */
class Abgleich(
    private val db: AnfrageDb,
    private val shelfmark: ShelfmarkClient,
    private val abs: AbsClient,
    private val adminToken: String?,
    private val takt: Long = 15_000,
    private val uhr: () -> Long = System::currentTimeMillis,
) {
    companion object {
        /** So lange nach «fertig» wird in ABS nach dem Buch gesucht. */
        const val SUCHDAUER_MS = 24L * 60 * 60 * 1000

        /** ABS-Einträge, die so viel vor der Anfrage hinzukamen, gelten noch (Uhren, Scan-Verzug). */
        private const val VORLAUF_MS = 60_000L
    }

    private val log = LoggerFactory.getLogger(Abgleich::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Startet die Schleife im eigenen Scope. */
    fun starten(): Job = scope.launch {
        while (isActive) {
            einmal()
            delay(takt)
        }
    }

    fun stoppen() = scope.cancel()

    /** Ein Durchgang. */
    suspend fun einmal() {
        try {
            durchgang()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("Abgleich fehlgeschlagen: {}", e.message)
        }
    }

    /** Ordnet fertige Anfragen von [benutzer] mit dessen eigenem Token zu (ohne Admin-Token). */
    suspend fun zuordnenFuer(benutzer: String, token: String) {
        try {
            val fertige = io { db.offene(uhr() - SUCHDAUER_MS) }
                .filter { it.benutzer == benutzer && it.anfrage.stand == AnfrageStand.FERTIG }
            if (fertige.isNotEmpty()) zuordnen(fertige, abs.buecher(token))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("Zuordnung für Benutzer fehlgeschlagen: {}", e.message)
        }
    }

    private suspend fun durchgang() {
        val offene = io { db.offene(uhr() - SUCHDAUER_MS) }
        if (offene.isEmpty()) return
        val laufend = offene.filter { it.anfrage.stand == AnfrageStand.WARTET || it.anfrage.stand == AnfrageStand.LAEDT }
        var neuFertig = false
        // Fällt Shelfmark aus, läuft die ABS-Zuordnung der fertigen Anfragen trotzdem weiter.
        val aufgaben = if (laufend.isEmpty()) null else try {
            shelfmark.aktivitaet().associateBy { it.id }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("Shelfmark-Aktivität nicht lesbar: {}", e.message)
            null
        }
        if (aufgaben != null) {
            for (z in laufend) {
                val aufgabe = z.shelfmarkId?.let { aufgaben[it] } ?: continue
                val (stand, fortschritt, meldung) = abbilden(aufgabe)
                val a = z.anfrage
                if (stand != a.stand || fortschritt != a.fortschritt || meldung != a.meldung) {
                    io { db.aktualisieren(a.id, stand, fortschritt, meldung, null, uhr()) }
                    if (stand == AnfrageStand.FERTIG) neuFertig = true
                }
            }
        }
        val token = adminToken ?: return
        if (neuFertig) {
            try {
                abs.scan(token)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("Bibliotheks-Scan fehlgeschlagen: {}", e.message)
            }
        }
        val fertige = io { db.offene(uhr() - SUCHDAUER_MS) }.filter { it.anfrage.stand == AnfrageStand.FERTIG }
        if (fertige.isNotEmpty()) zuordnen(fertige, abs.buecher(token))
    }

    private data class Abbild(val stand: AnfrageStand, val fortschritt: Double?, val meldung: String?)

    /** Shelfmark-Eimer → Stand; Fortschritt 0..100 → 0..1. */
    private fun abbilden(a: ShelfmarkAufgabe): Abbild = when (a.status) {
        "downloading" -> Abbild(AnfrageStand.LAEDT, a.fortschritt?.let { (it / 100).coerceIn(0.0, 1.0) }, null)
        "complete" -> Abbild(AnfrageStand.FERTIG, null, null)
        "error" -> Abbild(AnfrageStand.FEHLGESCHLAGEN, null, a.meldung ?: "Download fehlgeschlagen")
        "cancelled" -> Abbild(AnfrageStand.FEHLGESCHLAGEN, null, a.meldung ?: "Download abgebrochen")
        else -> Abbild(AnfrageStand.WARTET, null, null) // queued, resolving, locating
    }

    private suspend fun zuordnen(fertige: List<AnfrageZeile>, buecher: List<BuchKurz>) {
        for (z in fertige) {
            val a = z.anfrage
            val treffer = buecher.firstOrNull { b ->
                b.hinzugefuegt >= a.erstellt - VORLAUF_MS && titelPasst(a.titel, b.titel) && autorPasst(a.autoren, b)
            } ?: continue
            io { db.aktualisieren(a.id, AnfrageStand.IN_BIBLIOTHEK, null, null, treffer.id, uhr()) }
        }
    }

    /** Der normalisierte Anfrage-Titel steht als ganze Wortfolge im ABS-Titel (Ordnernamen tragen oft Zusätze). */
    private fun titelPasst(anfrage: String, abs: String): Boolean {
        val gesucht = normalisiert(anfrage)
        return gesucht.isNotEmpty() && " ${normalisiert(abs)} ".contains(" $gesucht ")
    }

    /** Ohne Autoren in der Anfrage genügt der Titel; sonst muss ein Nachname im ABS-Autor oder -Titel stehen. */
    private fun autorPasst(autoren: List<String>, b: BuchKurz): Boolean {
        if (autoren.isEmpty()) return true
        val woerter = normalisiert("${b.autor.orEmpty()} ${b.titel}").split(' ').toSet()
        return autoren.any { autor -> normalisiert(autor).split(' ').lastOrNull()?.let { it in woerter } == true }
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
}
