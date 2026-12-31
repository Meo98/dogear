package app.liber.server.bibliothek.scan

import app.liber.server.Einstellungen
import app.liber.server.backend.AbsIdIndex
import app.liber.server.backend.AbsIdQuelle
import app.liber.server.backend.NichtVerfuegbar
import app.liber.server.backend.absIdIndexVersuchen
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.BuchZeile
import app.liber.server.bibliothek.CoverAblage
import app.liber.server.bibliothek.CoverInfo
import app.liber.server.bibliothek.DateiZeile
import app.liber.server.bibliothek.KapitelZeile
import app.liber.server.bibliothek.Ortsangabe
import app.liber.server.bibliothek.Speicherung
import app.liber.server.bibliothek.SpurZeile
import app.liber.server.bibliothek.Wurzel
import app.liber.server.bibliothek.ftsText
import app.liber.server.bibliothek.lesen.Extrakt
import app.liber.server.bibliothek.lesen.Extraktion
import app.liber.server.bibliothek.lesen.LeserAusgelastet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

private val log = LoggerFactory.getLogger("app.liber.server.bibliothek.scan.Scanner")

/**
 * Was ein Scanlauf getan hat. [verschoben] sind Bücher, die über ino oder Fingerprint an einem neuen
 * Pfad wiedererkannt wurden; [fehlt] sind die in diesem Lauf neu als fehlend markierten.
 * [uebersprungen] nennt die Wurzeln (Pfad), die nach Ruling 13 ausgelassen wurden.
 */
data class ScanBericht(
    val neu: Int = 0,
    val geaendert: Int = 0,
    val verschoben: Int = 0,
    val unveraendert: Int = 0,
    val fehlt: Int = 0,
    val ungueltig: Int = 0,
    val uebersprungen: List<String> = emptyList(),
    /** Neue Bücher, die eine ABS-Item-ID übernommen haben (E19); zählt zu [neu]. */
    val uebernommen: Int = 0,
    /** Neue Kandidaten, die auf ABS warten und in diesem Lauf nicht angelegt wurden (Fix-Welle C, I1). */
    val zurueckgestellt: Int = 0,
    /** Bücher mit eigener ID, die nachträglich auf ihre ABS-ID umgeschlüsselt wurden (I1). */
    val umgeschluesselt: Int = 0,
)

/** Nach-Teilscans für Kandidaten, die auf ABS warten (Review Fix-Welle C, I1): nach 2, 5, 15 und 60 min. */
internal val NACHLAUF_MS: List<Long> = listOf(2L, 3L, 10L, 45L).map { it * 60_000 }

/** Höchstens so oft wird ein Buch mit vorübergehendem Lesefehler gelesen, danach gilt es bis zur Dateiänderung als ungültig. */
internal const val ERNEUT_MAX = 3

/** Abstand vor dem 2. und 3. Versuch. */
internal val ERNEUT_ABSTAND_MS: List<Long> = listOf(60L * 60 * 1000, 6L * 60 * 60 * 1000)

/** So viele Bücher schreibt der Scanner je Transaktion (E9). */
internal const val STAPEL = 100

/** Spalten in `buch.von_hand`, die der Scanner kennt (Ruling 10); die Verwaltung sperrt mit denselben Namen (Entscheid 13). */
internal object Feld {
    const val TITEL = "titel"
    const val UNTERTITEL = "untertitel"
    const val AUTOREN = "autoren"
    const val SPRECHER = "sprecher"
    const val REIHEN = "reihen"
    const val BESCHREIBUNG = "beschreibung"
    const val ISBN = "isbn"
    const val ASIN = "asin"
    const val SPRACHE = "sprache"
    const val VERLAG = "verlag"
    const val JAHR = "jahr"
    const val GENRES = "genres"
    const val TAGS = "tags"
    const val COVER = "cover"
}

/**
 * Der Scanner der eigenen Bibliothek. Er läuft die [wurzeln] ab, erkennt Bücher wieder
 * ([zuordnenAlle], Ruling 11), extrahiert nur neue oder geänderte (Grösse, mtime oder ino einer Datei,
 * Ruling 19) und markiert Verschwundene als fehlend, nie gelöscht. Alle Läufe stehen hinter einer
 * [Mutex]; es läuft höchstens einer gleichzeitig.
 *
 * «Fehlend» (E14) heisst: In einem vollständigen Lauf über die Wurzel bzw. den Teilbaum wurde das
 * Buch keinem Kandidaten zugeordnet. Für die Wiedererkennung ([Bestand]) zählt ein Buch als fehlend,
 * wenn sein gespeicherter Pfad nicht mehr existiert; Zeilen offline, leer oder unvollständig
 * gelisteter Wurzeln zählen dort immer als vorhanden (E15).
 *
 * Ein unverändertes Buch wird nicht neu geschrieben; nur wenn sich sein Ort (Pfad, Wurzel, Art,
 * dev/ino, Fingerprint) geändert hat oder es als fehlend markiert war, wird gezielt dieser Ort
 * nachgeführt. Ein Lauf ohne Änderungen schreibt also nichts (`gescannt` bleibt dann stehen).
 *
 * Extrahiert wird auf `Dispatchers.IO` mit höchstens [parallel] Büchern gleichzeitig (E7). Meldet ein
 * Leser [LeserAusgelastet], wartet das Buch mit wachsendem Abstand bis höchstens [ausgelastetGrenzeMs]
 * und bleibt sonst für den nächsten Lauf liegen (E10): kein Eintrag, nichts ungültig, nichts fehlend.
 *
 * Ein neues Buch übernimmt die ABS-Item-ID aus [absIds], wenn genau ein ABS-Item denselben absoluten
 * Pfad hat und die ID in `liber.db` noch frei ist (E19). Damit diese Übernahme nie verloren geht (Fix-Welle C, I1):
 * - Lässt sich der ABS-Index nicht laden, wird in diesem Lauf kein neues Buch angelegt (später erneut).
 * - Kennt ABS den Pfad nicht, wartet der Kandidat (`wartet_auf_abs`) und bekommt erst nach [absWartenMs] ab dem
 *   ersten Sehen eine eigene ID; das gilt für jeden Lauf (Vollscan, Teilscan, Watcher, Anstossen).
 * - Meldet ABS den Pfad, aber mehrdeutig oder mit einer schon vergebenen ID, gibt es sofort eine eigene ID.
 * - Ein Vollscan schlüsselt Bücher mit eigener ID (`abs_id_offen`), ohne lokalen Fortschritt, auf die ABS-ID
 *   um, sobald ABS ihren Pfad eindeutig meldet ([BibliothekDb.umschluesseln], Cover-Ordner zieht mit).
 * Ohne [absIds] (nur Tests; im Betrieb sperrt [gesperrt] dann jeden Scan) gibt es sofort eigene IDs.
 * Wiedererkannte Bücher behalten ihre ID. Ist [gesperrt] gesetzt (Grund, z. B. kein Lese-Schlüssel für die
 * ID-Übernahme), läuft kein Scan: jeder Lauf und [anstossen] werfen [NichtVerfuegbar] mit diesem Grund.
 *
 * Mit [eigeneRegeln] gilt die Ignorierliste nur für dasselbe Buch (Wurzel + relpfad mit Grösse oder Fingerprint,
 * `(dev, ino)` mit Grösse); veraltete Einträge löscht der Lauf. Liegt am Pfad eines fehlenden Buchs ein anderes,
 * bekommt es eine neue ID (eine WARN), und das fehlende bleibt samt Fortschritt stehen (Entscheid 14).
 */
class Scanner(
    private val db: BibliothekDb,
    private val wurzeln: List<Wurzel>,
    private val extraktion: Extraktion,
    private val cover: CoverAblage,
    private val uhr: () -> Long = System::currentTimeMillis,
    private val parallel: Int = 4,
    private val ausgelastetGrenzeMs: Long = 60_000,
    private val absIds: AbsIdQuelle? = null,
    private val gesperrt: String? = null,
    private val absWartenMs: Long = Einstellungen.ABS_WARTEN_VORGABE_MS,
    /** Scope für die Nach-Teilscans wartender Kandidaten; null = keine (Tests ohne Nachlauf). */
    private val nachlaufScope: CoroutineScope? = null,
    /** Abstände zwischen den Nach-Teilscans (zusammengezählt 2, 5, 15, 60 min). */
    private val nachlaufMs: List<Long> = NACHLAUF_MS,
    /**
     * Eigene Regeln (nur unter eigenen Konten, Entscheid 14): Ignorierliste nach Wurzel und Grösse, Pfad-Wiederverwendung
     * durch ein anderes Buch gibt eine neue ID. Ohne gilt die Etappe-1-Regel (`nativ`+`abs` unverändert).
     */
    internal val eigeneRegeln: Boolean = false,
) {
    init {
        require(parallel >= 1) { "parallel muss mindestens 1 sein" }
    }

    private val sperre = Mutex()
    private val laeuftIntern = MutableStateFlow(false)

    /** true, solange ein Lauf (Voll- oder Teilscan) arbeitet. */
    val laeuft: StateFlow<Boolean> = laeuftIntern.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val arbeiter = Dispatchers.IO.limitedParallelism(parallel)

    /**
     * Nur Tests (K3): läuft je Stapel zwischen Extraktion und Schreiben, damit ein Test dort eine Änderung von Hand
     * einschieben kann. Im Betrieb immer null.
     */
    @Volatile
    internal var vorSchreiben: (() -> Unit)? = null

    /** Ein angestossener Vollscan, der noch auf die Sperre wartet (höchstens einer). */
    private val wartend = AtomicReference<Job?>(null)

    /**
     * Startet einen Vollscan im Hintergrund; Fehler werden geloggt. Wartet schon ein angestossener
     * Scan auf seinen Beginn, kommt kein weiterer dazu: Dann gibt es dessen Job zurück. Ein gerade
     * laufender Scan zählt nicht als wartend, danach folgt also höchstens noch einer.
     */
    fun anstossen(scope: CoroutineScope): Job = synchronized(wartend) {
        pruefeFrei()
        wartend.get()?.takeIf { it.isActive }?.let { return it }
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val b = vollscanMit { wartend.compareAndSet(job, null) }
                log.info("Scan fertig: {}", b)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error("Scan fehlgeschlagen", e)
            } finally {
                wartend.compareAndSet(job, null)
            }
        }
        wartend.set(job)
        job.start()
        job
    }

    /** Läuft alle Wurzeln ab. */
    suspend fun vollscan(): ScanBericht = vollscanMit {}

    /**
     * Ein [vollscan], der jedes vorhandene Buch als geändert behandelt (Etappe 3, `--neu-lesen`): Alle werden neu
     * extrahiert, auch ohne Dateiänderung, damit neue Leseregeln (z. B. die Namensaufteilung) überall gelten. Es gilt
     * alles wie beim Vollscan: dieselbe Sperre, Felder in `von_hand` bleiben, die Spurfolge bleibt nach Ruling 8,
     * und neue Bücher bekommen ihre ID wie sonst (mit einer werfenden [AbsIdQuelle] also keine, sie warten).
     */
    suspend fun allesNeuLesen(): ScanBericht = vollscanMit(alleNeu = true) {}

    /** [vollscan]; [beginnt] läuft, sobald der Lauf die Sperre hat. Mit [alleNeu] siehe [allesNeuLesen]. */
    private suspend fun vollscanMit(alleNeu: Boolean = false, beginnt: () -> Unit): ScanBericht = exklusiv {
        beginnt()
        val jetzt = uhr()
        val zeilen = db.zeilen()
        val mitZeilen = zeilen.mapTo(HashSet()) { it.wurzelId }
        val uebersprungen = mutableListOf<String>()
        val unsicher = HashSet<Long>()
        val gelistet = mutableListOf<Gelistet>()
        for (w in wurzeln) {
            val lauf = ordnerLauf(w)
            when {
                !lauf.lesbar -> {
                    log.warn("Wurzel {} ist offline; nichts wird als fehlend markiert", w.pfad)
                    uebersprungen += w.pfad.toString()
                    unsicher += w.id
                }
                lauf.kandidaten.isEmpty() && w.id in mitZeilen -> {
                    log.warn("Wurzel {} ist leer, hat aber gespeicherte Bücher; nichts wird als fehlend markiert", w.pfad)
                    uebersprungen += w.pfad.toString()
                    unsicher += w.id
                }
                else -> gelistet += Gelistet(w, lauf.kandidaten, lauf.vollstaendig) { true }
            }
        }
        laufen(jetzt, zeilen, gelistet, unsicher, nachtraeglich = true, alleNeu = alleNeu).copy(uebersprungen = uebersprungen)
    }

    /**
     * Scannt nur den Teilbaum [schluessel] (oberster Eintrag unter der Wurzel, Ruling 18).
     * Mit [weg] wird nichts gelistet, nur die Bücher dieses Teilbaums, deren Pfad nicht mehr existiert,
     * werden als fehlend markiert.
     */
    suspend fun teilscan(wurzel: Wurzel, schluessel: String, weg: Boolean): ScanBericht = exklusiv {
        val jetzt = uhr()
        val zeilen = db.zeilen()
        val imTeilbaum: (String) -> Boolean = { rel -> rel == schluessel || rel.startsWith("$schluessel/") }
        // Andere Wurzeln, die gerade offline wirken, zählen als vorhanden (E15).
        val unsicher = wurzeln.filter { w -> w.id != wurzel.id && wirktOffline(w, zeilen) }.mapTo(HashSet()) { it.id }
        // Ein ausgehängter Mountpoint ist oft ein leerer, lesbarer Ordner: dann auch nichts tun (Ruling 13).
        if (wirktOffline(wurzel, zeilen)) {
            log.warn("Wurzel {} ist offline oder leer; Teilscan {} übersprungen", wurzel.pfad, schluessel)
            return@exklusiv ScanBericht(uebersprungen = listOf(wurzel.pfad.toString()))
        }
        if (weg) {
            val ids = zeilen.filter { z ->
                z.wurzelId == wurzel.id && z.fehltSeit == null && imTeilbaum(z.buch.relPfad) && !existiert(wurzel, z)
            }.map { it.buch.id }
            withContext(Dispatchers.IO) { db.fehltSetzen(ids, jetzt) }
            return@exklusiv ScanBericht(fehlt = ids.size)
        }
        val lauf = ordnerLauf(wurzel, schluessel)
        laufen(jetzt, zeilen, listOf(Gelistet(wurzel, lauf.kandidaten, lauf.vollstaendig, imTeilbaum)), unsicher, nachtraeglich = false)
    }

    /** Wirft [NichtVerfuegbar], wenn Scans gesperrt sind ([gesperrt]). */
    private fun pruefeFrei() {
        gesperrt?.let { grund ->
            log.error("Scan abgelehnt: {}", grund)
            throw NichtVerfuegbar(grund)
        }
    }

    private suspend fun exklusiv(block: suspend () -> ScanBericht): ScanBericht {
        pruefeFrei()
        return exklusivFrei(block)
    }

    private suspend fun exklusivFrei(block: suspend () -> ScanBericht): ScanBericht = sperre.withLock {
        laeuftIntern.value = true
        try {
            withContext(Dispatchers.IO) { block() }
        } finally {
            laeuftIntern.value = false
        }
    }

    /** Eine gelistete Wurzel (ganz oder Teilbaum); [bereich] sagt, welche relpfade der Lauf abdeckt. */
    private class Gelistet(val wurzel: Wurzel, val kandidaten: List<Kandidat>, var vollstaendig: Boolean, val bereich: (String) -> Boolean)

    private enum class Art { NEU, GEAENDERT, VERSCHOBEN, UNVERAENDERT, ZURUECKGESTELLT }

    /** [speicherung] bzw. [ort] ist das Geschriebene; beide null: nichts zu schreiben. */
    private class Ergebnis(
        val art: Art,
        val ungueltig: Boolean,
        val speicherung: Speicherung? = null,
        val ort: Ortsangabe? = null,
        /** Teilbaum (Wurzel, oberster Eintrag) eines zurückgestellten Kandidaten für den Nachlauf. */
        val nachlauf: Pair<Long, String>? = null,
    )

    /** Ein zu bearbeitender Kandidat; [alt] ist null bei einem neuen Buch. */
    private class Arbeit(val k: Kandidat, val alt: BuchZeile?, val treffer: Treffer?)

    /**
     * Kern eines Laufs: zuordnen (einmal für alle Kandidaten, E16), extrahieren und stapelweise
     * schreiben, dann in vollständig gelaufenen Bereichen die nicht gesehenen Bücher als fehlend
     * markieren. Zeilen von Wurzeln in [unsicher] (offline, leer) oder von unvollständig gelisteten
     * Wurzeln gelten als vorhanden, damit kein Kandidat ihre IDs über ino oder Fingerprint nimmt (E15).
     * Mit [nachtraeglich] (Vollscan) werden danach Bücher mit eigener ID auf ihre ABS-ID umgeschlüsselt (I1).
     * Mit [alleNeu] wird jedes wiedererkannte Buch neu extrahiert, auch mit unveränderten Dateien ([allesNeuLesen]).
     */
    private suspend fun laufen(
        jetzt: Long,
        zeilen: List<BuchZeile>,
        gelistet: List<Gelistet>,
        unsicher: Set<Long>,
        nachtraeglich: Boolean,
        alleNeu: Boolean = false,
    ): ScanBericht {
        val nachWurzel = wurzeln.associateBy { it.id }
        val gelistetNach = gelistet.associateBy { it.wurzel.id }

        // Doppelte Kandidaten (gleiche Wurzel und relpfad) kann es nur durch einen Fehler geben (E16).
        val kandidaten = mutableListOf<Kandidat>()
        val schluessel = HashSet<Pair<Long, String>>()
        for (g in gelistet) {
            for (k in g.kandidaten) {
                if (schluessel.add(k.wurzel.id to k.relPfad)) {
                    kandidaten += k
                } else {
                    log.error("Kandidat {} doppelt im Lauf, übersprungen", k.relPfad)
                    g.vollstaendig = false
                }
            }
        }

        val sicher = gelistet.filter { it.vollstaendig }.mapTo(HashSet()) { it.wurzel.id }
        val bestandExistiert: (BuchZeile) -> Boolean = { z ->
            val w = nachWurzel[z.wurzelId]
            // Unbekannte Wurzel (nicht mehr konfiguriert), offline oder unvollständig gelistet: vorhanden.
            w == null || z.wurzelId in unsicher || (z.wurzelId in gelistetNach && z.wurzelId !in sicher) || existiert(w, z)
        }
        val gesehen = HashSet<String>()
        // Unter eigenen Regeln darf eine fehlende Zeile, deren Pfad ein anderes Buch belegt, nur in sicher und
        // vollständig gelisteten Wurzeln über ino oder Fingerprint woanders wiedererkannt werden (E15).
        val frei: (BuchZeile) -> Boolean = { z ->
            nachWurzel[z.wurzelId] != null && z.wurzelId !in unsicher && !(z.wurzelId in gelistetNach && z.wurzelId !in sicher)
        }
        val bestand = Bestand(zeilen, db.ignoriert(), eigeneRegeln, gesehen, frei, bestandExistiert)

        val fingerprints = ConcurrentHashMap<Kandidat, String>()
        val unlesbar = HashSet<Kandidat>()
        val fp: (Kandidat) -> String = { k ->
            fingerprints[k] ?: try {
                fingerprint(k.dateien).also { fingerprints[k] = it }
            } catch (e: IOException) {
                log.warn("Fingerprint für {} nicht lesbar: {}", k.pfad, e.message)
                unlesbar += k
                "" // passt zu keinem gespeicherten Fingerprint
            }
        }

        val zuordnungen: List<Zuordnung?> = try {
            zuordnenAlle(kandidaten, bestand, fp)
        } catch (e: IllegalStateException) {
            log.error("Zuordnung gescheitert, Lauf gilt als unvollständig: {}", e.message)
            gelistet.forEach { it.vollstaendig = false }
            einzelnZuordnen(kandidaten, zeilen, bestand, gesehen, fp)
        }
        // Ohne Pfade im Log: nur die ID des fehlenden Buchs.
        for (id in bestand.wiederverwendet) {
            log.warn("Pfad des fehlenden Buchs {} trägt jetzt ein anderes Buch: neue ID, das fehlende bleibt samt Fortschritt", id)
        }
        for (id in bestand.veralteteIgnorierte) {
            if (db.ignoriertEntfernen(id) != null) log.info("Eintrag {} der Ignorierliste gelöscht: an seinem Ort liegt ein anderes Buch", id)
        }

        val nachId = zeilen.associateBy { it.buch.id }
        val arbeiten = mutableListOf<Arbeit>()
        kandidaten.forEachIndexed { i, k ->
            when (val z = zuordnungen[i]) {
                null, Zuordnung.Ignoriert -> Unit
                Zuordnung.Neu -> if (k in unlesbar) {
                    // Ohne lesbaren Fingerprint könnte es ein verschobenes Buch sein: nicht neu anlegen.
                    gelistetNach[k.wurzel.id]?.vollstaendig = false
                } else {
                    arbeiten += Arbeit(k, null, null)
                }
                is Zuordnung.Bekannt -> {
                    gesehen += z.id
                    arbeiten += Arbeit(k, nachId.getValue(z.id), z.wie)
                }
            }
        }

        // ABS-IDs nur holen, wenn es neue Bücher oder (im Vollscan) offene eigene IDs gibt (E19, I1).
        val brauchtIndex = arbeiten.any { it.alt == null } || (nachtraeglich && zeilen.any { it.absIdOffen && !it.absIdGeprueft })
        val quelle = absIds
        val index: AbsIdIndex? = if (quelle != null && brauchtIndex) absIdIndexVersuchen(quelle) else null
        val neueIds = NeueIds(index, mitQuelle = quelle != null, jetzt)

        var bericht = ScanBericht()
        val nachlaufZiele = HashSet<Pair<Long, String>>()
        for (stapel in arbeiten.chunked(STAPEL)) {
            val ergebnisse = coroutineScope {
                stapel.map { a -> async(arbeiter) { bearbeiten(a, jetzt, fingerprints, neueIds, alleNeu) } }.awaitAll()
            }.filterNotNull()
            if (ergebnisse.any { it.speicherung != null }) vorSchreiben?.invoke()
            stapelweise(ergebnisse.mapNotNull { it.speicherung }, { it.zeile.buch.relPfad }, db::speichernStapel)
            stapelweise(ergebnisse.mapNotNull { it.ort }, { it.relPfad }, db::ortNachfuehrenStapel)
            for (e in ergebnisse) {
                e.nachlauf?.let { nachlaufZiele += it }
                bericht = when (e.art) {
                    Art.NEU -> bericht.copy(neu = bericht.neu + 1)
                    Art.GEAENDERT -> bericht.copy(geaendert = bericht.geaendert + 1)
                    Art.VERSCHOBEN -> bericht.copy(verschoben = bericht.verschoben + 1)
                    Art.UNVERAENDERT -> bericht.copy(unveraendert = bericht.unveraendert + 1)
                    Art.ZURUECKGESTELLT -> bericht.copy(zurueckgestellt = bericht.zurueckgestellt + 1)
                }
                if (e.ungueltig) bericht = bericht.copy(ungueltig = bericht.ungueltig + 1)
            }
        }

        // Fehlend nur dort, wo vollständig gelistet wurde (Ruling 13, E11).
        val fehlend = gelistet.filter { it.vollstaendig }.flatMap { g ->
            zeilen.filter { z ->
                z.wurzelId == g.wurzel.id && z.fehltSeit == null && z.buch.id !in gesehen && g.bereich(z.buch.relPfad)
            }.map { it.buch.id }
        }
        db.fehltSetzen(fehlend, jetzt)
        gelistet.filter { !it.vollstaendig }.forEach { log.warn("Lauf in {} unvollständig; nichts als fehlend markiert", it.wurzel.pfad) }

        // Warteliste (I1): angelegte Bücher und in vollständig gelisteten Bereichen verschwundene Kandidaten fallen weg.
        val vollstaendig = gelistet.filter { it.vollstaendig }.associateBy { it.wurzel.id }
        val verschwunden = db.wartende().filter { (w, rel) ->
            vollstaendig[w]?.let { g -> g.bereich(rel) && (w to rel) !in schluessel } ?: false
        }
        db.wartendeEntfernen(verschwunden)
        if (quelle != null && index == null && bericht.zurueckgestellt > 0) {
            log.warn("ABS-Index nicht geladen: {} neue Bücher zurückgestellt, Lauf unvollständig (nächster Lauf erneut)", bericht.zurueckgestellt)
        } else if (bericht.zurueckgestellt > 0) {
            log.info("{} neue Bücher warten auf ihr ABS-Item (höchstens {} h)", bericht.zurueckgestellt, absWartenMs / 3_600_000)
        }
        val umgeschluesselt = if (nachtraeglich && index != null) nachtraeglichUebernehmen(index) else 0
        nachlaufPlanen(nachlaufZiele)
        // Erster vollständiger Vollscan (I3): alle Wurzeln gelistet, nichts ausgelassen, ABS-Index nicht ausgefallen.
        if (nachtraeglich && unsicher.isEmpty() && gelistet.all { it.vollstaendig } && !(quelle != null && brauchtIndex && index == null)) {
            db.erstscanFertigSetzen(jetzt)
        }

        val uebernommen = neueIds.uebernommen()
        if (bericht.neu > 0) {
            if (index != null && index.groesse > 0 && uebernommen == 0) {
                log.warn("0 von {} neuen Büchern haben eine ABS-ID übernommen, obwohl ABS {} Pfade meldet: Pfade prüfen", bericht.neu, index.groesse)
            } else {
                log.info("{} von {} neuen Büchern haben eine ABS-ID übernommen", uebernommen, bericht.neu)
            }
        }
        return bericht.copy(fehlt = fehlend.size, uebernommen = uebernommen, umgeschluesselt = umgeschluesselt)
    }

    /**
     * Nachträgliche Übernahme (I1): Jedes Buch mit offener ID, dessen Pfad ABS jetzt eindeutig meldet, bekommt die
     * ABS-ID, wenn sie frei ist und kein lokaler Fortschritt an der eigenen ID hängt (der bliebe sonst zurück).
     * Meldet ABS genau die eigene ID, gilt sie als bestätigt. Zuerst zieht der Cover-Ordner um, dann die Zeile;
     * scheitert die Zeile, zieht er zurück. Gibt die Zahl der umgeschlüsselten Bücher.
     */
    private fun nachtraeglichUebernehmen(index: AbsIdIndex): Int {
        var anzahl = 0
        val nachWurzel = wurzeln.associateBy { it.id }
        for (z in db.zeilen().filter { it.absIdOffen && !it.absIdGeprueft }) {
            val w = nachWurzel[z.wurzelId] ?: continue
            val pfad = w.pfad.resolve(z.buch.relPfad)
            val real = try {
                pfad.toRealPath()
            } catch (e: IOException) {
                null
            }
            val ids = index.ids(listOfNotNull(pfad, real))
            // ABS kennt den Pfad (noch) nicht: offen lassen, ein späterer Vollscan fragt wieder.
            if (ids.isEmpty()) continue
            val alt = z.buch.id
            if (alt in ids && ids.size == 1) {
                db.absIdBestaetigen(alt)
                continue
            }
            val abs = ids.singleOrNull()
            if (abs == null || db.zeile(abs) != null || db.hatLokalenFortschritt(alt)) {
                // Klärt sich nicht von selbst: geprüft, kein nächtlicher ABS-Abgleich mehr für dieses Buch.
                log.debug("{} bleibt bei seiner ID: ABS-ID mehrdeutig ({}), vergeben oder lokaler Fortschritt", z.buch.relPfad, ids.size)
                db.absIdGeprueftSetzen(alt)
                continue
            }
            try {
                cover.umbenennen(alt, abs)
            } catch (e: Exception) {
                log.warn("Cover von {} nicht umgezogen ({}): ID bleibt", z.buch.relPfad, e.toString())
                continue
            }
            val ok = try {
                db.umschluesseln(alt, abs)
            } catch (e: Exception) {
                log.error("Umschlüsseln von {} gescheitert", z.buch.relPfad, e)
                false
            }
            if (ok) {
                anzahl++
                log.info("{} übernimmt nachträglich die ABS-ID {} (vorher {})", z.buch.relPfad, abs, alt)
            } else {
                runCatching { cover.umbenennen(abs, alt) }.onFailure { log.error("Cover von {} nicht zurückgezogen", z.buch.relPfad, it) }
            }
        }
        return anzahl
    }

    /** Teilbäume, die auf ihren Nachlauf warten, und der laufende Nachlauf (beides unter `synchronized(nachlaufOffen)`). */
    private val nachlaufOffen = HashSet<Pair<Long, String>>()
    private var nachlaufJob: Job? = null

    /**
     * Plant für [ziele] (Wurzel, oberster Eintrag) begrenzte Nach-Teilscans nach [nachlaufMs] (Review Fix-Welle C, I1):
     * Ein angefordertes Buch, auf dessen ABS-Item der Lauf noch wartete, kommt so ohne den Nachtscan dazu. Es läuft
     * höchstens ein Nachlauf; neue Ziele kommen in den laufenden. Ziele, die nach dem letzten Abstand noch warten,
     * bleiben dem nächsten regulären Lauf überlassen.
     */
    private fun nachlaufPlanen(ziele: Set<Pair<Long, String>>) {
        val scope = nachlaufScope ?: return
        if (ziele.isEmpty() || nachlaufMs.isEmpty()) return
        synchronized(nachlaufOffen) {
            nachlaufOffen += ziele
            if (nachlaufJob?.isActive == true) return
            nachlaufJob = scope.launch {
                try {
                    for (abstand in nachlaufMs) {
                        delay(abstand)
                        val runde = synchronized(nachlaufOffen) { nachlaufOffen.toList().also { nachlaufOffen.clear() } }
                        if (runde.isEmpty()) break
                        for ((wurzelId, schluessel) in runde) {
                            val w = wurzeln.firstOrNull { it.id == wurzelId } ?: continue
                            try {
                                teilscan(w, schluessel, weg = false)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                log.warn("Nach-Teilscan {} fehlgeschlagen: {}", schluessel, e.toString())
                            }
                        }
                    }
                } finally {
                    synchronized(nachlaufOffen) { nachlaufOffen.clear() }
                }
            }
        }
    }

    /**
     * Schreibt [liste] in einer Transaktion; scheitert das, jedes Element einzeln, damit eine
     * fehlerhafte Zeile nicht alle anderen aufhält (sie wird geloggt und im nächsten Lauf erneut versucht).
     */
    private fun <T> stapelweise(liste: List<T>, name: (T) -> String, schreiben: (List<T>) -> Unit) {
        if (liste.isEmpty()) return
        try {
            schreiben(liste)
        } catch (e: Exception) {
            log.warn("Stapel nicht geschrieben ({}), einzeln weiter", e.message)
            for (x in liste) {
                try {
                    schreiben(listOf(x))
                } catch (e2: Exception) {
                    log.error("Buch {} nicht geschrieben", name(x), e2)
                }
            }
        }
    }

    /**
     * Ersatz, falls [zuordnenAlle] wirft (E16): jeder Kandidat einzeln; einer, der wieder wirft,
     * wird übersprungen (null). Schon vergebene IDs stehen in [gesehen].
     */
    private fun einzelnZuordnen(
        kandidaten: List<Kandidat>,
        zeilen: List<BuchZeile>,
        bestand: Bestand,
        gesehen: MutableSet<String>,
        fp: (Kandidat) -> String,
    ): List<Zuordnung?> {
        check(bestand.gesehen === gesehen)
        return kandidaten.map { k ->
            try {
                zuordnenAlle(listOf(k), bestand, fp).single().also { z -> if (z is Zuordnung.Bekannt) gesehen += z.id }
            } catch (e: IllegalStateException) {
                log.error("Kandidat {} übersprungen: {}", k.relPfad, e.message)
                // Seine Pfad-Zeile darf nicht als fehlend gelten.
                zeilen.firstOrNull { it.wurzelId == k.wurzel.id && it.buch.relPfad == k.relPfad }?.let { gesehen += it.buch.id }
                null
            }
        }
    }

    /** Die ID eines neuen Buchs: aus ABS, eigene (UUID, gilt als offen) oder noch keine (warten). */
    private sealed interface IdWahl {
        data class Abs(val id: String) : IdWahl
        /** [geprueft]: ABS meldet den Pfad mehrdeutig oder mit vergebener ID (bleibt eigen). */
        data class Eigen(val id: String, val geprueft: Boolean) : IdWahl
        data object Warten : IdWahl
    }

    /**
     * IDs für neue Bücher eines Laufs (I1): die ABS-ID aus [index], wenn eindeutig und weder in `liber.db` noch
     * schon in diesem Lauf vergeben. Kennt ABS den Pfad nicht, wartet der Kandidat bis [absWartenMs] ab dem ersten
     * Sehen; ist [index] null (ABS nicht geladen), wartet er immer. Ohne Quelle ([mitQuelle] false) sofort eine UUID.
     */
    private inner class NeueIds(private val index: AbsIdIndex?, private val mitQuelle: Boolean, private val jetzt: Long) {
        private val vergeben = ConcurrentHashMap.newKeySet<String>()

        /** Übernommene ABS-IDs, die auch geschrieben wurden. */
        fun uebernommen(): Int = vergeben.count { db.zeile(it) != null }

        fun fuer(k: Kandidat): IdWahl {
            if (!mitQuelle) return IdWahl.Eigen(UUID.randomUUID().toString(), geprueft = false)
            if (index == null) {
                // ABS nicht erreichbar: merken, aber die Wartezeit steht still.
                db.wartenPausieren(k.wurzel.id, k.relPfad, jetzt)
                return IdWahl.Warten
            }
            val pfade = listOfNotNull(
                k.wurzel.pfad.resolve(k.relPfad),
                try {
                    k.pfad.toRealPath()
                } catch (e: IOException) {
                    null
                },
            )
            val ids = index.ids(pfade)
            if (ids.isEmpty()) {
                val gewartet = db.gewartet(k.wurzel.id, k.relPfad, jetzt)
                if (gewartet < absWartenMs) return IdWahl.Warten
                log.info("{} hat seit {} h kein ABS-Item: eigene ID", k.relPfad, gewartet / 3_600_000)
                return IdWahl.Eigen(UUID.randomUUID().toString(), geprueft = false)
            }
            val abs = ids.singleOrNull()
            if (abs != null && db.zeile(abs) == null && vergeben.add(abs)) {
                log.debug("{} übernimmt die ABS-ID {}", k.relPfad, abs)
                return IdWahl.Abs(abs)
            }
            // Klärt sich nicht durch Warten: eigene ID, gleich als geprüft (kein nächtlicher Abgleich).
            log.debug("ABS-ID für {} mehrdeutig oder schon vergeben: neue ID", k.relPfad)
            return IdWahl.Eigen(UUID.randomUUID().toString(), geprueft = true)
        }
    }

    /**
     * Bearbeitet einen Kandidaten; null, wenn er in diesem Lauf liegen bleibt (ausgelastet, Fehler).
     * Mit [alleNeu] gilt ein bekanntes Buch nie als unverändert und wird neu extrahiert.
     */
    private suspend fun bearbeiten(a: Arbeit, jetzt: Long, fingerprints: Map<Kandidat, String>, neueIds: NeueIds, alleNeu: Boolean): Ergebnis? {
        val k = a.k
        val alt = a.alt
        val altDateien = alt?.let { db.dateien(it.buch.id) }.orEmpty()
        val summe = k.dateien.sumOf { it.groesse }
        // Wechselt ein Buch zwischen Einzeldatei und Ordner, wird es neu gelesen; war es nur vorübergehend
        // ungültig, auch ohne Dateiänderung, sobald sein Abstand um ist (höchstens ERNEUT_MAX Versuche).
        val unveraendert = alt != null && alt.istDatei == k.istDatei && gleicheDateien(altDateien, k)
        val erneutFaellig = alt != null && alt.erneutLesen && (alt.erneutAb ?: 0) <= jetzt
        val dateienGleich = unveraendert && !erneutFaellig && !alleNeu
        // Bisherige Versuche zählen nur ohne Dateiänderung; eine geänderte Datei beginnt von vorn.
        val bisherVersuche = if (alt != null && unveraendert) alt.erneutVersuche else 0
        val fingerprint = if (dateienGleich && alt?.fingerprint != null && alt.fingerprint.substringBefore(':') == summe.toString()) {
            alt.fingerprint
        } else {
            fingerprints[k] ?: try {
                fingerprint(k.dateien)
            } catch (e: IOException) {
                log.warn("Fingerprint für {} nicht lesbar: {}", k.pfad, e.message)
                alt?.fingerprint
            }
        }
        val art = when {
            alt == null -> Art.NEU
            a.treffer == Treffer.INODE || a.treffer == Treffer.FINGERPRINT -> Art.VERSCHOBEN
            dateienGleich -> Art.UNVERAENDERT
            else -> Art.GEAENDERT
        }

        if (dateienGleich && alt != null) {
            // Nur Pfad, dev und ino nachführen und `fehlt_seit` löschen, und das nur, wenn sich etwas geändert hat.
            // Eine umbenannte Einzeldatei heisst anders, ist aber dieselbe Datei.
            val artNach = if (k.istDatei) k.dateien.associate { it.relPfad to altDateien.single().art } else altDateien.associate { it.relPfad to it.art }
            val dateien = k.dateien.map { d -> dateiZeile(d, artNach[d.relPfad] ?: dbArt(d, null)) }
            val ort = Ortsangabe(alt.buch.id, k.wurzel.id, k.relPfad, k.istDatei, k.dev, k.ino, fingerprint, summe, jetzt, dateien)
            val gleich = alt.wurzelId == ort.wurzelId && alt.buch.relPfad == ort.relPfad && alt.istDatei == ort.istDatei &&
                alt.dev == ort.dev && alt.ino == ort.ino && alt.fingerprint == ort.fingerprint && alt.buch.groesse == summe &&
                alt.fehltSeit == null && altDateien.sortedBy { it.relPfad } == dateien.sortedBy { it.relPfad }
            // Ungültig zählt nur, wer in diesem Lauf extrahiert wurde.
            return Ergebnis(art, false, ort = if (gleich) null else ort)
        }

        // Die ID eines neuen Buchs steht vor dem Lesen fest: Wer auf ABS wartet, wird gar nicht erst gelesen.
        val wahl = if (alt == null) neueIds.fuer(k) else null
        if (wahl == IdWahl.Warten) {
            return Ergebnis(Art.ZURUECKGESTELLT, false, nachlauf = k.wurzel.id to k.relPfad.substringBefore('/'))
        }
        val e = extrahieren(k) ?: return null
        val id = alt?.buch?.id ?: when (wahl) {
            is IdWahl.Abs -> wahl.id
            is IdWahl.Eigen -> wahl.id
            else -> error("keine ID")
        }
        val offenNeu = wahl is IdWahl.Eigen
        val geprueftNeu = (wahl as? IdWahl.Eigen)?.geprueft == true
        val vonHand = alt?.vonHand.orEmpty()
        val coverInfo = if (Feld.COVER !in vonHand && e.cover != null) {
            try {
                cover.speichern(id, e.cover)
            } catch (ex: IOException) {
                log.warn("Cover für {} nicht gespeichert: {}", k.pfad, ex.message)
                null
            }
        } else {
            null
        }
        val neuLesen = Neulesen(offenNeu, geprueftNeu, bisherVersuche)
        val zeile = uebernehmen(id, alt, k, e, fingerprint, summe, jetzt, coverInfo, neuLesen)
        val dateien = k.dateien.map { d -> dateiZeile(d, dbArt(d, e.primaer)) }
        val (spuren, kapitel) = spurenUndKapitel(alt, altDateien, k, e)
        // In der Schreib-Transaktion gegen die dann gespeicherte Zeile neu bilden: Ein inzwischen von Hand
        // gesetztes Feld bleibt so stehen. Ist ein bekanntes Buch inzwischen weg, wird es nicht neu angelegt.
        val neuBerechnen: (BuchZeile?) -> BuchZeile? = { aktuell ->
            if (alt != null && aktuell == null) null else uebernehmen(id, aktuell, k, e, fingerprint, summe, jetzt, coverInfo, neuLesen)
        }
        return Ergebnis(art, e.ungueltig, Speicherung(zeile, dateien, spuren, kapitel, ftsText(zeile.buch), neuBerechnen))
    }

    /** ID-Stand eines neuen Buchs und bisherige Versuche für das Neulesen (an [uebernehmen]). */
    private class Neulesen(val offen: Boolean, val geprueft: Boolean, val bisherVersuche: Int)

    /**
     * Setzt das Neulesen nach einer Extraktion: Ohne vorübergehenden Fehler ([erneut] false) nichts mehr offen.
     * Sonst zählt dieser Versuch mit; unter [ERNEUT_MAX] kommt der nächste nach [ERNEUT_ABSTAND_MS], danach bleibt
     * das Buch bis zur nächsten Dateiänderung, wie es ist.
     */
    private fun BuchZeile.mitNeulesen(erneut: Boolean, bisher: Int, jetzt: Long, k: Kandidat): BuchZeile {
        if (!erneut) return copy(erneutLesen = false, erneutVersuche = 0, erneutAb = null)
        val versuche = bisher + 1
        if (versuche >= ERNEUT_MAX) {
            log.warn("{}: {} Versuche mit Zeitüberschreitung, bis zur nächsten Dateiänderung ungültig", k.relPfad, versuche)
            return copy(erneutLesen = false, erneutVersuche = versuche, erneutAb = null)
        }
        val abstand = ERNEUT_ABSTAND_MS[minOf(versuche - 1, ERNEUT_ABSTAND_MS.size - 1)]
        return copy(erneutLesen = true, erneutVersuche = versuche, erneutAb = jetzt + abstand)
    }

    /** Extrahiert; bei [LeserAusgelastet] mit wachsendem Abstand erneut, bis [ausgelastetGrenzeMs]. */
    private suspend fun extrahieren(k: Kandidat): Extrakt? {
        val ende = System.nanoTime() + ausgelastetGrenzeMs * 1_000_000
        var warten = 100L
        while (true) {
            try {
                return extraktion.extrahieren(k)
            } catch (e: LeserAusgelastet) {
                val rest = (ende - System.nanoTime()) / 1_000_000
                if (rest <= 0) {
                    log.info("Leser ausgelastet, {} kommt im nächsten Lauf dran", k.pfad)
                    return null
                }
                delay(minOf(warten, rest))
                warten = minOf(warten * 2, 5_000)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error("Extraktion von {} fehlgeschlagen, übersprungen", k.pfad, e)
                return null
            }
        }
    }

    /**
     * Neue Zeile aus [e]; Felder in `von_hand` und alles, was der Scan nicht kennt, kommen aus [alt].
     * [n]: ID-Stand eines neuen Buchs (ein bekanntes behält seinen) und bisherige Versuche für das Neulesen.
     */
    private fun uebernehmen(
        id: String,
        alt: BuchZeile?,
        k: Kandidat,
        e: Extrakt,
        fingerprint: String?,
        summe: Long,
        jetzt: Long,
        coverInfo: CoverInfo?,
        n: Neulesen,
    ): BuchZeile {
        val m = e.meta
        val hand = alt?.vonHand.orEmpty()
        fun <T> feld(name: String, neu: T, altWert: (BuchZeile) -> T): T = if (alt != null && name in hand) altWert(alt) else neu
        val ab = alt?.buch
        val buch = Buch(
            id = id,
            titel = feld(Feld.TITEL, m.titel ?: k.relPfad.substringAfterLast('/')) { it.buch.titel },
            untertitel = feld(Feld.UNTERTITEL, m.untertitel) { it.buch.untertitel },
            autoren = feld(Feld.AUTOREN, m.autoren) { it.buch.autoren },
            sprecher = feld(Feld.SPRECHER, m.sprecher) { it.buch.sprecher },
            reihen = feld(Feld.REIHEN, m.reihen) { it.buch.reihen },
            format = e.format,
            hinzugefuegt = ab?.hinzugefuegt ?: jetzt,
            geaendert = ab?.geaendert ?: jetzt,
            dauer = e.dauer,
            groesse = summe,
            beschreibung = feld(Feld.BESCHREIBUNG, m.beschreibung) { it.buch.beschreibung },
            isbn = feld(Feld.ISBN, m.isbn) { it.buch.isbn },
            genres = feld(Feld.GENRES, m.genres) { it.buch.genres },
            gruppe = k.wurzel.id.toString(),
            relPfad = k.relPfad,
            fehlt = false,
            ungueltig = e.ungueltig,
        )
        val zeile = BuchZeile(
            buch = buch,
            wurzelId = k.wurzel.id,
            istDatei = k.istDatei,
            dev = k.dev,
            ino = k.ino,
            fingerprint = fingerprint,
            beschreibungHtml = feld(Feld.BESCHREIBUNG, m.beschreibungHtml) { it.beschreibungHtml },
            asin = feld(Feld.ASIN, m.asin) { it.asin },
            sprache = feld(Feld.SPRACHE, m.sprache) { it.sprache },
            verlag = feld(Feld.VERLAG, m.verlag) { it.verlag },
            jahr = feld(Feld.JAHR, m.jahr) { it.jahr },
            tags = feld(Feld.TAGS, m.tags) { it.tags },
            // Ohne neues Cover bleibt das alte (auch bei einem gerade halb kopierten, ungültigen Buch).
            // Ein Cover von Hand bleibt immer, auch wenn [coverInfo] vor einer Änderung von Hand entstand.
            cover = feld(Feld.COVER, coverInfo?.datei ?: alt?.cover) { it.cover },
            coverHash = feld(Feld.COVER, coverInfo?.hash ?: alt?.coverHash) { it.coverHash },
            gescannt = jetzt,
            fehltSeit = null,
            vonHand = hand,
            absIdOffen = alt?.absIdOffen ?: n.offen,
            absIdGeprueft = alt?.absIdGeprueft ?: n.geprueft,
        ).mitNeulesen(e.erneut, n.bisherVersuche, jetzt, k)
        if (alt == null || inhalt(alt) == inhalt(zeile)) return zeile
        // Streng wachsend (Entscheid 20): `geaendert` ist der `stand` der Verwaltung, auch bei nachgehender Uhr.
        return zeile.copy(buch = zeile.buch.copy(geaendert = maxOf(jetzt, alt.buch.geaendert + 1)))
    }

    /**
     * Ruling 8: Gespeicherte Spuren bleiben (null), solange die Menge der Audiodateien (relpfad +
     * Grösse) gleich ist; sonst die neu gebildeten. Kapitel kommen neu, ausser die Spuren bleiben in
     * einer anderen Reihenfolge stehen als neu gebildet: Dann passen neue Kapitel-Offsets nicht, die
     * alten bleiben.
     */
    private fun spurenUndKapitel(alt: BuchZeile?, altDateien: List<DateiZeile>, k: Kandidat, e: Extrakt): Pair<List<SpurZeile>?, List<KapitelZeile>?> {
        val neueSpuren = e.hoerbuch?.spuren.orEmpty()
        val neueKapitel = e.hoerbuch?.kapitel.orEmpty()
        if (alt == null) return neueSpuren to neueKapitel
        val altAudio = altDateien.filter { it.art == "audio" }.mapTo(HashSet()) { it.relPfad to it.groesse }
        val neuAudio = k.dateien.filter { it.art == DateiArt.AUDIO }.mapTo(HashSet()) { it.relPfad to it.groesse }
        if (altAudio != neuAudio) return neueSpuren to neueKapitel
        val altSpuren = db.spuren(alt.buch.id)
        if (altSpuren.isEmpty()) return neueSpuren to neueKapitel
        val gleicheFolge = altSpuren.map { it.datei } == neueSpuren.map { it.datei }
        return null to (if (gleicheFolge) neueKapitel else null)
    }

    /**
     * Ob alle Dateien gleich sind: dieselben relpfade mit gleicher Grösse, mtime und ino. Bei einer
     * Einzeldatei ist der relpfad ihr Name; eine umbenannte Datei zählt darum ohne Namen als gleich.
     */
    private fun gleicheDateien(alt: List<DateiZeile>, k: Kandidat): Boolean {
        val neu = k.dateien
        if (alt.size != neu.size) return false
        fun gleich(a: DateiZeile, d: GefundeneDatei) = a.groesse == d.groesse && a.mtime == d.mtime && a.ino == d.ino
        if (k.istDatei && neu.size == 1) return gleich(alt.single(), neu.single())
        val nach = alt.associateBy { it.relPfad }
        return neu.all { d -> nach[d.relPfad]?.let { gleich(it, d) } ?: false }
    }

    private fun dateiZeile(d: GefundeneDatei, art: String) = DateiZeile(d.relPfad, d.dev, d.ino, d.groesse, d.mtime, art)

    /** `datei.art` nach Ruling 7; das E-Book neben dem primären ist `ebook_neben`. */
    private fun dbArt(d: GefundeneDatei, primaer: String?): String = when (d.art) {
        DateiArt.EBOOK -> if (primaer == null || d.relPfad == primaer) "ebook" else "ebook_neben"
        DateiArt.AUDIO -> "audio"
        DateiArt.BILD -> "bild"
        DateiArt.BEIGABE -> "beigabe"
        DateiArt.SONST -> "sonst"
    }

    /** Die Felder, deren Änderung `geaendert` setzt (Metadaten, nicht Pfad oder Scan-Zeit). */
    private fun inhalt(z: BuchZeile): List<Any?> = with(z.buch) {
        listOf(
            titel, untertitel, autoren, sprecher, reihen, format, dauer, beschreibung, isbn, genres, ungueltig,
            z.beschreibungHtml, z.asin, z.sprache, z.verlag, z.jahr, z.tags, z.coverHash,
        )
    }

    /** Ob der gespeicherte Pfad der Zeile noch existiert (ohne Links zu folgen). */
    private fun existiert(w: Wurzel, z: BuchZeile): Boolean =
        Files.exists(w.pfad.resolve(z.buch.relPfad), LinkOption.NOFOLLOW_LINKS)

    private fun wirktUnlesbar(w: Wurzel): Boolean =
        !Files.isDirectory(w.pfad) || !Files.isReadable(w.pfad)

    /** Offline nach Ruling 13: kein lesbarer Ordner, oder leer bei gespeicherten Büchern. */
    private fun wirktOffline(w: Wurzel, zeilen: List<BuchZeile>): Boolean {
        if (wirktUnlesbar(w)) return true
        if (zeilen.none { it.wurzelId == w.id }) return false
        return try {
            Files.newDirectoryStream(w.pfad).use { s -> !s.iterator().hasNext() }
        } catch (e: IOException) {
            true
        }
    }
}
