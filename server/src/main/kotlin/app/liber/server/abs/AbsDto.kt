package app.liber.server.abs

import kotlinx.serialization.Serializable

// Nur die Felder, die wir brauchen. Formen aus ABS 2.38.0
// (Auth.js, LibraryController, MeController, LibraryItem/Book/MediaProgress toOldJSON*).

@Serializable
data class AbsLoginAntwort(val user: AbsBenutzer)

/** `token` ist der unbefristete Legacy-Token, `accessToken` der JWT mit 1 h Laufzeit. */
@Serializable
data class AbsBenutzer(
    val username: String,
    val token: String? = null,
    val accessToken: String? = null,
)

@Serializable
data class AbsMe(
    val id: String = "",
    val username: String = "",
    val mediaProgress: List<AbsFortschritt> = emptyList(),
)

/** Wer hinter einem Token steht; `id` ist der Schlüssel für eigene Anfragen. */
data class AbsIch(val id: String, val benutzer: String)

@Serializable
data class AbsBibliotheken(val libraries: List<AbsBibliothek>)

@Serializable
data class AbsBibliothek(val id: String, val name: String = "", val mediaType: String)

@Serializable
data class AbsItemListe(val results: List<AbsItem>)

@Serializable
data class AbsInArbeit(val libraryItems: List<AbsItem>)

@Serializable
data class AbsItem(
    val id: String,
    val addedAt: Long = 0,
    val size: Long? = null,
    val media: AbsMedia,
    val libraryId: String = "",
    /** Pfad relativ zum Bibliotheksordner; nur dieser geht nach aussen, nie `path`. */
    val relPath: String = "",
    /** ABS findet die Dateien nicht mehr. */
    val isMissing: Boolean = false,
    /** ABS hält den Eintrag für ungültig (z. B. keine Mediendateien). */
    val isInvalid: Boolean = false,
    /** Letzte Änderung in ABS (ms). */
    val updatedAt: Long = 0,
)

@Serializable
data class AbsMedia(
    val metadata: AbsMetadaten,
    val numTracks: Int = 0,
    val numAudioFiles: Int = 0,
    val duration: Double? = null,
    val size: Long? = null,
    val ebookFormat: String? = null,
    val ebookFile: AbsEbookDatei? = null,
    val chapters: List<AbsKapitel> = emptyList(),
    val tracks: List<AbsSpur> = emptyList(),
)

@Serializable
data class AbsKapitel(val id: Int = 0, val start: Double, val end: Double, val title: String = "")

/** AudioTrack.toJSON: `contentUrl` ist `/api/items/{id}/file/{ino}`. */
@Serializable
data class AbsSpur(
    val index: Int = 0,
    val startOffset: Double = 0.0,
    val duration: Double = 0.0,
    val title: String = "",
    val contentUrl: String,
    val mimeType: String = "",
)

@Serializable
data class AbsMetadaten(
    val title: String,
    val authorName: String? = null,
    val seriesName: String? = null,
    val genres: List<String> = emptyList(),
    val description: String? = null,
    val descriptionPlain: String? = null,
    val isbn: String? = null,
)

@Serializable
data class AbsEbookDatei(val metadata: AbsDateiMeta)

@Serializable
data class AbsDateiMeta(val path: String, val size: Long? = null)

@Serializable
data class AbsFortschritt(
    val libraryItemId: String? = null,
    val progress: Double = 0.0,
    val ebookProgress: Double? = null,
    val ebookLocation: String? = null,
    val currentTime: Double? = null,
    val isFinished: Boolean = false,
    val lastUpdate: Long = 0,
    val startedAt: Long = 0,
    val finishedAt: Long? = null,
)

/**
 * `POST /api/authorize` (MiscController.authorize → Auth.getUserLoginResponsePayload): Benutzer samt Rechten
 * und die Server-Einstellungen. Fehlt ein Feld, gilt es als nicht erlaubt.
 */
@Serializable
data class AbsAuthorize(
    val user: AbsAuthorizeBenutzer,
    val serverSettings: AbsServerEinstellungen = AbsServerEinstellungen(),
)

/** User.toOldJSONForBrowser: `type` ist `root`, `admin`, `user` oder `guest`. */
@Serializable
data class AbsAuthorizeBenutzer(
    val id: String = "",
    val type: String = "",
    val isActive: Boolean = false,
    val permissions: AbsBerechtigungen = AbsBerechtigungen(),
)

@Serializable
data class AbsBerechtigungen(
    val update: Boolean = false,
    val delete: Boolean = false,
    val upload: Boolean = false,
)

/** ServerSettings.toJSONForBrowser; `storeCoverWithItem` = Cover liegen im Buchordner. */
@Serializable
data class AbsServerEinstellungen(val storeCoverWithItem: Boolean = false)
