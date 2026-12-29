package app.liber.server.abs

import app.liber.server.Durchreiche
import app.liber.server.Einstellungen
import app.liber.server.anfrage.normalisiert
import app.liber.server.backend.AnmeldungAbgelehnt
import app.liber.server.backend.Bibliothek
import app.liber.server.backend.Fortschritte
import app.liber.server.backend.Herkunft
import app.liber.server.backend.Konten
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.Ich
import app.liber.server.bibliothek.Lesestand
import app.liber.server.bibliothek.anzeigeTitel
import app.liber.server.bibliothek.autorText
import app.liber.server.bibliothek.reiheText
import app.liber.server.durchreichen
import app.liber.server.lesen.PfadVerboten
import app.liber.shared.AnmeldeAntwort
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import app.liber.shared.HoerbuchInhalt
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.response.header
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.ConcurrentHashMap

// Umsetzung von Backend über Audiobookshelf: genau die ABS-Aufrufe der Routen bis 0.8.0.

/** ABS-Benutzer je Token, kurz gecacht (ein `/api/me` statt eines pro Aufruf). */
internal class IchCache(private val abs: AbsClient, private val dauerMs: Long = 5 * 60_000) {
    private val eintraege = ConcurrentHashMap<String, Pair<AbsIch, Long>>()

    suspend fun von(token: String): AbsIch {
        val jetzt = System.currentTimeMillis()
        eintraege[token]?.let { (ich, bis) -> if (bis > jetzt) return ich }
        val ich = abs.ich(token)
        if (eintraege.size > 1000) eintraege.entries.removeIf { it.value.second <= jetzt }
        eintraege[token] = ich to (jetzt + dauerMs)
        return ich
    }
}

/** Dateipfad des Buchs aus ABS; muss real unter `medienDir` liegen (Comics und Web-Publikationen). */
internal suspend fun buchPfad(abs: AbsClient, einst: Einstellungen, token: String, id: String): Path {
    val roh = Paths.get(abs.dateipfad(token, id))
    return withContext(Dispatchers.IO) {
        try {
            val real = roh.toRealPath()
            if (!real.startsWith(einst.medienDir.toRealPath())) throw PfadVerboten()
            real
        } catch (e: NoSuchFileException) {
            throw AbsFehler(404, "Datei fehlt: $roh")
        }
    }
}

class AbsKonten(private val abs: AbsClient) : Konten {
    private val cache = IchCache(abs)

    /** [herkunft] zählt nicht: ABS bremst und benennt Geräte selbst. */
    override suspend fun anmelden(benutzer: String, passwort: String, herkunft: Herkunft): AnmeldeAntwort =
        try {
            abs.anmelden(benutzer, passwort)
        } catch (e: AbsFehler) {
            // 401 beim Login heisst falsche Zugangsdaten, nicht «Anmeldung abgelaufen».
            if (e.status != 401) throw e
            throw AnmeldungAbgelehnt()
        }

    override suspend fun ich(token: String): Ich = cache.von(token).let { Ich(it.id, it.benutzer) }
}

class AbsBibliothek(private val abs: AbsClient, private val einst: Einstellungen) : Bibliothek {

    override suspend fun buecher(a: Aufrufer): List<Buch> = abs.itemsRoh(a.token).map { it.zuBuch() }

    override suspend fun buch(a: Aufrufer, id: String): Buch = abs.itemRoh(a.token, id).zuBuch()

    override suspend fun suchen(a: Aufrufer, q: String): List<Buch> {
        // Jedes Wort muss vorkommen, Reihenfolge egal («kafka process» findet «Der Process»).
        val woerter = normalisiert(q).split(' ').filter { it.isNotEmpty() }
        if (woerter.isEmpty()) return emptyList()
        return buecher(a).filter { b ->
            val text = normalisiert(listOfNotNull(anzeigeTitel(b.titel), b.autorText(), b.reiheText()).joinToString(" "))
            woerter.all { text.contains(it) }
        }
    }

    override suspend fun hoerbuch(a: Aufrufer, id: String): HoerbuchInhalt = abs.hoerbuch(a.token, id)

    override suspend fun dateipfad(a: Aufrufer, id: String): Path = buchPfad(abs, einst, a.token, id)

    override suspend fun coverAusliefern(a: Aufrufer, id: String, call: ApplicationCall) {
        abs.cover(a.token, id) { antwort ->
            call.response.header(HttpHeaders.CacheControl, "max-age=86400")
            call.durchreichen(antwort, Durchreiche.BILD)
        }
    }

    override suspend fun dateiAusliefern(a: Aufrufer, id: String, call: ApplicationCall) {
        abs.ebook(a.token, id, call.request.header(HttpHeaders.Range)) { antwort ->
            call.durchreichen(antwort, Durchreiche.BUCH)
        }
    }

    override suspend fun spurAusliefern(a: Aufrufer, id: String, index: Int, call: ApplicationCall) {
        abs.spur(a.token, id, index, call.request.header(HttpHeaders.Range)) { antwort ->
            call.durchreichen(antwort, Durchreiche.AUDIO)
        }
    }

    /** Hart, mit Dateien; false = ABS verweigert es diesem Konto (403). */
    override suspend fun loeschen(a: Aufrufer, id: String): Boolean =
        try {
            abs.loeschen(a.token, id)
            true
        } catch (e: AbsFehler) {
            if (e.status != 403) throw e
            false
        }

    override suspend fun scanAnstossen(a: Aufrufer) = abs.scan(a.token)
}

class AbsFortschritte(private val abs: AbsClient) : Fortschritte {

    /** Nur mit dem eigenen Token: ABS liefert genau den Fortschritt dieses Benutzers. */
    override suspend fun alle(a: Aufrufer): List<Lesestand> = abs.meFortschritt(a.token).mapNotNull { it.zuLesestand() }

    override suspend fun weiter(a: Aufrufer): List<Buch> = abs.inArbeitRoh(a.token).map { it.zuBuch() }

    override suspend fun von(a: Aufrufer, id: String): Fortschritt? = abs.fortschritt(a.token, id)

    /** 401 geht weiter, andere Fehler heissen «kein Fortschritt». */
    override suspend fun anteilFuerDetail(a: Aufrufer, id: String): Double? =
        try {
            abs.fortschritt(a.token, id)?.anteil
        } catch (e: AbsFehler) {
            if (e.status == 401) throw e
            null
        }

    override suspend fun setzen(a: Aufrufer, id: String, f: FortschrittSetzen) = abs.fortschrittSetzen(a.token, id, f)
}
