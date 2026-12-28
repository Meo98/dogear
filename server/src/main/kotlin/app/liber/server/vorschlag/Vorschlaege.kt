package app.liber.server.vorschlag

import app.liber.server.anfrage.AnfrageDb
import app.liber.server.anfrage.normalisiert
import app.liber.server.backend.Bibliothek
import app.liber.server.backend.Fortschritte
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.zuKurz
import app.liber.server.quelle.ShelfmarkClient
import app.liber.server.quelle.ShelfmarkFehler
import app.liber.shared.Anfrage
import app.liber.shared.BuchKurz
import app.liber.shared.Fund
import app.liber.shared.GenreWahl
import app.liber.shared.VorschlagReihe
import app.liber.shared.Vorschlaege
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

const val QUELLEN_NICHT_ERREICHBAR = "Quellen gerade nicht erreichbar"
const val GENRES_WAEHLEN = "Wähle Genres, damit hier Vorschläge erscheinen"
const val KEINE_NEUEN = "Zu deinen Genres gibt es gerade keine neuen Vorschläge"
const val WIRD_BERECHNET = "Vorschläge werden berechnet"

/** So lange gilt der Cache als frisch; älter wird er sofort geliefert und im Hintergrund neu berechnet. */
private const val FRISCH_MS = 6L * 3600 * 1000

/** So lange gilt ein Ergebnis mit Hinweis (Quellen weg), bevor wieder gerechnet wird. */
private const val NEGATIV_MS = 3L * 60 * 1000
private const val VERSUCHE_BEI_GENREWECHSEL = 3
private const val MAX_GLEICHZEITIG = 2
private const val HOLEN = 30
private const val JE_GENRE = 12
private const val FUER_DICH = 15
private const val JE_REIHE = 2
private const val JE_AUTOR = 4
private const val MAX_GENRE_REIHEN = 4
private const val PROFIL_GENRES = 2

/** Kandidaten werden in Paketen dieser Grösse aufgelöst; danach wird geprüft, ob die Reihe voll ist. */
private const val PAKET = 4

/** Zählt Abfragen einer Berechnung; scheitern alle, sind die Quellen weg. */
private class Zaehler {
    val versuche = AtomicInteger()
    val fehler = AtomicInteger()
    val alleGescheitert get() = versuche.get() > 0 && fehler.get() == versuche.get()
}

/**
 * Vorschläge der Startseite: «Für dich» (nächste Bände gelesener Reihen, mehr von Lieblingsautoren) und
 * «Beliebt in <Genre>» für Lieblingsgenres und die stärksten Genres des Leseprofils. Ergebnisse halten
 * 6 h im [speicher]; Bibliothek und Anfragen werden bei jeder Auslieferung frisch herausgefiltert.
 * Ohne [speicher] (keine Datenbank) gibt es weder Cache noch Lieblingsgenres.
 * Ausfälle von Quellen kosten nur Zeilen, nie die ganze Antwort.
 */
class VorschlagDienst(
    private val shelfmark: ShelfmarkClient,
    private val quellen: List<VorschlagQuelle>,
    private val aufloeser: Aufloeser,
    private val bibliothek: Bibliothek,
    private val fortschritte: Fortschritte,
    private val speicher: VorschlagSpeicher?,
    private val anfragenDb: AnfrageDb?,
    private val sprache: String? = "ger",
    private val uhr: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val warteMs: Long = 3_000,
) {
    private val log = LoggerFactory.getLogger(VorschlagDienst::class.java)
    private val fuerDichSperre = Semaphore(MAX_GLEICHZEITIG)

    /** Laufende Berechnungen je Benutzer (höchstens eine; Single-Flight für kalten Cache, alten Cache und PUT). */
    private val laufend = ConcurrentHashMap<String, Deferred<Vorschlaege>>()

    /** Ohne Datenbank: Ergebnisse nur im Speicher, damit eine Hintergrund-Berechnung nicht verloren geht. */
    private val fluechtig = ConcurrentHashMap<String, Pair<Vorschlaege, Long>>()

    /** Ergebnisse mit Hinweis (Quellen weg), kurz gemerkt, damit Wiederholungen tote Quellen nicht belasten. */
    private val negativ = ConcurrentHashMap<String, Vorschlaege>()

    suspend fun fuer(benutzer: String, a: Aufrufer): Vorschlaege {
        val gemerkt = cacheLesen(benutzer)
        val kurzWeg = negativ[benutzer]?.takeIf { uhr() - it.erstellt < NEGATIV_MS }
        val v = when {
            gemerkt != null && uhr() - gemerkt.second < FRISCH_MS -> gemerkt.first
            gemerkt != null -> {
                if (kurzWeg == null) anstossen(benutzer, a)
                gemerkt.first
            }
            kurzWeg != null -> kurzWeg
            else -> {
                // Kalt: rechnet im Dienst-Scope (überlebt einen Verbindungsabbruch) und wartet nur kurz.
                val laeuft = anstossen(benutzer, a)
                withContext(Dispatchers.Default) { withTimeoutOrNull(warteMs) { laeuft.await() } }
                    ?: return Vorschlaege(emptyList(), uhr(), WIRD_BERECHNET)
            }
        }
        return ausliefern(benutzer, a, v)
    }

    /** Berechnung für [benutzer] im Hintergrund; läuft schon eine, ist es diese. */
    fun anstossen(benutzer: String, a: Aufrufer): Deferred<Vorschlaege> {
        val d = laufend.computeIfAbsent(benutzer) {
            scope.async(start = CoroutineStart.LAZY) {
                try {
                    berechnenUndMerken(benutzer, a)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("Vorschläge für {} nicht berechnet: {}", benutzer, e.message)
                    throw e
                }
            }.also { job -> job.invokeOnCompletion { laufend.remove(benutzer, job) } }
        }
        d.start()
        return d
    }

    /** Für Tests: wartet, bis alle Hintergrund-Berechnungen fertig sind (Fehler zählen als fertig). */
    internal suspend fun hintergrundAbwarten() = laufend.values.toList().joinAll()

    private suspend fun cacheLesen(benutzer: String): Pair<Vorschlaege, Long>? =
        if (speicher != null) io { speicher.cache(benutzer) } else fluechtig[benutzer]

    private suspend fun cacheSchreiben(benutzer: String, v: Vorschlaege) {
        if (speicher != null) io { speicher.cacheSetzen(benutzer, v) } else fluechtig[benutzer] = v to v.erstellt
    }

    /**
     * Die Bibliothek von [benutzer] hat sich geändert (Buch gelöscht): der Cache gilt als veraltet, die
     * nächste Abfrage liefert ihn noch und stösst die Neuberechnung an.
     */
    suspend fun veraltet(benutzer: String) {
        if (speicher != null) io { speicher.cacheVeraltet(benutzer) }
        else fluechtig.computeIfPresent(benutzer) { _, (v, _) -> v to 0L }
        negativ.remove(benutzer)
    }

    /** Genre-Katalog mit Auswahl und Leseprofil; null ohne Datenbank. */
    suspend fun genreWahl(benutzer: String, a: Aufrufer): List<GenreWahl>? {
        val s = speicher ?: return null
        val gewaehlt = io { s.genres(benutzer) }.toSet()
        val ausLesen = profilGenres(leseprofil(bibliothek.buecher(a), fortschritte.alle(a))).toSet()
        return GENRES.map { GenreWahl(it.schluessel, it.name, it.schluessel in gewaehlt, it.schluessel in ausLesen) }
    }

    /** Setzt die Lieblingsgenres (leert den Cache) und stösst die Neuberechnung an; false ohne Datenbank. */
    suspend fun genresSetzen(benutzer: String, a: Aufrufer, schluessel: List<String>): Boolean {
        val s = speicher ?: return false
        io { s.genresSetzen(benutzer, schluessel) }
        negativ.remove(benutzer)
        anstossen(benutzer, a)
        return true
    }

    /**
     * Berechnet und merkt: ohne Hinweis im Cache, mit Hinweis kurz als Negativ-Eintrag. Ändern sich die
     * Lieblingsgenres unterdessen (PUT während der Berechnung), wird mit den neuen nochmals gerechnet.
     */
    private suspend fun berechnenUndMerken(benutzer: String, a: Aufrufer): Vorschlaege {
        var v: Vorschlaege? = null
        repeat(VERSUCHE_BEI_GENREWECHSEL) {
            val vorher = speicher?.let { s -> io { s.genres(benutzer) } }
            val neu = berechnen(benutzer, a, vorher.orEmpty())
            v = neu
            if (speicher == null || io { speicher.genres(benutzer) } == vorher) {
                if (neu.hinweis == null) {
                    cacheSchreiben(benutzer, neu)
                    negativ.remove(benutzer)
                } else {
                    negativ[benutzer] = neu
                }
                return neu
            }
        }
        return v!!
    }

    private suspend fun berechnen(benutzer: String, a: Aufrufer, lieblinge: List<String>): Vorschlaege = coroutineScope {
        val alle = bibliothek.buecher(a)
        val profil = leseprofil(alle, fortschritte.alle(a))
        val buecher = alle.map { it.zuKurz(null) }
        val anfragen = anfragenDb?.let { db -> io { db.fuerBenutzer(benutzer) } }.orEmpty()
        val zaehler = Zaehler()
        val neu = { f: Fund -> !schonDa(f, buecher, anfragen) }

        val gewaehlt = lieblinge.mapNotNull { k -> GENRES.firstOrNull { it.schluessel == k } }
        val ausProfil = profilGenres(profil).filter { k -> gewaehlt.none { it.schluessel == k } }.take(PROFIL_GENRES)
            .mapNotNull { k -> GENRES.firstOrNull { it.schluessel == k } }
        val genres = (gewaehlt + ausProfil).take(MAX_GENRE_REIHEN)

        val fuerDich = async { fuerDich(profil, neu, zaehler) }
        val genreReihen = genres.map { g -> async { genreReihe(g, neu, zaehler) } }
        val reihen = listOfNotNull(fuerDich.await()) + genreReihen.awaitAll().filterNotNull()
        Vorschlaege(reihen, uhr(), if (zaehler.alleGescheitert) QUELLEN_NICHT_ERREICHBAR else null)
    }

    /** Katalog-Schlüssel der Profil-Genres, stärkste zuerst; Schreibweisen desselben Genres zählen zusammen. */
    private fun profilGenres(profil: Leseprofil): List<String> {
        val gewicht = linkedMapOf<String, Int>()
        for ((roh, w) in profil.genres) genreAus(roh)?.let { gewicht.merge(it.schluessel, w, Int::plus) }
        return gewicht.entries.sortedByDescending { it.value }.map { it.key }
    }

    private suspend fun fuerDich(profil: Leseprofil, neu: (Fund) -> Boolean, zaehler: Zaehler): VorschlagReihe? = coroutineScope {
        val brauchbar = { f: Fund -> kernTitel(f.titel).isNotEmpty() && neu(f) }
        val ausReihen = profil.reihen.map { r ->
            async {
                val hoechste = r.hoechsteNummer ?: return@async emptyList()
                fuerDichAbfrage(zaehler) { shelfmark.reihe(r.name) }.orEmpty()
                    .filter { f -> f.reihe == null || normalisiert(f.reihe!!) == normalisiert(r.name) }
                    .filter { f -> (f.reihenNummer ?: return@filter false) > hoechste }
                    .sortedBy { it.reihenNummer }
                    .filter(brauchbar).let(::ohneDubletten).take(JE_REIHE)
            }
        }
        val vonAutoren = profil.autoren.map { a ->
            async {
                fuerDichAbfrage(zaehler) { shelfmark.vonAutor(a) }.orEmpty().filter(brauchbar).let(::ohneDubletten).take(JE_AUTOR)
            }
        }
        val funde = ohneDubletten(ausReihen.awaitAll().flatten() + vonAutoren.awaitAll().flatten()).take(FUER_DICH)
        funde.takeIf { it.isNotEmpty() }?.let { VorschlagReihe("Für dich", null, it) }
    }

    /** Reihen- und Autorabfragen laufen parallel, aber höchstens [MAX_GLEICHZEITIG] gleichzeitig (Hardcover-Grenze). */
    private suspend fun fuerDichAbfrage(zaehler: Zaehler, block: suspend () -> List<Fund>): List<Fund>? =
        fuerDichSperre.withPermit { abfragen(zaehler, block) }

    /** Quellen der Reihe nach, bis [JE_GENRE] neue Funde da sind; null, wenn nichts zusammenkommt. */
    private suspend fun genreReihe(g: Genre, neu: (Fund) -> Boolean, zaehler: Zaehler): VorschlagReihe? {
        val funde = LinkedHashMap<String, Fund>()
        for (q in quellen) {
            if (funde.size >= JE_GENRE) break
            val kandidaten = abfragen(zaehler) { q.beliebtIn(g, sprache, HOLEN) } ?: continue
            if (!aufloesen(kandidaten, funde, neu)) zaehler.fehler.incrementAndGet()
        }
        return funde.values.toList().takeIf { it.isNotEmpty() }?.let { VorschlagReihe("Beliebt in ${g.name}", g.schluessel, it) }
    }

    /**
     * Löst [kandidaten] paketweise auf und sammelt neue Funde in [funde]. Fällt Shelfmark aus, bricht es ab.
     * false, wenn es Kandidaten gab, aber keine einzige Auflösung gelang (Shelfmark weg).
     */
    private suspend fun aufloesen(kandidaten: List<Kandidat>, funde: LinkedHashMap<String, Fund>, neu: (Fund) -> Boolean): Boolean {
        var erreicht = kandidaten.isEmpty()
        for (paket in kandidaten.chunked(PAKET)) {
            if (funde.size >= JE_GENRE) break
            val ergebnisse = coroutineScope {
                paket.map { k ->
                    async {
                        try {
                            Result.success(aufloeser.fund(k))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Ein kaputter Kandidat kostet nur ihn; ein Shelfmark-Ausfall bricht unten ab.
                            if (e !is ShelfmarkFehler) log.warn("Kandidat «{}» nicht auflösbar: {}", k.titel, e.toString())
                            Result.failure(e)
                        }
                    }
                }.awaitAll()
            }
            if (ergebnisse.any { it.isSuccess }) erreicht = true
            for (f in ergebnisse.mapNotNull { it.getOrNull() }) {
                if (funde.size >= JE_GENRE) break
                if (neu(f)) funde.putIfAbsent(dublettenSchluessel(f), f)
            }
            val ausfall = ergebnisse.firstNotNullOfOrNull { it.exceptionOrNull() as? ShelfmarkFehler }
            if (ausfall != null) {
                log.warn("Shelfmark beim Auflösen nicht erreichbar: {}", ausfall.message)
                break
            }
        }
        return erreicht
    }

    /** Eine Abfrage an eine Quelle; Ausfall wird gezählt und geloggt, nie geworfen. */
    private suspend fun <T> abfragen(zaehler: Zaehler, block: suspend () -> T): T? {
        zaehler.versuche.incrementAndGet()
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e !is QuellenFehler && e !is ShelfmarkFehler) log.error("Unerwarteter Fehler einer Vorschlagsquelle", e)
            else log.warn("Vorschlagsquelle nicht erreichbar: {}", e.message)
            zaehler.fehler.incrementAndGet()
            null
        }
    }

    /** Bibliothek und Anfragen frisch herausfiltern, über alle Reihen dedupen, leere Reihen weglassen. */
    private suspend fun ausliefern(benutzer: String, a: Aufrufer, v: Vorschlaege): Vorschlaege {
        // Nur Titel und Autor zählen beim Herausfiltern, der Anteil nicht: kein `fortschritte.alle` nötig.
        val buecher: List<BuchKurz> = bibliothek.buecher(a).map { it.zuKurz(null) }
        val anfragen: List<Anfrage> = anfragenDb?.let { db -> io { db.fuerBenutzer(benutzer) } }.orEmpty()
        val gesehen = HashSet<String>()
        val reihen = v.reihen.map { r ->
            r.copy(funde = r.funde.filter { f -> !schonDa(f, buecher, anfragen) && gesehen.add(dublettenSchluessel(f)) })
        }.filter { it.funde.isNotEmpty() }
        // Leer trotz gewählter Genres: nicht zum Wählen auffordern, die Quellen haben gerade nichts Neues.
        val hinweis = v.hinweis ?: if (reihen.isNotEmpty()) {
            null
        } else if (speicher != null && io { speicher.genres(benutzer) }.isNotEmpty()) {
            KEINE_NEUEN
        } else {
            GENRES_WAEHLEN
        }
        return v.copy(reihen = reihen, hinweis = hinweis)
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
}
