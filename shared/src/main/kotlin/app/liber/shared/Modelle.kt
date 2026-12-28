package app.liber.shared

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Gemeinsames JSON-Format für Server und App. */
val LiberJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Serializable
enum class BuchFormat {
    EPUB, PDF, CBR, CBZ, HOERBUCH, ANDERES;

    companion object {
        /** Ordnet eine Dateiendung (ohne Punkt, Gross-/Kleinschreibung egal) einem Format zu. */
        fun ausEndung(endung: String?): BuchFormat = when (endung?.lowercase()) {
            "epub" -> EPUB
            "pdf" -> PDF
            "cbr" -> CBR
            "cbz" -> CBZ
            else -> ANDERES
        }
    }
}

@Serializable
data class BuchKurz(
    val id: String,
    val titel: String,
    val autor: String?,
    val reihe: String?,
    val format: BuchFormat,
    val hinzugefuegt: Long,
    val fortschritt: Double?,
    /** Gesamtdauer eines Hörbuchs in Sekunden; für die Restzeit auf der Kachel. */
    val dauerSekunden: Double? = null,
)

/** Ein Buch im Leseverlauf: wann zuletzt gelesen, wann fertig (nur bei fertigen Büchern). */
@Serializable
data class VerlaufEintrag(val buch: BuchKurz, val zuletzt: Long, val fertigAm: Long?)

@Serializable
data class BuchDetail(
    val kurz: BuchKurz,
    val beschreibung: String?,
    val seiten: Int?,
    val dauerSekunden: Double?,
    val dateiGroesse: Long?,
    /** true, wenn eine Anfrage dieses Kontos auf das Buch zeigt («Falsches Buch» möglich). */
    val ausAnfrage: Boolean = false,
)

@Serializable
data class Fortschritt(
    val buchId: String,
    val anteil: Double,
    val locator: String?,
    val fertig: Boolean,
    val aktualisiert: Long,
    /** Hörbuch: Abspielposition in Sekunden (ABS `currentTime`); sonst null. */
    val sekunden: Double? = null,
)

@Serializable
data class FortschrittSetzen(
    val anteil: Double,
    val locator: String?,
    /**
     * true = Buch fertig gelesen; null = nichts dazu sagen. Kein false: ABS 2.38 setzt bei
     * isFinished:false einen fertigen Eintrag auf progress 0 und finishedAt null zurück.
     */
    val fertig: Boolean? = null,
    /** Hörbuch: Abspielposition in Sekunden; gesetzt = Audio-Fortschritt (E-Book-Felder entfallen). */
    val sekunden: Double? = null,
    /** Hörbuch: Gesamtdauer in Sekunden. */
    val dauer: Double? = null,
    /**
     * true = «Von vorn lesen»: Fortschritt und Fertig-Status in ABS zurücksetzen (isFinished:false).
     * Einziger Weg, auf dem false an ABS geht. Standard false, ältere Clients bleiben kompatibel.
     */
    val vonVorn: Boolean = false,
)

@Serializable
data class AnmeldeAnfrage(val benutzer: String, val passwort: String)

@Serializable
data class AnmeldeAntwort(val token: String, val benutzer: String)

/** Antwort der Web-Anmeldung (`/api/web/…`): nur der Benutzername, das ABS-Token bleibt im Server. */
@Serializable
data class WebIch(val benutzer: String)

@Serializable
data class ComicSeite(val index: Int, val name: String)

@Serializable
data class ComicInhalt(val buchId: String, val seiten: List<ComicSeite>)

/** Kapitel eines Hörbuchs; Zeiten in Sekunden ab Buchanfang. */
@Serializable
data class Kapitel(val index: Int, val titel: String, val start: Double, val ende: Double)

/** Eine Audiodatei; `index` = Position in der Spurliste (0-basiert), `start` = Offset im Gesamtbuch. */
@Serializable
data class Spur(val index: Int, val start: Double, val dauer: Double, val mime: String)

@Serializable
data class HoerbuchInhalt(
    val buchId: String,
    val dauer: Double,
    val kapitel: List<Kapitel>,
    val spuren: List<Spur>,
)

@Serializable
data class Fehler(
    val meldung: String,
    /** Nur bei 409 «Schon in deiner Bibliothek»: das vorhandene Buch. */
    val buchId: String? = null,
)

// --- Suchen und Anfordern (Teil 3) ---

/** Was angefordert wird: E-Book/Comic oder Hörbuch. */
@Serializable
enum class Art { BUCH, HOERBUCH }

/** Treffer aus den Quellen (Shelfmark-Metadaten); `quelleId` = `<provider>:<book_id>`. */
@Serializable
data class Fund(
    val quelleId: String,
    val titel: String,
    val autoren: List<String>,
    val coverUrl: String?,
    val jahr: Int?,
    val beschreibung: String?,
    /** Reihenname und Position darin (Shelfmark `series_name`/`series_position`); älteren Clients unbekannt. */
    val reihe: String? = null,
    val reihenNummer: Double? = null,
)

/**
 * Ein konkretes Angebot (Release) zu einem Fund; `format` klein geschrieben, z. B. "epub".
 * `angebotId` ist eine undurchsichtige Server-ID (keine Indexer-Interna).
 */
@Serializable
data class Angebot(
    val angebotId: String,
    val format: String?,
    val groesse: Long?,
    val quelle: String,
    val art: Art,
    val titel: String,
)

@Serializable
enum class AnfrageStand { WARTET, LAEDT, FERTIG, IN_BIBLIOTHEK, FEHLGESCHLAGEN }

/**
 * Eine Anfrage eines Kontos; `fortschritt` 0..1 während des Ladens, `buchId` sobald in ABS.
 * `nochmalsMoeglich`: Shelfmark kann den fehlgeschlagenen Download wiederholen (sonst kein «Nochmals»).
 */
@Serializable
data class Anfrage(
    val id: Long,
    val quelleId: String,
    val titel: String,
    val autoren: List<String>,
    val art: Art,
    val stand: AnfrageStand,
    val fortschritt: Double?,
    val meldung: String?,
    val buchId: String?,
    val erstellt: Long,
    val nochmalsMoeglich: Boolean = false,
)

/**
 * Antwort auf «Falsches Buch»: diese Angebotsliste öffnen und eine andere Version wählen.
 * [titel]/[autoren] stammen aus der Anfrage (das gesuchte Buch), nicht aus ABS (das falsche Buch).
 */
@Serializable
data class FalscheVersion(
    val quelleId: String,
    val art: Art,
    val titel: String = "",
    val autoren: List<String> = emptyList(),
)

/** Antwort der Suche: zuerst die eigene Bibliothek, dann die Quellen; Hinweis, wenn diese ausfallen. */
@Serializable
data class Suchergebnis(
    val bibliothek: List<BuchKurz>,
    val quellen: List<Fund>,
    val quellenHinweis: String?,
)

/**
 * Anfordern: ohne `angebotId` wählt der Server das beste Angebot nach der Formatregel.
 * `trotzdem`: den Hinweis «Schon in deiner Bibliothek» (409) übergehen.
 */
@Serializable
data class AnfordernAnfrage(
    val quelleId: String,
    val art: Art,
    val angebotId: String? = null,
    val trotzdem: Boolean = false,
    /** Der Client kann die 409-Warnung behandeln; alte Apps senden das nicht und bestellen direkt. */
    val warnungOk: Boolean = false,
)

/** Eine Zeile der Startseite; [genre] ist der Katalog-Schlüssel, null bei «Für dich». */
@Serializable
data class VorschlagReihe(val titel: String, val genre: String?, val funde: List<Fund>)

/** Vorschläge der Startseite; [erstellt] in ms, [hinweis] wenn Quellen fehlen oder noch keine Genres gewählt sind. */
@Serializable
data class Vorschlaege(val reihen: List<VorschlagReihe>, val erstellt: Long, val hinweis: String?)

/** Ein Genre aus dem Katalog: vom Benutzer [gewaehlt] und/oder im Leseprofil vorhanden ([ausLesen]). */
@Serializable
data class GenreWahl(val schluessel: String, val name: String, val gewaehlt: Boolean, val ausLesen: Boolean)

/** Lieblingsgenres setzen (Katalog-Schlüssel in Rangfolge, höchstens 8). */
@Serializable
data class GenreAuswahl(val schluessel: List<String>)
