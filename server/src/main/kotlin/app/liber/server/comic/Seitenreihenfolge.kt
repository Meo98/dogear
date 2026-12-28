package app.liber.server.comic

private val BILD_ENDUNGEN = setOf("jpg", "jpeg", "png", "webp", "gif")

/** Filtert Bilder heraus (ohne `__MACOSX/` und versteckte Dateien) und sortiert natürlich. */
fun seitenSortieren(namen: List<String>): List<String> =
    namen.filter { istSeite(it) }.sortedWith(NATUERLICHE_REIHENFOLGE)

private fun istSeite(name: String): Boolean {
    val teile = name.replace('\\', '/').split('/')
    if (teile.any { it == "__MACOSX" }) return false
    val datei = teile.last()
    if (datei.isEmpty() || datei.startsWith(".")) return false
    return datei.substringAfterLast('.', "").lowercase() in BILD_ENDUNGEN
}

/** Vergleicht Zifferngruppen als Zahlen (`_2` vor `_10`), Rest ohne Gross/Klein. Auch für Spuren (bibliothek). */
internal val NATUERLICHE_REIHENFOLGE = Comparator<String> { a, b ->
    val x = zerlegen(a)
    val y = zerlegen(b)
    for (i in 0 until minOf(x.size, y.size)) {
        val c = vergleiche(x[i], y[i])
        if (c != 0) return@Comparator c
    }
    x.size.compareTo(y.size).takeIf { it != 0 } ?: a.compareTo(b)
}

private fun zerlegen(s: String): List<String> =
    Regex("\\d+|\\D+").findAll(s.lowercase()).map { it.value }.toList()

private fun vergleiche(a: String, b: String): Int {
    val zahlA = a[0].isDigit()
    val zahlB = b[0].isDigit()
    if (zahlA && zahlB) {
        val na = a.trimStart('0')
        val nb = b.trimStart('0')
        // Längere Ziffernfolge ohne führende Nullen ist grösser; sonst lexikografisch.
        return na.length.compareTo(nb.length).takeIf { it != 0 } ?: na.compareTo(nb)
    }
    return a.compareTo(b)
}
