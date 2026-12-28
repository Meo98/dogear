package app.liber.server.abs

import app.liber.server.bibliothek.anzeigeTitel
import app.liber.shared.BuchFormat
import app.liber.shared.BuchKurz

/**
 * Die Kurzform direkt aus dem ABS-Item, wörtlich wie in 0.8.0 (`AbsClient.kt`). Im Server gibt es sie nicht
 * mehr (dort `zuBuch().zuKurz(…)`); hier bleibt sie als Vergleich, dass die Abbildung nichts verändert.
 */
internal fun AbsItem.zuKurz(fortschritt: Double?): BuchKurz {
    val m = media
    val format = when {
        m.ebookFormat != null -> BuchFormat.ausEndung(m.ebookFormat)
        m.numAudioFiles > 0 || m.numTracks > 0 -> BuchFormat.HOERBUCH
        else -> BuchFormat.ANDERES
    }
    return BuchKurz(
        id = id,
        titel = anzeigeTitel(m.metadata.title),
        autor = m.metadata.authorName?.takeIf { it.isNotBlank() },
        reihe = m.metadata.seriesName?.takeIf { it.isNotBlank() },
        format = format,
        hinzugefuegt = addedAt,
        fortschritt = fortschritt,
        dauerSekunden = m.duration?.takeIf { it > 0 && format == BuchFormat.HOERBUCH },
    )
}
