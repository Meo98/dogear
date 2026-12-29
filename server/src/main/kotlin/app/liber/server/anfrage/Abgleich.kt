package app.liber.server.anfrage

import app.liber.server.abs.AbsFehler
import app.liber.server.backend.Bibliothek
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.zuKurz
import app.liber.server.quelle.ShelfmarkAufgabe
import app.liber.server.quelle.ShelfmarkClient
import app.liber.shared.AnfrageStand
import app.liber.shared.BuchKurz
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
import java.util.concurrent.atomic.AtomicBoolean

/** Klein, ohne Satzzeichen und Unterstriche, Leerraum zusammengefasst (Umlaute bleiben). */
fun normalisiert(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFC)
        .lowercase()
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()

/** Ohne Autoren genügt der Titel; sonst muss ein Nachname im ABS-Autor oder -Titel stehen. */
internal fun autorPasst(autoren: List<String>, b: BuchKurz): Boolean {
    if (autoren.isEmpty()) return true
    val woerter = normalisiert("${b.autor.orEmpty()} ${b.titel}").split(' ').toSet()
    return autoren.any { autor -> normalisiert(autor).split(' ').lastOrNull()?.let { it in woerter } == true }
}

/**
 * Das Buch in [buecher] mit gleichem normalisierten Titel und passendem Autor-Nachnamen (oder `null`);
 * dient der Warnung «Schon in deiner Bibliothek» beim Anfordern.
 */
fun schonVorhanden(titel: String, autoren: List<String>, buecher: List<BuchKurz>): BuchKurz? {
    val gesucht = normalisiert(titel)
    // Ohne bekannten Autor wäre es ein reiner Titeltreffer: keine Warnung.
    if (gesucht.isEmpty() || autoren.isEmpty()) return null
    return buecher.firstOrNull { normalisiert(it.titel) == gesucht && autorPasst(autoren, it) }
}

/**
 * Gleicht offene Anfragen alle [takt] ms mit der Shelfmark-Aktivität ab und ordnet fertige
 * Downloads einem Buch der [bibliothek] zu. Mit [hintergrund] (Admin-Aufrufer) im Hintergrund
 * (inkl. Bibliotheks-Scan), sonst beim Abruf der Anfragen im Namen des Benutzers ([zuordnenFuer]).
 * Fehler werden geloggt, nie geworfen. Eine Buch-ID wird nur gespeichert, wenn [idTauglich] sie annimmt (unter
 * `nativ`: nur IDs, die auch der ABS-Weg kennt, Fix-Welle C, I2); sonst bleibt die Anfrage offen und kommt beim
 * nächsten Durchgang erneut dran (blockierend, läuft auf `Dispatchers.IO`).
 */
class Abgleich(
    private val db: AnfrageDb,
    private val shelfmark: ShelfmarkClient,
    private val bibliothek: Bibliothek,
    private val hintergrund: Aufrufer?,
    private val takt: Long = 15_000,
    private val uhr: () -> Long = System::currentTimeMillis,
    private val idTauglich: (String) -> Boolean = { true },
) {
    companion object {
        /** So lange nach «fertig» wird in ABS nach dem Buch gesucht. */
        const val SUCHDAUER_MS = 24L * 60 * 60 * 1000

        /** Fehlt eine wartende/ladende Aufgabe so lange in Shelfmark, gilt sie als verloren. */
        const val VERSCHWUNDEN_MS = 60L * 60 * 1000

        /** ABS-Einträge, die so viel vor der Anfrage hinzukamen, gelten noch (Uhren, Scan-Verzug). */
        private const val VORLAUF_MS = 60_000L

        /** Ohne Hintergrund-Aufrufer: höchstens so oft je Benutzer die ganze Bibliothek laden. */
        const val ZUORDNEN_PAUSE_MS = 60_000L
    }

    /** Letzte Zuordnung je Benutzer (nur ohne Hintergrund-Aufrufer). */
    private val letzteZuordnung = java.util.concurrent.ConcurrentHashMap<String, Long>()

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

    /** Ordnet fertige Anfragen von [benutzer] im Namen von [a] zu (ohne Hintergrund-Aufrufer). */
    suspend fun zuordnenFuer(benutzer: String, a: Aufrufer) {
        // Mit Hintergrund-Aufrufer erledigt das der Hintergrund; sonst gedrosselt, weil die Liste alle 10 s abgefragt wird.
        if (hintergrund != null) return
        val jetzt = uhr()
        val zuletzt = letzteZuordnung[benutzer]
        if (zuletzt != null && jetzt - zuletzt < ZUORDNEN_PAUSE_MS) return
        letzteZuordnung[benutzer] = jetzt
        try {
            val fertige = io { db.offene(uhr() - SUCHDAUER_MS) }
                .filter { it.benutzer == benutzer && it.anfrage.stand == AnfrageStand.FERTIG }
            if (fertige.isNotEmpty()) zuordnen(fertige, kurz(a))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("Zuordnung für Benutzer fehlgeschlagen: {}", e.message)
        }
    }

    private suspend fun durchgang() {
        // Nach 24 h ohne ABS-Treffer nicht mehr suchen (z. B. erneut angefordertes, längst fertiges Release).
        // Der Download selbst hat geklappt: «fertig» mit Hinweis, kein Fehlschlag.
        for (z in io { db.fertigeVor(uhr() - SUCHDAUER_MS) }) {
            io {
                db.aktualisieren(
                    z.anfrage.id, AnfrageStand.FERTIG, null, NICHT_ZUGEORDNET_MELDUNG, null, uhr(),
                    ursache = Ursache.NICHT_ZUGEORDNET,
                )
            }
        }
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
                val aufgabe = z.shelfmarkId?.let { aufgaben[it] }
                if (aufgabe == null) {
                    // Nur bei gelesener Aktivität: aus der Ansicht entfernt oder aus der Historie gefallen.
                    if (uhr() - z.aktualisiert > VERSCHWUNDEN_MS) {
                        io {
                            db.aktualisieren(
                                z.anfrage.id, AnfrageStand.FEHLGESCHLAGEN, null, "In Shelfmark nicht mehr gefunden", null, uhr(),
                                ursache = Ursache.VERSCHWUNDEN,
                            )
                        }
                    }
                    continue
                }
                val (stand, fortschritt, meldung) = abbilden(aufgabe)
                val a = z.anfrage
                if (stand != a.stand || fortschritt != a.fortschritt || meldung != a.meldung) {
                    val ursache = if (stand == AnfrageStand.FEHLGESCHLAGEN) Ursache.SHELFMARK_FEHLER else null
                    io { db.aktualisieren(a.id, stand, fortschritt, meldung, null, uhr(), ursache) }
                    if (stand == AnfrageStand.FERTIG) neuFertig = true
                }
            }
        }
        val admin = hintergrund ?: return
        if (neuFertig) {
            try {
                bibliothek.scanAnstossen(admin)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AbsFehler) {
                if (e.status == 403) scanVerweigert() else log.warn("Bibliotheks-Scan fehlgeschlagen: {}", e.message)
            } catch (e: Exception) {
                log.warn("Bibliotheks-Scan fehlgeschlagen: {}", e.message)
            }
        }
        val fertige = io { db.offene(uhr() - SUCHDAUER_MS) }.filter { it.anfrage.stand == AnfrageStand.FERTIG }
        if (fertige.isNotEmpty()) zuordnen(fertige, kurz(admin))
    }

    /** Kurzformen ohne Anteil: Zuordnen braucht nur Titel, Autor, Datum und ID. */
    private suspend fun kurz(a: Aufrufer): List<BuchKurz> = bibliothek.buecher(a).map { it.zuKurz(null) }

    private data class Abbild(val stand: AnfrageStand, val fortschritt: Double?, val meldung: String?)

    /** Shelfmark-Eimer → Stand; Fortschritt 0..100 → 0..1; Meldungen ohne URLs (wie gespeichert). */
    private fun abbilden(a: ShelfmarkAufgabe): Abbild = when (a.status) {
        "downloading" -> Abbild(AnfrageStand.LAEDT, a.fortschritt?.let { (it / 100).coerceIn(0.0, 1.0) }, null)
        "complete" -> Abbild(AnfrageStand.FERTIG, null, null)
        "error" -> Abbild(AnfrageStand.FEHLGESCHLAGEN, null, a.meldung?.let(::ohneLinks) ?: "Download fehlgeschlagen")
        "cancelled" -> Abbild(AnfrageStand.FEHLGESCHLAGEN, null, a.meldung?.let(::ohneLinks) ?: "Download abgebrochen")
        else -> Abbild(AnfrageStand.WARTET, null, null) // queued, resolving, locating
    }

    private suspend fun zuordnen(fertige: List<AnfrageZeile>, buecher: List<BuchKurz>) {
        for (z in fertige) {
            val a = z.anfrage
            val treffer = buecher.firstOrNull { b ->
                b.hinzugefuegt >= a.erstellt - VORLAUF_MS && titelPasst(a.titel, b.titel) && autorPasst(a.autoren, b)
            } ?: continue
            if (!io { idTauglich(treffer.id) }) {
                log.info("Anfrage {}: Buch {} hat noch keine ABS-ID, später erneut", a.id, treffer.id)
                continue
            }
            io { db.aktualisieren(a.id, AnfrageStand.IN_BIBLIOTHEK, null, null, treffer.id, uhr()) }
        }
    }

    /** Der normalisierte Anfrage-Titel steht als ganze Wortfolge im ABS-Titel (Ordnernamen tragen oft Zusätze). */
    private fun titelPasst(anfrage: String, abs: String): Boolean {
        val gesucht = normalisiert(anfrage)
        return gesucht.isNotEmpty() && " ${normalisiert(abs)} ".contains(" $gesucht ")
    }

    /** true, sobald ein 403 beim Scan einmal als INFO gemeldet wurde. */
    private val scan403Gemeldet = AtomicBoolean(false)

    /**
     * E24: ABS verweigert den Scan (403), weil der Lese-Schlüssel keinem Admin gehört. Kein Ausfall: Der
     * ABS-Ordner-Watcher findet das Buch trotzdem. Einmal INFO, danach nur DEBUG.
     */
    private fun scanVerweigert() {
        val text = "Bibliotheks-Scan von ABS verweigert (403, Lese-Schlüssel ohne Admin-Recht): ABS-Ordner-Watcher übernimmt"
        if (scan403Gemeldet.compareAndSet(false, true)) log.info(text) else log.debug(text)
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
}
