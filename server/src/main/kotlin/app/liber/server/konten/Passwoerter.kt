package app.liber.server.konten

import com.password4j.Argon2Function
import com.password4j.BcryptFunction
import com.password4j.types.Argon2
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

internal const val PASSWORT_ZU_KURZ = "Passwort zu kurz (mindestens 8 Zeichen)"
internal const val PASSWORT_ZU_LANG = "Passwort zu lang"

/**
 * Passwörter eigener Konten (Entscheid 5): neue Hashes sind Argon2id im PHC-Format,
 * bcrypt-Hashes aus ABS (`$2a$`/`$2b$`/`$2y$`) werden nur noch geprüft.
 *
 * Ein Interface, damit Tests (Task 5a) eine zählende oder langsame Prüfung einsetzen können;
 * die übliche Umsetzung ist der Begleiter [Standard], also `Passwoerter.pruefen(…)`.
 */
interface Passwoerter {

    /** Argon2id mit den Parametern unten, als PHC-Text (`$argon2id$v=19$m=19456,t=2,p=1$…`). */
    fun hashen(passwort: String): String

    /** true nur bei passendem Passwort; leeres Passwort, leerer/unbekannter Hash und jeder Fehler ergeben false. */
    fun pruefen(passwort: String, hash: String): Boolean

    /** true für bcrypt und für Argon2id mit kleineren Parametern als heute (wird bei der Anmeldung neu gehasht). */
    fun brauchtNeuHash(hash: String): Boolean

    /**
     * Prüft gegen einen Dummy-Hash und ergibt immer false, damit ein unbekannter Name oder ein
     * inaktives Konto gleich lange braucht wie ein echtes. Mit [wieHash] wird ein Dummy desselben
     * Verfahrens (bcrypt mit gleichem Typ und gleicher Kostenstufe, sonst Argon2id mit gleichen
     * Parametern) verwendet; ohne oder bei unlesbarem Hash der beim Start erzeugte Argon2id-Dummy.
     */
    fun dummyPruefen(passwort: String, wieHash: String? = null): Boolean

    companion object Standard : Passwoerter by StandardPasswoerter() {
        const val ARGON_SPEICHER_KIB = 19456
        const val ARGON_DURCHGAENGE = 2
        const val ARGON_PARALLEL = 1
        const val ARGON_LAENGE = 32
        const val MIN_PASSWORT = 8
        const val MAX_PASSWORT = 256

        /** Regel für neue Passwörter: Fehlertext oder null. Leer oder nur Leerzeichen gilt als zu kurz. */
        fun passwortFehler(neu: String): String? = when {
            neu.isBlank() || neu.length < MIN_PASSWORT -> PASSWORT_ZU_KURZ
            neu.length > MAX_PASSWORT -> PASSWORT_ZU_LANG
            else -> null
        }
    }
}

/**
 * Umsetzung mit Password4j; alle Parameter stehen hier. `psw4j.properties` setzt nur die Vorgaben der Bibliothek
 * (Salz 64 Byte, kein Banner), damit der Start ohne WARN läuft.
 */
class StandardPasswoerter : Passwoerter {

    private val argon = Argon2Function.getInstance(
        Passwoerter.ARGON_SPEICHER_KIB,
        Passwoerter.ARGON_DURCHGAENGE,
        Passwoerter.ARGON_PARALLEL,
        Passwoerter.ARGON_LAENGE,
        Argon2.ID,
        ARGON_VERSION,
    )
    private val zufall = SecureRandom()

    /** Dummy-Hashes je Verfahren und Parametern; der Argon2id-Standard entsteht gleich beim Start. */
    private val dummies = ConcurrentHashMap<String, String>()
    private val standardDummy: String = argon.hash(zufallsText()).result

    override fun hashen(passwort: String): String = argon.hash(passwort).result

    override fun pruefen(passwort: String, hash: String): Boolean {
        if (passwort.isEmpty() || hash.isEmpty()) return false
        return try {
            when {
                istBcrypt(hash) -> BcryptFunction.getInstanceFromHash(hash).check(passwort, hash)
                hash.startsWith(ARGON_PRAEFIX) -> Argon2Function.getInstanceFromHash(hash).check(passwort, hash)
                else -> false
            }
        } catch (_: Exception) {
            false
        }
    }

    override fun brauchtNeuHash(hash: String): Boolean {
        if (istBcrypt(hash)) return true
        if (!hash.startsWith(ARGON_PRAEFIX)) return true
        return try {
            val f = Argon2Function.getInstanceFromHash(hash)
            f.memory < Passwoerter.ARGON_SPEICHER_KIB ||
                f.iterations < Passwoerter.ARGON_DURCHGAENGE ||
                f.parallelism < Passwoerter.ARGON_PARALLEL ||
                f.outputLength < Passwoerter.ARGON_LAENGE
        } catch (_: Exception) {
            true
        }
    }

    override fun dummyPruefen(passwort: String, wieHash: String?): Boolean {
        val dummy = wieHash?.let { dummyWie(it) } ?: standardDummy
        // Auch ein leeres Passwort rechnet, damit es nicht schneller abgelehnt wird.
        val eingabe = passwort.ifEmpty { " " }
        try {
            when {
                istBcrypt(dummy) -> BcryptFunction.getInstanceFromHash(dummy).check(eingabe, dummy)
                else -> Argon2Function.getInstanceFromHash(dummy).check(eingabe, dummy)
            }
        } catch (_: Exception) {
            // Ergebnis zählt nicht, nur die Laufzeit.
        }
        return false
    }

    /** Dummy desselben Verfahrens wie [hash], oder null, wenn [hash] nicht lesbar ist. */
    private fun dummyWie(hash: String): String? = try {
        when {
            istBcrypt(hash) -> {
                val f = BcryptFunction.getInstanceFromHash(hash)
                dummies.computeIfAbsent("bcrypt:${f.type}:${f.logarithmicRounds}") { f.hash(zufallsText()).result }
            }
            hash.startsWith(ARGON_PRAEFIX) -> {
                val f = Argon2Function.getInstanceFromHash(hash)
                val schluessel = "argon:${f.variant}:${f.version}:${f.memory}:${f.iterations}:${f.parallelism}:${f.outputLength}"
                dummies.computeIfAbsent(schluessel) { f.hash(zufallsText()).result }
            }
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    private fun istBcrypt(hash: String) = BCRYPT_PRAEFIXE.any { hash.startsWith(it) }

    private fun zufallsText(): String {
        val bytes = ByteArray(24)
        zufall.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private companion object {
        const val ARGON_VERSION = 19
        const val ARGON_PRAEFIX = "\$argon2id\$"
        val BCRYPT_PRAEFIXE = listOf("\$2a\$", "\$2b\$", "\$2y\$")
    }
}
