package app.dogear.server.quelle

import app.dogear.server.anfrage.normalisiert
import app.dogear.server.vorschlag.kernTitel
import java.util.Collections

/** Es gibt Angebote, aber keines gehört sicher zum gesuchten Buch: nicht automatisch anfordern. */
class KeinPassendesAngebot : Exception("Keine passende Version gefunden")

/**
 * Wörter, die allein keinen Titel ausmachen (Artikel, Pronomen, Präpositionen; de/en/fr).
 * Ein Kerntitel mit weniger als zwei anderen Wörtern verlangt den Autor-Nachnamen im Release.
 */
private val ALLERWELTSWOERTER = setOf(
    "der", "die", "das", "des", "dem", "den", "ein", "eine", "einer", "eines", "einem", "einen",
    "jede", "jeder", "jedes", "jedem", "jeden", "und", "oder", "von", "vom", "zu", "zum", "zur",
    "im", "in", "an", "am", "auf", "aus", "mit", "für", "über", "unter", "wie", "was", "wer",
    "ich", "du", "er", "sie", "es", "wir", "ihr", "mein", "dein", "sein", "kein", "keine", "nicht",
    "the", "a", "of", "and", "or", "to", "on", "for", "with", "my", "your", "i", "you",
    "le", "la", "les", "l", "un", "une", "de", "du", "d", "et", "à", "au", "aux",
)

/** Szene-Schreibweise «Autor.Titel_2022» → Leerzeichen, damit « - » als Trenner erkennbar wird. */
private val SZENE_TRENNER = Regex("[._]+")

/** Trenner zwischen Autor und Titel im Release-Titel. */
private val ABSCHNITT = Regex("\\s+[-–]\\s+")

private fun woerter(text: String): List<String> = normalisiert(text).split(' ').filter { it.isNotEmpty() }

/**
 * Gehört ein Release zum Buch? Der Kerntitel ([kernTitel]) muss im Release-Titel als zusammenhängende
 * Wortfolge stehen. Bei bekannten [autoren] muss ein Nachname passen, wenn das Release einen Autor
 * erkennen lässt ([releaseAutor] = Shelfmark-`extra.author`, sonst der Teil vor « - » vor dem Titel).
 * Ohne erkennbaren Autor genügt ein Kerntitel mit mindestens zwei tragenden Wörtern; sonst muss ein
 * Nachname irgendwo im Release-Titel stehen («Jede Frau» allein passt auch auf fremde Bücher).
 */
fun passtZumBuch(releaseTitel: String, releaseAutor: String?, buchTitel: String, autoren: List<String>): Boolean {
    val kern = woerter(kernTitel(buchTitel))
    if (kern.isEmpty()) return false
    val abschnitte = releaseTitel.replace(SZENE_TRENNER, " ").split(ABSCHNITT).map(::woerter)
    val titelAbschnitt = abschnitte.indexOfFirst { Collections.indexOfSubList(it, kern) >= 0 }
    if (titelAbschnitt < 0) return false
    val nachnamen = autoren.mapNotNull { woerter(it).lastOrNull() }.toSet()
    if (nachnamen.isEmpty()) return true
    if (!releaseAutor.isNullOrBlank()) return woerter(releaseAutor).any { it in nachnamen }
    val davor = abschnitte.take(titelAbschnitt).flatten()
    if (davor.isNotEmpty()) return davor.any { it in nachnamen }
    val tragend = kern.count { it !in ALLERWELTSWOERTER }
    return tragend >= 2 || abschnitte.flatten().any { it in nachnamen }
}
