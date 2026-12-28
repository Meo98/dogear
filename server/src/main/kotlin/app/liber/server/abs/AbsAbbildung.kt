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

/**
 * Autoren aus `authorName`: ABS verbindet die Namen mit «, » (`Book.authorName`). Ein Teil ohne Leerzeichen
 * gilt wie in ABS (`parseNameString.checkIsALastName`) als Nachname; dann gehört der nächste Teil als
 * Vorname dazu, und «Nachname, Vorname» bleibt ein Name, unverändert.
 */
internal fun autorenAus(authorName: String?): List<String> {
    if (authorName.isNullOrBlank()) return emptyList()
    val teile = authorName.split(", ")
    val namen = ArrayList<String>(teile.size)
    var i = 0
    while (i < teile.size) {
        val teil = teile[i]
        if (!teil.trim().contains(' ') && i + 1 < teile.size) {
            namen += "$teil, ${teile[i + 1]}"
            i += 2
        } else {
            namen += teil
            i++
        }
    }
    return namen
}

internal fun AbsItem.zuBuch(): Buch {
    val m = media
    val meta = m.metadata
    return Buch(
        id = id,
        titel = meta.title,
        untertitel = null,
        autoren = meta.authors.map { it.name }.filter { it.isNotBlank() }.ifEmpty { autorenAus(meta.authorName) },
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
