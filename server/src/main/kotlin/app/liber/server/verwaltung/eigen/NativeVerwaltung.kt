package app.liber.server.verwaltung.eigen

import app.liber.server.backend.Konflikt
import app.liber.server.backend.NichtGefunden
import app.liber.server.backend.NichtVerfuegbar
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.scan.Scanner
import app.liber.server.verwaltung.BIBLIOTHEK_NICHT_ERREICHBAR
import app.liber.server.verwaltung.EINTRAG_GEAENDERT
import app.liber.server.verwaltung.NUR_BUCH_BIBLIOTHEKEN
import app.liber.server.verwaltung.bibliothekWirktOffline
import app.liber.server.verwaltung.doppelteGruppen
import app.liber.shared.EntfernGrund
import app.liber.shared.IgnoriertInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("app.liber.server.verwaltung.eigen.NativeVerwaltung")

/**
 * Verwaltung der eigenen Bibliothek unter eigenen Konten (Entscheid 15): Eintrag entfernen (`fehlt`/`doppelt`) mit
 * denselben Prüfungen wie unter ABS, Ignorierliste lesen und zurücknehmen. Entfernen löscht nur die Zeile samt
 * Fortschritt und Cover, nie Dateien; die Ignorierliste hält das Buch beim nächsten Scan draussen. Die Rechte prüfen
 * die Routen.
 */
class NativeVerwaltung(
    private val db: BibliothekDb,
    private val cover: CoverAblage,
    private val scanner: Scanner?,
    private val uhr: () -> Long = System::currentTimeMillis,
) {
    /** Prüfung und Entfernen unter einer Sperre: Zwei Anfragen auf beide Einträge eines Paars entfernen nicht beide. */
    private val sperre = Mutex()

    /** Für den Scan nach dem Zurücknehmen; endet mit [scansBeenden]. */
    private val scanScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Bricht angestossene Scans ab (beim Beenden des Dienstes). */
    fun scansBeenden() = scanScope.cancel()

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    /**
     * Entfernt den Eintrag [id], wenn [grund] frisch noch gilt; [alle] sind die Bücher, die der Aufrufer sieht.
     * - `fehlt`: Das Buch muss fehlen oder ungültig sein ([EINTRAG_GEAENDERT]), für den Aufrufer sichtbar sein
     *   ([NUR_BUCH_BIBLIOTHEKEN]), und seine Wurzel darf nicht offline wirken ([BIBLIOTHEK_NICHT_ERREICHBAR]).
     * - `doppelt`: Das Buch muss in einer Gruppe Doppelter stehen ([EINTRAG_GEAENDERT]).
     * Geprüft wird gegen den aktuellen Stand der Datenbank, eingeschränkt auf die IDs aus [alle]. Wirft [Konflikt]
     * bzw. [NichtGefunden] für eine unbekannte ID. Danach: Ignorierliste, Zeile weg, Cover weg.
     */
    suspend fun eintragEntfernen(id: String, grund: EntfernGrund, alle: List<Buch>) {
        sperre.withLock {
            val z = io { db.zeile(id) } ?: throw NichtGefunden()
            val sichtbar = alle.mapTo(HashSet()) { it.id }
            val frisch = io { db.alle() }.filter { it.id in sichtbar }
            when (grund) {
                EntfernGrund.FEHLT -> {
                    if (z.fehltSeit == null && !z.buch.ungueltig) throw Konflikt(EINTRAG_GEAENDERT)
                    val b = frisch.firstOrNull { it.id == id } ?: throw Konflikt(NUR_BUCH_BIBLIOTHEKEN)
                    if (bibliothekWirktOffline(frisch, b.gruppe)) throw Konflikt(BIBLIOTHEK_NICHT_ERREICHBAR)
                }
                EntfernGrund.DOPPELT -> {
                    if (doppelteGruppen(frisch).none { g -> g.any { it.id == id } }) throw Konflikt(EINTRAG_GEAENDERT)
                }
            }
            io {
                db.ignorieren(z, grund.name.lowercase(), uhr())
                db.buchLoeschen(id)
            }
            log.info("Eintrag {} entfernt ({}), steht auf der Ignorierliste", id, grund.name.lowercase())
        }
        try {
            io { cover.entfernen(id) }
        } catch (e: Exception) {
            log.warn("Cover von {} nicht entfernt: {}", id, e.toString())
        }
    }

    /** Die Ignorierliste für die Oberfläche; `art` ist die Art der Wurzel (`buecher`, `hoerbuecher`). */
    suspend fun ignoriertListe(): List<IgnoriertInfo> = io {
        val arten = db.wurzeln().associate { it.id to it.art.name.lowercase() }
        db.ignoriert().map { e ->
            IgnoriertInfo(id = e.id, pfad = e.relPfad, art = arten[e.wurzelId] ?: "unbekannt", titel = e.titel, grund = e.grund, seit = e.seit)
        }
    }

    /** Nimmt den Eintrag [id] von der Ignorierliste ([NichtGefunden], wenn es ihn nicht gibt) und stösst einen Scan an. */
    suspend fun ignoriertZuruecknehmen(id: Long) {
        io { db.ignoriertEntfernen(id) } ?: throw NichtGefunden()
        log.info("Eintrag {} der Ignorierliste zurückgenommen", id)
        val s = scanner ?: return
        try {
            s.anstossen(scanScope)
        } catch (e: NichtVerfuegbar) {
            // Scan gesperrt: Der Eintrag ist trotzdem weg, das Buch kommt mit dem nächsten möglichen Scan.
            log.warn("Scan nach dem Zurücknehmen nicht möglich: {}", e.message)
        }
    }
}
