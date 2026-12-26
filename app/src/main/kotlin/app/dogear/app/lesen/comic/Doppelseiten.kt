package app.dogear.app.lesen.comic

/** Querformat: Seite 0 (Titel) allein, dann Paare [1,2],[3,4], … ; eine übrige letzte Seite steht allein. */
fun doppelseiten(anzahl: Int): List<List<Int>> {
    if (anzahl <= 0) return emptyList()
    val rest = (1 until anzahl).chunked(2)
    return listOf(listOf(0)) + rest
}

/** Leseposition eines Comics, wie sie in ABS `ebookLocation` steht. */
fun comicLocator(seite: Int): String = """{"typ":"comic","seite":$seite}"""

/** Anteil 0..1; die erste Seite zählt schon als gelesen. */
fun comicAnteil(seite: Int, anzahl: Int): Double = (seite + 1).toDouble() / anzahl

/** Index der Gruppe, die [seite] enthält; unbekannt → 0. */
fun gruppeVonSeite(gruppen: List<List<Int>>, seite: Int): Int =
    gruppen.indexOfFirst { seite in it }.coerceAtLeast(0)

/** Zu speichernde Seite, wenn [gruppe] sichtbar ist: liegt die bisherige Seite darin, bleibt sie (Drehen verschiebt nichts). */
fun neueSeite(gruppen: List<List<Int>>, gruppe: Int, bisher: Int): Int =
    if (bisher in gruppen[gruppe]) bisher else gruppen[gruppe].last()
