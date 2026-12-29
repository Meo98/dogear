package app.liber.server.bibliothek

import app.liber.server.Einstellungen
import app.liber.server.backend.AbsIdQuelle
import app.liber.server.backend.AdminZugang
import app.liber.server.backend.KontenArt
import app.liber.server.backend.Zugang
import app.liber.server.bibliothek.lesen.AudioLeser
import app.liber.server.bibliothek.lesen.Extraktion
import app.liber.server.bibliothek.scan.Scanner
import app.liber.server.bibliothek.scan.Watcher
import app.liber.server.bibliothek.scan.Zeitplan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.ZoneId

/** Grund, aus dem ohne Admin-Token kein Scan läuft (Review 19b, I1); auch die 503-Meldung beim Anstossen. */
internal const val ERSTSCAN_BRAUCHT_TOKEN = "Erstscan braucht ABS_ADMIN_TOKEN_FILE"

/**
 * Die eigene Bibliothek, zusammengebaut aus den [Einstellungen]: Wurzeln (`buecherDir`, `hoerbuecherDir`),
 * Extraktion, Cover, Scanner, Watcher, nächtlicher Vollscan um `scanZeit` und die [NativeBibliothek].
 * Scanner, Watcher und Zeitplan arbeiten auf derselben Liste [wurzeln].
 *
 * Wurzeln, die fehlen, werden mit Warnung ausgelassen. Eine Wurzel ausserhalb von `MEDIEN_DIR` (real
 * aufgelöst) oder zwei ineinander verschachtelte Wurzeln brechen mit [IllegalStateException] ab: Das Lesen
 * im Web (`pubPfad`) liefert nur Dateien unter `MEDIEN_DIR` aus.
 *
 * [istAdmin] entscheidet, wer die eigene Bibliothek sehen darf (E18/E19), solange kein [zugang] gesetzt ist
 * (null = [AdminZugang] mit [istAdmin], der Hybrid); unter eigenen Konten kommt `KontoZugang` (Task 13). [absIds] liefert dem Scanner die
 * ABS-Items für die ID-Übernahme (E19, nur lesend); null = immer neue IDs. Ist [scanGesperrt] gesetzt (Grund),
 * läuft kein Scan: Scanner und Anstossen lehnen ab (503), Watcher und Zeitplan starten nicht; Lesen geht weiter.
 * [ffprobe] nur für Tests. [starten] räumt zuerst die Papierkörbe auf ([papierkorbAufraeumen]). [stoppen] bricht
 * auch [scope] ab.
 */
class NativeDienst(
    val db: BibliothekDb,
    private val einst: Einstellungen,
    private val scope: CoroutineScope,
    istAdmin: suspend (token: String) -> Boolean,
    ffprobe: String = Werkzeuge.ffprobe,
    absIds: AbsIdQuelle? = null,
    private val scanGesperrt: String? = null,
    zugang: Zugang? = null,
) {
    private val log = LoggerFactory.getLogger(NativeDienst::class.java)

    val wurzeln: List<Wurzel> = wurzelnPruefen(einst).map { (pfad, art) -> db.wurzel(pfad, art) }

    /** Ohne ffprobe kein Audio: Hörbücher werden dann ungültig, E-Books gehen weiter. */
    internal val extraktion: Extraktion = Extraktion(
        audio = AudioLeser(ffprobe = ffprobe).takeIf { Werkzeuge.vorhanden(ffprobe) }.also {
            if (it == null) log.warn("ffprobe ({}) nicht gefunden: Hörbücher gelten als ungültig", ffprobe)
        },
    )

    val cover: CoverAblage = CoverAblage(einst.stateDir, einst.cacheDir)

    val scanner: Scanner = Scanner(db, wurzeln, extraktion, cover, absIds = absIds, gesperrt = scanGesperrt, absWartenMs = einst.absWartenMs,
        nachlaufScope = scope,
        // Ignorierliste nach Wurzel und Grösse, Pfad-Wiederverwendung: nur unter eigenen Konten (Entscheid 14).
        eigeneRegeln = einst.konten == KontenArt.EIGEN,
    )

    val bibliothek: NativeBibliothek = NativeBibliothek(db, wurzeln, cover, scanner, zugang ?: AdminZugang(istAdmin))

    /** Im Probebetrieb kein Fortschritt (Etappe 2 ersetzt das). */
    val fortschritte: KeineFortschritte = KeineFortschritte(istAdmin)

    private val watcher = Watcher(wurzeln, scanner, scope)
    private val zeitplan = Zeitplan(scanner, einst.scanZeit, ZoneId.systemDefault(), scope)
    private var plan: Job? = null

    /** Startet Watcher und Zeitplan (der Zeitplan scannt kurz nach dem Start einmal ganz). */
    @Synchronized
    fun starten() {
        // Reste eines abgebrochenen Löschens; im Hybrid (Medien nur lesbar) gibt es keine, Fehler nur als WARN.
        papierkorbAufraeumen(wurzeln)
        if (scanGesperrt != null) {
            log.error("Eigene Bibliothek ohne Scan (kein Watcher, kein Zeitplan): {}", scanGesperrt)
            return
        }
        watcher.starten()
        plan = zeitplan.starten()
        log.info("Eigene Bibliothek: {} Wurzel(n), Vollscan täglich um {}", wurzeln.size, einst.scanZeit)
    }

    /**
     * Beendet Watcher und Zeitplan (wartet je bis 10 s auf ihr Ende), bricht angestossene Scans der
     * [NativeBibliothek] und [scope] ab; blockiert, darum nicht
     * aus einer Coroutine aufrufen. Idempotent.
     */
    @Synchronized
    fun stoppen() {
        watcher.stoppen()
        plan?.let { job ->
            val fertig = runBlocking { withTimeoutOrNull(10_000) { job.cancelAndJoin() } }
            if (fertig == null) log.warn("Zeitplan endete nicht innert 10 s")
        }
        plan = null
        bibliothek.scansBeenden()
        scope.cancel()
    }

    /** Die vorhandenen Wurzeln (Pfad, Art); fehlende werden geloggt, unzulässige brechen ab. */
    private fun wurzelnPruefen(einst: Einstellungen): List<Pair<Path, WurzelArt>> {
        val medien = try {
            einst.medienDir.toRealPath()
        } catch (e: IOException) {
            throw IllegalStateException("MEDIEN_DIR ${einst.medienDir} ist nicht lesbar: ${e.message}", e)
        }
        val vorhanden = listOf(einst.buecherDir to WurzelArt.BUECHER, einst.hoerbuecherDir to WurzelArt.HOERBUECHER)
            .mapNotNull { (roh, art) ->
                val pfad = roh.toAbsolutePath().normalize()
                if (!Files.isDirectory(pfad)) {
                    log.warn("Wurzel {} ({}) fehlt: ausgelassen", pfad, art.name.lowercase())
                    return@mapNotNull null
                }
                val real = pfad.toRealPath()
                check(real.startsWith(medien)) {
                    "Wurzel $pfad liegt nicht unter MEDIEN_DIR ${einst.medienDir}: BUECHER_DIR/HOERBUECHER_DIR anpassen"
                }
                Triple(pfad, art, real)
            }
        for (a in vorhanden) {
            for (b in vorhanden) {
                check(a === b || !a.third.startsWith(b.third)) {
                    "Wurzeln ${a.first} und ${b.first} sind verschachtelt: BUECHER_DIR und HOERBUECHER_DIR trennen"
                }
            }
        }
        return vorhanden.map { (pfad, art, _) -> pfad to art }
    }
}
