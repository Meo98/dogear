package app.liber.shared

import kotlinx.serialization.Serializable

/** Eigenes Passwort ändern (`PUT /api/konto/passwort`): [alt] muss stimmen, [neu] die Regeln erfüllen. */
@Serializable
data class PasswortAendern(val alt: String, val neu: String)

/**
 * Ein angemeldetes Gerät (ein Token) des eigenen Kontos. [id] sind die ersten 16 Hex-Zeichen des Token-Hashes,
 * nie der Token selbst; [diesesGeraet] markiert das Gerät der Anfrage.
 */
@Serializable
data class Geraet(
    val id: String,
    val name: String,
    val erstellt: Long,
    val zuletztGenutzt: Long?,
    val diesesGeraet: Boolean,
)

/** Ein eigenes Konto in der Benutzerverwaltung (ohne Passwort-Hash). */
@Serializable
data class KontoInfo(
    val id: String,
    val name: String,
    val admin: Boolean,
    val aendern: Boolean,
    val loeschen: Boolean,
    val hochladen: Boolean,
    val aktiv: Boolean,
    val erstellt: Long,
    val zuletztGesehen: Long?,
)

/** Neues Konto anlegen (nur Admins). */
@Serializable
data class KontoAnlegen(
    val name: String,
    val passwort: String,
    val admin: Boolean,
    val aendern: Boolean,
    val loeschen: Boolean,
    val hochladen: Boolean,
)

/** Rechte und Aktiv-Schalter eines Kontos ändern (nur Admins). */
@Serializable
data class KontoAendern(
    val admin: Boolean,
    val aendern: Boolean,
    val loeschen: Boolean,
    val hochladen: Boolean,
    val aktiv: Boolean,
)

/** Ein Admin setzt einem Konto ein neues Passwort (ohne das alte). */
@Serializable
data class PasswortSetzen(val neu: String)

/** Ein Eintrag der Ignorierliste: [pfad] relativ zur Wurzel, [art] und [grund] wie vom Server geschrieben. */
@Serializable
data class IgnoriertInfo(
    val id: Long,
    val pfad: String,
    val art: String,
    val titel: String?,
    val grund: String,
    val seit: Long,
)

/** Werte für `faehigkeiten` (Entscheid 18): was der Server unter eigenen Konten zusätzlich kann. */
object Faehigkeit {
    /** Passwort ändern, Geräte, überall abmelden. */
    const val KONTO = "konto"

    /** Benutzerverwaltung (nur Admins sehen sie). */
    const val KONTEN = "konten"
    const val IGNORIERLISTE = "ignorierliste"

    /** Libers eigene Metadaten-Anbieter (iTunes-Cover nur als Vorschau). */
    const val EIGENE_ANBIETER = "eigene_anbieter"
}
