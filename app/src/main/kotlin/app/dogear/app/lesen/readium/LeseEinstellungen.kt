package app.dogear.app.lesen.readium

import android.content.Context
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.preferences.Theme
import org.readium.r2.shared.ExperimentalReadiumApi

/** Lesethema des EPUB-Lesers. */
enum class LeseThema(val titel: String, val readium: Theme) {
    HELL("Hell", Theme.LIGHT),
    SEPIA("Sepia", Theme.SEPIA),
    DUNKEL("Dunkel", Theme.DARK),
}

/** Einstellungen des EPUB-Lesers; [schriftgroesse] ist ein Faktor (1.0 = Vorgabe des Buchs). */
data class LeseEinstellungen(
    val schriftgroesse: Double = 1.0,
    val thema: LeseThema = LeseThema.HELL,
) {
    fun groesser() = copy(schriftgroesse = runden(schriftgroesse + SCHRITT).coerceAtMost(MAX))
    fun kleiner() = copy(schriftgroesse = runden(schriftgroesse - SCHRITT).coerceAtLeast(MIN))

    @OptIn(ExperimentalReadiumApi::class)
    fun alsEpubPreferences() = EpubPreferences(fontSize = schriftgroesse, theme = thema.readium)

    companion object {
        // Auf Zehntel runden, sonst wird aus 1.0 + 0.1 + 0.1 ein 1.2000000000000002.
        private fun runden(x: Double) = Math.round(x * 10) / 10.0

        const val SCHRITT = 0.1
        const val MIN = 0.5
        const val MAX = 3.0
    }
}

/** Gilt für alle Bücher und überlebt Neustarts der App. */
class LeseEinstellungenSpeicher(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("lese_einstellungen", Context.MODE_PRIVATE)

    fun laden() = LeseEinstellungen(
        schriftgroesse = prefs.getFloat("schriftgroesse", 1.0f).toDouble()
            .coerceIn(LeseEinstellungen.MIN, LeseEinstellungen.MAX),
        thema = LeseThema.entries.firstOrNull { it.name == prefs.getString("thema", null) } ?: LeseThema.HELL,
    )

    fun speichern(e: LeseEinstellungen) {
        prefs.edit()
            .putFloat("schriftgroesse", e.schriftgroesse.toFloat())
            .putString("thema", e.thema.name)
            .apply()
    }
}
