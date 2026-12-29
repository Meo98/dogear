package app.liber.server.konten

import java.text.Normalizer
import java.util.Locale

internal const val NAME_VERGEBEN = "Name schon vergeben"
internal const val LETZTER_ADMIN = "Das letzte aktive Admin-Konto muss bleiben"
internal const val UNGUELTIGER_NAME = "Ungültiger Name"

/** Art eines eigenen Kontos; in der Datenbank klein (`admin`, `normal`). */
enum class KontoTyp { ADMIN, NORMAL }

/** Was ein Konto darf (Entscheid 6): Admin alles, inaktiv nichts, sonst die einzelnen Schalter. */
data class Rechte(val admin: Boolean, val aendern: Boolean, val loeschen: Boolean, val hochladen: Boolean) {
    companion object {
        val KEINE = Rechte(admin = false, aendern = false, loeschen = false, hochladen = false)
        val ALLE = Rechte(admin = true, aendern = true, loeschen = true, hochladen = true)
    }
}

/** Eine Zeile aus `benutzer` ohne Passwort-Hash. */
data class Konto(
    val id: String,
    val name: String,
    val typ: KontoTyp,
    val darfAendern: Boolean,
    val darfLoeschen: Boolean,
    val darfHochladen: Boolean,
    val aktiv: Boolean,
    val erstellt: Long,
    val zuletztGesehen: Long?,
)

/** Wirksame Rechte: inaktiv keine, Admin alle, sonst die gespeicherten Schalter (ohne Admin). */
fun Konto.rechte(): Rechte = when {
    !aktiv -> Rechte.KEINE
    typ == KontoTyp.ADMIN -> Rechte.ALLE
    else -> Rechte(admin = false, aendern = darfAendern, loeschen = darfLoeschen, hochladen = darfHochladen)
}

/** Vergleichsform eines Namens (Spalte `name_klein`): NFC, ohne Rand-Leerzeichen, klein ohne Gebietsschema. */
fun nameKlein(name: String): String = Normalizer.normalize(name, Normalizer.Form.NFC).trim().lowercase(Locale.ROOT)

private val NAME_MUSTER = Regex("^[\\p{L}\\p{N}._-]{1,64}$")

/**
 * Regel für neue Konten: [UNGUELTIGER_NAME] oder null. Erlaubt sind getrimmt 1–64 Buchstaben, Ziffern, `.`, `_`, `-`.
 * Bestehende Namen (z. B. später aus ABS übernommen) werden nicht nachgeprüft.
 */
fun nameFehler(name: String): String? =
    if (NAME_MUSTER.matches(Normalizer.normalize(name, Normalizer.Form.NFC).trim())) null else UNGUELTIGER_NAME

/** Der Name ist (ohne Gross-/Kleinschreibung) schon vergeben. */
class NameVergeben : Exception(NAME_VERGEBEN)

/** Die Änderung liesse kein aktives Admin-Konto übrig. */
class LetzterAdmin : Exception(LETZTER_ADMIN)

/** Eine Zeile aus `token` (nur der sha256-Hash, nie der Token selbst). */
data class TokenZeile(val hash: String, val geraet: String, val erstellt: Long, val zuletztGenutzt: Long?)
