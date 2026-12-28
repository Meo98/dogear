package app.dogear.server.quelle

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

// Nur die Felder, die wir brauchen. Formen aus Shelfmark 1.7.2
// (core/metadata_routes.py, core/release_routes.py, core/activity_routes.py,
// metadata_providers.BookMetadata, release_sources.Release, download/orchestrator._task_to_dict).

/** `GET /api/metadata/search`: `books` sind `asdict(BookMetadata)`. */
@Serializable
data class SmSuche(val books: List<SmBuch> = emptyList())

@Serializable
data class SmBuch(
    val provider: String,
    val provider_id: String,
    val title: String,
    val authors: List<String> = emptyList(),
    /** Meist `/api/covers/<id>?url=…` (Shelfmark-Cache), sonst eine externe URL. */
    val cover_url: String? = null,
    val description: String? = null,
    val publish_year: Int? = null,
    val subtitle: String? = null,
    val search_title: String? = null,
    val series_name: String? = null,
    val series_position: Double? = null,
    /** ISO 639-1; bei Hardcover meist null. */
    val language: String? = null,
    /**
     * Titel der Ausgaben je Sprache (Name und Kürzel, z. B. "German"/"de" → "Der Prozess"); nur `metadata/book`.
     * Einzelne Werte können null sein; die zählen nicht.
     */
    val titles_by_language: Map<String, String?>? = null,
)

/**
 * `GET /api/releases`. Die Releases bleiben rohes JSON: `POST /api/releases/download` braucht sie
 * samt `extra` unverändert zurück.
 */
@Serializable
data class SmReleases(
    val book: SmBuch? = null,
    val releases: List<JsonObject> = emptyList(),
)

/** Release-Felder, die Dogear selbst liest. */
@Serializable
data class SmRelease(
    val source: String,
    val source_id: String,
    val title: String = "",
    val format: String? = null,
    val size_bytes: Long? = null,
    /**
     * Im Release so, wie die Quelle es liefert: live (1.7.2, Prowlarr) "book" oder "audiobook".
     * Shelfmark selbst normalisiert auf "ebook"/"audiobook" (request_policy.normalize_content_type);
     * Dogear wertet nur "audiobook" aus und schickt beim Download immer "ebook"/"audiobook".
     */
    val content_type: String? = null,
    /** ISO 639-1, falls die Quelle sie erkennt (Prowlarr meist null). */
    val language: String? = null,
    /** Nur bei Torrents. */
    val seeders: Int? = null,
    val extra: SmReleaseExtra = SmReleaseExtra(),
)

@Serializable
data class SmReleaseExtra(
    val formats: List<String>? = null,
    /** Autor, wie ihn die Quelle meldet (Prowlarr/Newznab-Attribut, Direktdownload); oft null. */
    val author: String? = null,
    /** Wie oft das Release beim Indexer geholt wurde (Prowlarr). */
    val grabs: Int? = null,
)

/** `GET /api/activity/snapshot`: `status` = Eimer (queued, downloading, complete, error …) → Aufgaben nach ID. */
@Serializable
data class SmSnapshot(val status: Map<String, Map<String, SmAufgabe>> = emptyMap())

@Serializable
data class SmAufgabe(
    val id: String? = null,
    /** 0..100; fehlt bei Einträgen aus der Download-Historie. */
    val progress: Double? = null,
    val status_message: String? = null,
)

/** Eine Download-Aufgabe in Shelfmark; `status` ist der Eimer-Name. */
data class ShelfmarkAufgabe(
    val id: String,
    val status: String,
    val fortschritt: Double?,
    val meldung: String?,
)

/** Ergebnis von [ShelfmarkClient.herunterladen]: die Aufgaben-ID (= `source_id`) und die Buchdaten. */
data class Bestellung(
    val aufgabeId: String,
    val titel: String,
    val autoren: List<String>,
)
