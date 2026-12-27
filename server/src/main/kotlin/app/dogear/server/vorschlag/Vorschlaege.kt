package app.dogear.server.vorschlag

import app.dogear.server.abs.AbsClient
import app.dogear.server.abs.zuKurz
import app.dogear.server.anfrage.AnfrageDb
import app.dogear.server.anfrage.normalisiert
import app.dogear.server.quelle.ShelfmarkClient
import app.dogear.server.quelle.ShelfmarkFehler
import app.dogear.shared.Anfrage
import app.dogear.shared.BuchKurz
import app.dogear.shared.Fund
import app.dogear.shared.GenreWahl
import app.dogear.shared.VorschlagReihe
import app.dogear.shared.Vorschlaege
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

const val QUELLEN_NICHT_ERREICHBAR = "Quellen gerade nicht erreichbar"
const val GENRES_WAEHLEN = "Wähle Genres, damit hier Vorschläge erscheinen"

/** So lange gilt der Cache als frisch; älter wird er sofort geliefert und im Hintergrund neu berechnet. */
private const val FRISCH_MS = 6L * 3600 * 1000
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
    private val abs: AbsClient,
    private val speicher: VorschlagSpeicher?,
    private val anfragenDb: AnfrageDb?,
    private val sprache: String? = "ger",
    private val uhr: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val log = LoggerFactory.getLogger(VorschlagDienst::class.java)

    /** Laufende Hintergrund-Berechnungen je Benutzer (höchstens eine). */
    private val laufend = ConcurrentHashMap<String, Job>()

    suspend fun fuer(benutzer: String, token: String): Vorschlaege {
        val gemerkt = speicher?.let { s -> io { s.cache(benutzer) } }
        val v = when {
            gemerkt == null -> berechnenUndMerken(benutzer, token)
            uhr() - gemerkt.second < FRISCH_MS -> gemerkt.first
            else -> {
                anstossen(benutzer, token)
                gemerkt.first
            }
        }
        return ausliefern(benutzer, token, v)
    }

    /** Neu berechnen im Hintergrund, ausser für [benutzer] läuft schon eine Berechnung. */
    fun anstossen(benutzer: String, token: String) {
        laufend.computeIfAbsent(benutzer) {
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    berechnenUndMerken(benutzer, token)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("Vorschläge für {} nicht berechnet: {}", benutzer, e.message)
                }
            }.also { job -> job.invokeOnCompletion { laufend.remove(benutzer, job) } }
        }.start()
    }

    /** Für Tests: wartet, bis alle Hintergrund-Berechnungen fertig sind. */
    internal suspend fun hintergrundAbwarten() = laufend.values.toList().joinAll()

    /** Genre-Katalog mit Auswahl und Leseprofil; null ohne Datenbank. */
    suspend fun genreWahl(benutzer: String, token: String): List<GenreWahl>? {
        val s = speicher ?: return null
        val gewaehlt = io { s.genres(benutzer) }.toSet()
        val ausLesen = profilGenres(leseprofil(abs.itemsRoh(token), abs.meFortschritt(token))).toSet()
        return GENRES.map { GenreWahl(it.schluessel, it.name, it.schluessel in gewaehlt, it.schluessel in ausLesen) }
    }

    /** Setzt die Lieblingsgenres (leert den Cache) und stösst die Neuberechnung an; false ohne Datenbank. */
    suspend fun genresSetzen(benutzer: String, token: String, schluessel: List<String>): Boolean {
        val s = speicher ?: return false
        io { s.genresSetzen(benutzer, schluessel) }
        anstossen(benutzer, token)
        return true
    }

    private suspend fun berechnenUndMerken(benutzer: String, token: String): Vorschlaege {
        val genresVorher = speicher?.let { s -> io { s.genres(benutzer) } }
        val v = berechnen(benutzer, token, genresVorher.orEmpty())
        // Nur cachen, wenn die Quellen da waren und die Genres sich unterdessen nicht geändert haben.
        if (v.hinweis == null && speicher != null && io { speicher.genres(benutzer) } == genresVorher) {
            io { speicher.cacheSetzen(benutzer, v) }
        }
        return v
    }

    private suspend fun berechnen(benutzer: String, token: String, lieblinge: List<String>): Vorschlaege = coroutineScope {
        val items = abs.itemsRoh(token)
        val profil = leseprofil(items, abs.meFortschritt(token))
        val buecher = items.map { it.zuKurz(null) }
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

    private suspend fun fuerDich(profil: Leseprofil, neu: (Fund) -> Boolean, zaehler: Zaehler): VorschlagReihe? {
        val ausReihen = profil.reihen.flatMap { r ->
            val hoechste = r.hoechsteNummer ?: return@flatMap emptyList()
            abfragen(zaehler) { shelfmark.reihe(r.name) }.orEmpty()
                .filter { f -> f.reihe == null || normalisiert(f.reihe!!) == normalisiert(r.name) }
                .filter { f -> (f.reihenNummer ?: return@filter false) > hoechste }
                .sortedBy { it.reihenNummer }
                .filter(neu).let(::ohneDubletten).take(JE_REIHE)
        }
        val vonAutoren = profil.autoren.flatMap { a ->
            abfragen(zaehler) { shelfmark.vonAutor(a) }.orEmpty().filter(neu).let(::ohneDubletten).take(JE_AUTOR)
        }
        val funde = ohneDubletten(ausReihen + vonAutoren).take(FUER_DICH)
        return funde.takeIf { it.isNotEmpty() }?.let { VorschlagReihe("Für dich", null, it) }
    }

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
                        } catch (e: ShelfmarkFehler) {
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
            if (ergebnisse.any { it.isFailure }) {
                log.warn("Shelfmark beim Auflösen nicht erreichbar: {}", ergebnisse.first { it.isFailure }.exceptionOrNull()?.message)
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
    private suspend fun ausliefern(benutzer: String, token: String, v: Vorschlaege): Vorschlaege {
        val buecher: List<BuchKurz> = abs.buecher(token)
        val anfragen: List<Anfrage> = anfragenDb?.let { db -> io { db.fuerBenutzer(benutzer) } }.orEmpty()
        val gesehen = HashSet<String>()
        val reihen = v.reihen.map { r ->
            r.copy(funde = r.funde.filter { f -> !schonDa(f, buecher, anfragen) && gesehen.add(dublettenSchluessel(f)) })
        }.filter { it.funde.isNotEmpty() }
        val hinweis = v.hinweis ?: if (reihen.isEmpty()) GENRES_WAEHLEN else null
        return v.copy(reihen = reihen, hinweis = hinweis)
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
}
