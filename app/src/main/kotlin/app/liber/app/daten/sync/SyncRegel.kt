package app.liber.app.daten.sync

import app.liber.app.daten.lokal.LokalerStand
import app.liber.shared.LiberJson
import app.liber.shared.Fortschritt
import app.liber.shared.FortschrittSetzen

/** Hörbuch: so viele Sekunden muss der lokale Stand voraus sein, um als «weiter» zu gelten. */
private const val SEKUNDEN_SCHWELLE = 1.0

/** E-Book/Comic: so viel Anteil muss der lokale Stand voraus sein. */
private const val ANTEIL_SCHWELLE = 0.0001

/**
 * Ist der lokale Stand weiter als der Server-Stand? Fertig schlägt alles; Hörbücher vergleichen
 * Sekunden (Server ohne Sekunden = 0), sonst zählt der Anteil.
 */
fun istWeiter(lokal: FortschrittSetzen, server: Fortschritt): Boolean {
    val lokalFertig = lokal.fertig == true
    if (lokalFertig && !server.fertig) return true
    if (server.fertig && !lokalFertig) return false
    val sekunden = lokal.sekunden
    if (sekunden != null) return sekunden > (server.sekunden ?: 0.0) + SEKUNDEN_SCHWELLE
    return lokal.anteil > server.anteil + ANTEIL_SCHWELLE
}

sealed interface SyncEntscheid {
    data object Senden : SyncEntscheid

    /** Lokaler Stand verliert; [server] wird lokal übernommen. */
    data class Verwerfen(val server: Fortschritt) : SyncEntscheid
}

/**
 * Entscheid für einen offline gesammelten Stand: senden, wenn der Server keinen Stand hat,
 * wenn der lokale weiter ist oder wenn eine ausdrückliche Aktion jünger ist als der Server-Stand.
 * [versatzMs] (Serveruhr minus Geräteuhr, [app.liber.app.daten.Uhrversatz]) rechnet die Gerätezeit der
 * Aktion auf Serverzeit um; unbekannt = 0. Der Vergleich «wer ist weiter» ist uhrfrei.
 */
fun syncEntscheid(lokal: LokalerStand, server: Fortschritt?, versatzMs: Long = 0): SyncEntscheid {
    if (server == null) return SyncEntscheid.Senden
    val seit = lokal.ausdruecklichSeit
    if (seit != null && seit + versatzMs > server.aktualisiert) return SyncEntscheid.Senden
    return if (istWeiter(lokal.setzen(), server)) SyncEntscheid.Senden else SyncEntscheid.Verwerfen(server)
}

/**
 * Neue Speicherung in die bestehende Zeile einarbeiten. Solange [alt] offen ist, bleibt eine
 * ausdrückliche Aktion (Zeit und «von vorn») erhalten: Weiterlesen nach «Von vorn» hebt sie nicht auf.
 * Mit [offen] = true setzt das Ergebnis vergleichen = true (Offline-Phase). Ausnahme ist die Zeile, die
 * [FortschrittSpeicher.schreiben] vor dem direkten PUT ablegt: sie ist offen, behält aber vergleichen = false.
 * Der Abgleich ([syncEntscheid]) vergleicht jede offene Zeile mit dem Server, unabhängig von vergleichen.
 */
fun zusammenfuehren(
    alt: LokalerStand?,
    konto: String,
    buchId: String,
    neu: FortschrittSetzen,
    ausdruecklich: Boolean,
    zeit: Long,
    offen: Boolean,
): LokalerStand {
    val altOffen = alt?.offen == true
    val vonVorn = neu.vonVorn || (altOffen && alt!!.setzen().vonVorn)
    val seit = when {
        ausdruecklich -> zeit
        altOffen -> alt!!.ausdruecklichSeit
        else -> null
    }
    return LokalerStand(
        konto = konto,
        buchId = buchId,
        fortschritt = LiberJson.encodeToString(FortschrittSetzen.serializer(), neu.copy(vonVorn = vonVorn)),
        zeit = zeit,
        offen = offen,
        vergleichen = offen || alt?.vergleichen == true,
        ausdruecklichSeit = seit,
    )
}

/** Gespeicherten Stand als [FortschrittSetzen] lesen. */
fun LokalerStand.setzen(): FortschrittSetzen = LiberJson.decodeFromString(FortschrittSetzen.serializer(), fortschritt)

/** Gespeicherten Stand als [Fortschritt] (für Offline-Lesen). */
fun LokalerStand.alsFortschritt(): Fortschritt {
    val f = setzen()
    return Fortschritt(buchId, f.anteil, f.locator, f.fertig ?: false, aktualisiert = zeit, sekunden = f.sekunden)
}
