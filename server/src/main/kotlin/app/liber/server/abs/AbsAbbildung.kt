package app.liber.server.abs

import app.liber.server.bibliothek.Buch
import app.liber.server.bibliothek.Lesestand
import app.liber.server.bibliothek.Reihe
import app.liber.shared.BuchFormat

// Verlustfreie Abbildung der ABS-Antworten auf die eigenen Domänenobjekte.

private val REIHE_MIT_FOLGE = Regex("^(.+) #(\\S+)$")

/** Format wie bisher: E-Book-Endung, sonst Hörbuch bei Audiodateien, sonst «anderes». */
internal fun AbsMedia.format(): BuchFormat = when {
    ebookFormat != null -> BuchFormat.ausEndung(ebookFormat)
    numAudioFiles > 0 || numTracks > 0 -> BuchFormat.HOERBUCH
    else -> BuchFormat.ANDERES
}

internal fun AbsItem.zuBuch(): Buch {
    val m = media
    val meta = m.metadata
    return Buch(
        id = id,
        titel = meta.title,
        untertitel = null,
        autoren = meta.authorName?.takeIf { it.isNotBlank() }?.split(", ") ?: emptyList(),
        sprecher = emptyList(),
        reihen = meta.seriesName?.takeIf { it.isNotBlank() }?.split(", ")?.map { teil ->
            REIHE_MIT_FOLGE.matchEntire(teil)?.let { Reihe(it.groupValues[1], it.groupValues[2]) } ?: Reihe(teil, null)
        } ?: emptyList(),
        format = m.format(),
        hinzugefuegt = addedAt,
        geaendert = updatedAt,
        dauer = m.duration,
        groesse = m.ebookFile?.metadata?.size ?: m.size ?: size,
        beschreibung = meta.descriptionPlain ?: meta.description,
        isbn = meta.isbn,
        genres = meta.genres,
        gruppe = libraryId,
        relPfad = relPath,
        fehlt = isMissing,
        ungueltig = isInvalid,
    )
}

internal fun AbsFortschritt.zuLesestand(): Lesestand? {
    val buchId = libraryItemId ?: return null
    return Lesestand(
        buchId = buchId,
        anteil = anteil(),
        locator = ebookLocation,
        fertig = isFinished,
        fertigAm = finishedAt,
        sekunden = currentTime,
        aktualisiert = lastUpdate,
    )
}
