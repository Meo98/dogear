package app.liber.server.backend

import app.liber.server.abs.AbsClient
import app.liber.server.abs.AbsFehler
import app.liber.server.abs.zuLesestand
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.Lesestand
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/**
 * Fortschritt der eigenen Bibliothek (E19, bis Etappe 3): über Audiobookshelf mit dem Token des Aufrufers
 * (`/api/me`, `/api/me/progress/{id}`, `/api/me/items-in-progress`), denn übernommene Buch-IDs sind in ABS
 * und Liber gleich. Kennt ABS ein Buch nicht (404 beim Setzen), steht sein Fortschritt lokal in
 * `fortschritt_lokal` (je ABS-Benutzer); hat ein Buch einmal einen lokalen Stand, bleibt es lokal.
 * Nur andere Fehler als 404 gehen weiter: Fällt ABS aus, wird nichts lokal geschrieben.
 */
class NativFortschritte(
    private val abs: AbsClient,
    private val db: BibliothekDb,
    private val uhr: () -> Long = System::currentTimeMillis,
) : Fortschritte {
    private val log = LoggerFactory.getLogger(NativFortschritte::class.java)

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private suspend fun lokal(a: Aufrufer, id: String): Lesestand? {
        val ich = a.ich()
        return io { db.lokalerFortschritt(ich.id, id) }
    }

    /** ABS-Stände und lokale zusammen; gibt es beide für ein Buch, gilt der neuere. */
    override suspend fun alle(a: Aufrufer): List<Lesestand> {
        val ich = a.ich()
        val vonAbs = abs.meFortschritt(a.token).mapNotNull { it.zuLesestand() }
        val lokal = io { db.lokaleFortschritte(ich.id) }
        return (vonAbs + lokal).groupBy { it.buchId }.map { (_, l) -> l.maxBy { it.aktualisiert } }
    }

    /**
     * «Weiterlesen»: was ABS in Arbeit meldet und die lokal angefangenen, nicht fertigen Bücher, zuletzt
     * geänderte zuerst; nur Bücher der eigenen Bibliothek.
     */
    override suspend fun weiter(a: Aufrufer): List<Buch> {
        val stand = alle(a).associateBy { it.buchId }
        val ausAbs = abs.inArbeitRoh(a.token).map { it.id }
        val ich = a.ich()
        val lokal = io { db.lokaleFortschritte(ich.id) }
            .filter { !it.fertig && (it.anteil > 0 || (it.sekunden ?: 0.0) > 0) }
            .map { it.buchId }
        val nachId = io { db.alle() }.associateBy { it.id }
        return (ausAbs + lokal).distinct()
            .sortedByDescending { stand[it]?.aktualisiert ?: 0 }
            .mapNotNull { nachId[it] }
    }

    override suspend fun von(a: Aufrufer, id: String): Fortschritt? =
        lokal(a, id)?.zuFortschritt() ?: abs.fortschritt(a.token, id)

    /** 401 geht weiter, andere ABS-Fehler heissen «kein Fortschritt» (wie unter `abs`). */
    override suspend fun anteilFuerDetail(a: Aufrufer, id: String): Double? {
        lokal(a, id)?.let { return it.anteil }
        return try {
            abs.fortschritt(a.token, id)?.anteil
        } catch (e: AbsFehler) {
            if (e.status == 401) throw e
            null
        }
    }

    override suspend fun setzen(a: Aufrufer, id: String, f: FortschrittSetzen) {
        val ich = a.ich()
        val alt = io { db.lokalerFortschritt(ich.id, id) }
        if (alt == null) {
            try {
                abs.fortschrittSetzen(a.token, id, f)
                return
            } catch (e: AbsFehler) {
                if (e.status != 404) throw e
            }
            // ABS kennt das Buch nicht: lokal, aber nur für Bücher der eigenen Bibliothek.
            if (io { db.zeile(id) } == null) throw NichtGefunden()
            log.warn("Buch {} ohne ABS-Gegenstück: Fortschritt von {} ab jetzt lokal", id, ich.id)
        }
        val jetzt = uhr()
        io { db.lokalAendern(ich.id, id) { aktuell -> lokalNeu(aktuell, id, f, jetzt) } }
    }

    private fun Lesestand.zuFortschritt() =
        Fortschritt(buchId = buchId, anteil = anteil, locator = locator, fertig = fertig, aktualisiert = aktualisiert, sekunden = sekunden)
}

/** Höchstens so viele Bytes (UTF-8) speichert der lokale Fortschritt als Locator; mehr ist 422. */
internal const val MAX_LOCATOR_BYTES = 4096

/** Höchstens so viele Sekunden (rund 115 Tage) als Hörposition. */
internal const val MAX_SEKUNDEN = 1e7

/**
 * Der neue lokale Stand nach [f], so wie ABS ihn bilden würde: «Von vorn» setzt alles auf null bzw. 0
 * zurück; ein Hörbuch-Stand ([FortschrittSetzen.sekunden]) ändert Position und Anteil (Sekunden/Dauer),
 * ein E-Book-Stand Anteil und Locator. Fertig wird nur gesetzt, nie durch ein normales Setzen gelöscht;
 * `fertig = true` setzt den Anteil auf 1. Sekunden höchstens [MAX_SEKUNDEN]; ein Locator über
 * [MAX_LOCATOR_BYTES] wirft [UngueltigeEingabe] (422).
 */
internal fun lokalNeu(alt: Lesestand?, id: String, f: FortschrittSetzen, jetzt: Long): Lesestand {
    if ((f.locator?.toByteArray(Charsets.UTF_8)?.size ?: 0) > MAX_LOCATOR_BYTES) {
        throw UngueltigeEingabe("Locator zu lang (höchstens $MAX_LOCATOR_BYTES Bytes)")
    }
    fun anteil(x: Double) = if (f.fertig == true) 1.0 else if (x.isFinite()) x.coerceIn(0.0, 1.0) else 0.0
    if (f.vonVorn) {
        val sekunden = if (f.sekunden != null || alt?.sekunden != null) 0.0 else null
        return Lesestand(id, 0.0, null, fertig = false, fertigAm = null, sekunden = sekunden, aktualisiert = jetzt)
    }
    val fertig = alt?.fertig == true || f.fertig == true
    val fertigAm = if (fertig) alt?.fertigAm ?: jetzt else null
    val sekunden = f.sekunden
    return if (sekunden != null) {
        val dauer = f.dauer
        val roh = if (dauer != null && dauer > 0) sekunden / dauer else f.anteil
        val pos = if (sekunden.isFinite()) sekunden.coerceIn(0.0, MAX_SEKUNDEN) else 0.0
        Lesestand(id, anteil(roh), alt?.locator, fertig, fertigAm, pos, jetzt)
    } else {
        Lesestand(id, anteil(f.anteil), f.locator, fertig, fertigAm, alt?.sekunden, jetzt)
    }
}
