package app.liber.app.daten.sync

import app.liber.app.daten.ApiFehler
import app.liber.app.daten.lokal.LokalerStand
import app.liber.app.daten.lokal.StandDao
import app.liber.shared.LiberJson
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.SerializationException
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/** Wartezeit des Lesens beim Öffnen eines Buchs, bevor der lokale Stand gilt. */
internal const val LESEN_TIMEOUT_MS = 4_000L

/** Die zwei Server-Aufrufe, die der Speicher braucht ([app.liber.app.daten.ServerApi]). */
interface FortschrittServer {
    suspend fun fortschritt(id: String): Fortschritt?
    suspend fun fortschrittSetzen(id: String, f: FortschrittSetzen)
}

/** Lese- und Schreibweg für Fortschritt, den Reader und Player benutzen. */
interface FortschrittWeg {
    suspend fun lesen(buchId: String): Fortschritt?
    suspend fun schreiben(buchId: String, f: FortschrittSetzen, ausdruecklich: Boolean = false)

    /** Liegt für [buchId] ein Stand, der noch zum Server muss (wird nachgereicht)? */
    suspend fun offen(buchId: String): Boolean = false
}

/**
 * Fortschritt mit lokaler Kopie: online geht jede Speicherung direkt an den Server (auch rückwärts);
 * offline gesammelte Stände werden später nachgereicht und dabei mit dem Server verglichen
 * ([syncEntscheid]). Zeilen gehören einem Konto und werden nie an ein anderes gesendet.
 */
class FortschrittSpeicher(
    private val server: FortschrittServer,
    private val staende: StandDao,
    private val konto: suspend () -> String?,
    private val uhr: () -> Long,
    private val syncAnstossen: () -> Unit,
    /** Warnungen (z. B. kaputte Zeilen); die App leitet sie ins Log. */
    private val protokoll: (String) -> Unit = {},
    /** So lange darf das Lesen beim Server warten, bevor der lokale Stand gilt (Funkloch statt sofort offline). */
    private val lesenTimeoutMs: Long = LESEN_TIMEOUT_MS,
    /** Uhrversatz (Serveruhr minus Geräteuhr) für den Server des Kontos; unbekannt = 0. */
    private val versatzMs: suspend (konto: String) -> Long = { 0L },
) : FortschrittWeg {
    private val sperren = ConcurrentHashMap<String, Mutex>()

    private fun sperre(buchId: String): Mutex = sperren.computeIfAbsent(buchId) { Mutex() }

    override suspend fun schreiben(buchId: String, f: FortschrittSetzen, ausdruecklich: Boolean) {
        val k = konto() ?: return
        sperre(buchId).withLock {
            val alt = holen(k, buchId)
            val zeit = uhr()
            if (alt?.vergleichen != true) {
                // Lokal zuerst: hängt oder stirbt der PUT, liegt der neueste Stand schon offen da und wird
                // später (mit Vergleich) nachgereicht. Vergleichen bleibt, wie es war.
                staende.speichern(
                    zusammenfuehren(alt, k, buchId, f, ausdruecklich, zeit, offen = true).copy(vergleichen = false),
                )
                try {
                    server.fortschrittSetzen(buchId, f)
                    staende.speichern(
                        zusammenfuehren(alt, k, buchId, f, ausdruecklich, zeit, offen = false).copy(ausdruecklichSeit = null),
                    )
                } catch (e: CancellationException) {
                    // Abgebrochen: die vorab geschriebene Zeile bleibt offen und wird nachgereicht.
                    syncAnstossen()
                    throw e
                } catch (e: ApiFehler) {
                    // Server-Fehler: die Zeile bleibt offen (der Abgleich vergleicht und reicht nach), der Fehler geht weiter.
                    if (!netzOderAnmeldung(e)) {
                        syncAnstossen()
                        throw e
                    }
                    staende.speichern(zusammenfuehren(alt, k, buchId, f, ausdruecklich, zeit, offen = true))
                    syncAnstossen()
                }
            } else {
                staende.speichern(zusammenfuehren(alt, k, buchId, f, ausdruecklich, zeit, offen = true))
                try {
                    buchAbgleichen(k, buchId)
                } catch (e: ApiFehler) {
                    // Still: die Zeile bleibt offen, der Worker reicht sie nach.
                    if (netzOderAnmeldung(e)) syncAnstossen()
                }
            }
        }
    }

    override suspend fun offen(buchId: String): Boolean {
        val k = konto() ?: return false
        return holen(k, buchId)?.offen == true
    }

    /** Hängt der Server länger als [lesenTimeoutMs], gilt wie offline der lokale Stand (ohne Zeile: NichtErreichbar). */
    override suspend fun lesen(buchId: String): Fortschritt? {
        val k = konto() ?: return server.fortschritt(buchId)
        return sperre(buchId).withLock {
            try {
                try {
                    withTimeout(lesenTimeoutMs) { vomServerLesen(k, buchId) }
                } catch (e: TimeoutCancellationException) {
                    throw ApiFehler.NichtErreichbar
                }
            } catch (e: ApiFehler) {
                if (!netzOderAnmeldung(e)) throw e
                val zeile = holen(k, buchId) ?: throw e
                // Offline geöffnet: diese Sitzung vergleicht, damit sie nach dem Wiederverbinden
                // keinen inzwischen weiteren Server-Stand direkt überschreibt.
                if (!zeile.vergleichen) staende.speichern(zeile.copy(vergleichen = true))
                zeile.alsFortschritt()
            }
        }
    }

    private suspend fun vomServerLesen(k: String, buchId: String): Fortschritt? {
        if (holen(k, buchId)?.offen == true) {
            try {
                buchAbgleichen(k, buchId)
            } catch (e: ApiFehler.Server) {
                // Nachreichen scheitert am Server: Zeile bleibt offen, das Buch öffnet trotzdem.
            }
        }
        val s = server.fortschritt(buchId)
        // Neue Lesesitzung: ab jetzt wieder direkt schreiben.
        uebernehmen(k, buchId, s, vergleichen = false)
        // Noch offen (Nachreichen gescheitert): den Stand öffnen, der beim Nachreichen gewänne.
        // Sonst öffnete das Buch beim älteren Server-Stand und die nächste Speicherung
        // überschriebe den weiteren Offline-Stand.
        val offen = holen(k, buchId)?.takeIf { it.offen }
        return if (offen != null && syncEntscheid(offen, s, versatzMs(k)) == SyncEntscheid.Senden) offen.alsFortschritt() else s
    }

    /**
     * Server-Stand lokal ablegen (z. B. nach einem Download), damit das Buch offline startet.
     * Ohne Server-Stand entsteht eine Zeile «Anfang». Offene Zeilen bleiben unangetastet.
     */
    suspend fun merken(buchId: String, server: Fortschritt?) {
        val k = konto() ?: return
        sperre(buchId).withLock { uebernehmen(k, buchId, server, vergleichen = null) }
    }

    /** Alle offenen Stände des aktuellen Kontos nachreichen. Wirft [ApiFehler.NichtErreichbar] weiter. */
    suspend fun abgleichen() {
        val k = konto() ?: return
        val versucht = mutableSetOf<String>()
        // Neu offene Zeilen, die während des Laufs entstehen, gleich mitnehmen (spart den angehängten Lauf).
        while (true) {
            val neue = staende.offene(k).filter { it.buchId !in versucht }
            if (neue.isEmpty()) return
            for (zeile in neue) {
                versucht += zeile.buchId
                try {
                    sperre(zeile.buchId).withLock { buchAbgleichen(k, zeile.buchId) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ApiFehler.NichtErreichbar) {
                    throw e
                } catch (e: ApiFehler.AnmeldungAbgelaufen) {
                    return
                } catch (e: Exception) {
                    // Server-Fehler oder kaputte Zeile: dieses Buch bleibt offen, die anderen trotzdem nachreichen.
                }
            }
        }
    }

    /** Abgleich eines Buchs; Aufrufer hält die Sperre. */
    private suspend fun buchAbgleichen(k: String, buchId: String) {
        val zeile = holen(k, buchId) ?: return
        if (!zeile.offen) return
        val serverStand = server.fortschritt(buchId)
        when (val e = syncEntscheid(zeile, serverStand, versatzMs(k))) {
            // Nach dem Senden bleibt die Sitzung im Vergleich (vergleichen=true): ein späteres Zurückblättern
            // in derselben Sitzung wird bewusst verworfen, bis das Buch das nächste Mal geöffnet wird ([lesen]).
            SyncEntscheid.Senden -> {
                var f = zeile.setzen()
                if (f.vonVorn && weitergelesen(f)) {
                    // Offline «Von vorn» und danach weitergelesen: zuerst zurücksetzen (nur so geht
                    // isFinished:false an ABS), dann die Position – sonst bliebe ein fertiges Buch fertig
                    // oder die Position fiele auf 0. Gelungenes Rücksetzen sofort festhalten, damit ein
                    // Abbruch vor dem zweiten PUT es beim nächsten Versuch nicht wiederholt.
                    server.fortschrittSetzen(buchId, ruecksetzen(f))
                    f = f.copy(vonVorn = false)
                    staende.speichern(zeile.copy(fortschritt = json(f)))
                }
                server.fortschrittSetzen(buchId, f)
                staende.speichern(
                    zeile.copy(fortschritt = json(f.copy(vonVorn = false)), offen = false, ausdruecklichSeit = null),
                )
            }
            is SyncEntscheid.Verwerfen -> staende.speichern(
                zeile.copy(
                    fortschritt = json(alsSetzen(e.server)),
                    zeit = e.server.aktualisiert,
                    offen = false,
                    ausdruecklichSeit = null,
                ),
            )
        }
    }

    /** Zeile holen; eine unlesbare (kaputtes JSON) gilt als fehlend und wird beim nächsten Speichern ersetzt. */
    private suspend fun holen(k: String, buchId: String): LokalerStand? {
        val zeile = staende.holen(k, buchId) ?: return null
        return try {
            zeile.setzen()
            zeile
        } catch (e: SerializationException) {
            protokoll("Lokaler Stand für $buchId unlesbar, wird ignoriert: ${e.message}")
            null
        }
    }

    private fun weitergelesen(f: FortschrittSetzen) = f.anteil > 0.0 || (f.sekunden ?: 0.0) > 0.0 || f.locator != null

    private fun ruecksetzen(f: FortschrittSetzen) =
        FortschrittSetzen(0.0, null, sekunden = f.sekunden?.let { 0.0 }, dauer = f.dauer, vonVorn = true)

    /** [vergleichen] null = bestehenden Wert behalten. */
    private suspend fun uebernehmen(k: String, buchId: String, s: Fortschritt?, vergleichen: Boolean?) {
        val alt = holen(k, buchId)
        if (alt?.offen == true) return
        val f = if (s != null) alsSetzen(s) else FortschrittSetzen(0.0, null, sekunden = 0.0)
        staende.speichern(
            LokalerStand(
                konto = k,
                buchId = buchId,
                fortschritt = json(f),
                zeit = s?.aktualisiert ?: 0L,
                offen = false,
                vergleichen = vergleichen ?: (alt?.vergleichen ?: false),
                ausdruecklichSeit = null,
            ),
        )
    }

    private fun alsSetzen(s: Fortschritt) =
        FortschrittSetzen(s.anteil, s.locator, fertig = if (s.fertig) true else null, sekunden = s.sekunden)

    private fun json(f: FortschrittSetzen) = LiberJson.encodeToString(FortschrittSetzen.serializer(), f)

    private fun netzOderAnmeldung(e: ApiFehler) =
        e == ApiFehler.NichtErreichbar || e == ApiFehler.AnmeldungAbgelaufen
}
