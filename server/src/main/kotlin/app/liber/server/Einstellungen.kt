package app.liber.server

import app.liber.server.backend.BackendArt
import app.liber.server.backend.KontenArt
import org.slf4j.LoggerFactory
import java.net.URI
import java.nio.file.Path
import java.nio.file.Paths
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** Laufzeit-Einstellungen des Servers, aus Umgebungsvariablen gelesen. */
data class Einstellungen(
    val port: Int,
    val absUrl: String,
    val medienDir: Path,
    val cacheDir: Path,
    val shelfmarkUrl: String = "http://127.0.0.1:8084",
    /** Hier liegt die Anfragen-DB `liber.db` (systemd StateDirectory); eine alte `dogear.db` wird beim Start übernommen. */
    val stateDir: Path = Paths.get("/var/lib/liber"),
    /** Datei mit dem Lese-Schlüssel (ABS-Token) für Bibliotheks-Scans; null = auf den ABS-Ordner-Watcher verlassen. */
    val absAdminTokenDatei: Path? = null,
    /** Quellen für «Beliebt in <Genre>»; die Reihenfolge ist die Rangfolge (`openlibrary`, `shelfmark`). */
    val vorschlagQuellen: List<String> = listOf("openlibrary", "shelfmark"),
    val openLibraryUrl: String = "https://openlibrary.org",
    /** Open-Library-Sprachcode, deren Treffer zuerst kommen; null = keine Bevorzugung. */
    val vorschlagSprache: String? = "ger",
    /** Ordner mit dem Web-Build (`index.html`, `assets/`, `pdfjs/`); null = keine Web-Oberfläche. */
    val webDir: Path? = null,
    /** Pfad zum `readium`-Programm (EPUB fürs Web); null = kein EPUB im Browser (PDF läuft über PDF.js). */
    val readium: String? = null,
    /**
     * Zusätzlich erlaubte `Origin`-Werte (LIBER_ORIGIN, Komma-Liste exakter Origins wie
     * `https://liber.example:8924`), für Proxys, die den `Host`-Header umschreiben. Leer = nur Host-Vergleich.
     */
    val webOrigins: Set<String> = emptySet(),
    /**
     * Adresse der ABS-Weboberfläche (ABS_WEB_URL, z. B. `https://<host>:8922/audiobookshelf`) für den Knopf
     * «In Audiobookshelf öffnen»; null = kein Knopf. Siehe [absWebUrlPruefen].
     */
    val absWebUrl: String? = null,
    /** Prüfmodus (VERWALTUNG_NUR_LESEN=1): ändernde Verwaltungsrouten sowie Löschen und «Falsches Buch» antworten 503, ohne ABS aufzurufen. */
    val verwaltungNurLesen: Boolean = false,
    /**
     * Woher Bibliothek und Fortschritt kommen (LIBER_BACKEND=nativ|abs). Vorgabe ist die eigene Bibliothek;
     * `abs` (alles über Audiobookshelf wie bis 0.8.0) bleibt der ausdrückliche Rückfall.
     */
    val backend: BackendArt = BackendArt.NATIV,
    /** LIBER_SCHATTEN=1: Die eigene Bibliothek scannt unter `abs` mit (füllt `liber.db`), bedient aber keine Anfrage. */
    val schatten: Boolean = false,
    /** Wurzel der E-Books der eigenen Bibliothek (BUECHER_DIR); muss unter [medienDir] liegen. */
    val buecherDir: Path = medienDir.resolve("buecher"),
    /** Wurzel der Hörbücher der eigenen Bibliothek (HOERBUECHER_DIR); muss unter [medienDir] liegen. */
    val hoerbuecherDir: Path = medienDir.resolve("hoerbuecher"),
    /** Uhrzeit des nächtlichen Vollscans (LIBER_SCAN_ZEIT, `HH:mm`, Ortszeit). */
    val scanZeit: LocalTime = SCAN_ZEIT_VORGABE,
    /**
     * So lange wartet ein neues Buch, das ABS noch nicht kennt, auf sein ABS-Item, bevor es eine eigene ID bekommt
     * (LIBER_ABS_WARTEN_H, ganze Stunden ≥ 0; Fix-Welle C, I1).
     */
    val absWartenMs: Long = ABS_WARTEN_VORGABE_MS,
    /**
     * Konten und Fortschritt unter `nativ` (LIBER_KONTEN=abs|eigen, E22): `abs` ist der Hybrid wie 0.9.0, `eigen`
     * die eigenen Konten aus `liber.db`. Unter `LIBER_BACKEND=abs` ohne Wirkung.
     */
    val konten: KontenArt = KontenArt.ABS,
    /**
     * Datei mit `name:passwort` für einen ersten Admin (LIBER_ERSTER_ADMIN_DATEI), nur für Prüfinstanzen und
     * Neuinstallationen unter `eigen`; null = keiner. Der Inhalt kommt nie ins Log.
     */
    val ersterAdminDatei: Path? = null,
    /** Datei mit dem Google-Books-API-Key (GOOGLE_BOOKS_KEY_FILE); null = Google Books ohne Key. */
    val googleBooksKeyDatei: Path? = null,
    /** Audible-Katalog der eigenen Anbieter (AUDIBLE_REGION, Länderendung wie `de`, `com`, `co.uk`); Vorgabe `de`. */
    val audibleRegion: String = "de",
) {
    /** true unter `nativ`+`eigen` (E22): eigene Konten, Fortschritt und Verwaltung. Unter `abs` wirkt `eigen` nicht. */
    val eigeneKonten: Boolean get() = backend == BackendArt.NATIV && konten == KontenArt.EIGEN

    companion object {
        /** Vorgabe für [scanZeit]. */
        val SCAN_ZEIT_VORGABE: LocalTime = LocalTime.of(3, 30)

        /** Vorgabe für [absWartenMs]: 24 h. */
        const val ABS_WARTEN_VORGABE_MS: Long = 24L * 60 * 60 * 1000

        fun ausUmgebung(env: Map<String, String>): Einstellungen {
            val medienDir = Paths.get(env["MEDIEN_DIR"] ?: "/srv/medien")
            return Einstellungen(
                // DOGEAR_PORT: alter Name (bis 0.6.0), wird weiter gelesen, wenn LIBER_PORT fehlt.
                port = (env["LIBER_PORT"] ?: env["DOGEAR_PORT"])?.toIntOrNull() ?: 8095,
                absUrl = env["ABS_URL"] ?: "http://127.0.0.1:13378",
                medienDir = medienDir,
                cacheDir = Paths.get(env["CACHE_DIR"] ?: "/var/cache/liber"),
                shelfmarkUrl = env["SHELFMARK_URL"] ?: "http://127.0.0.1:8084",
                stateDir = Paths.get(env["STATE_DIR"] ?: "/var/lib/liber"),
                absAdminTokenDatei = env["ABS_ADMIN_TOKEN_FILE"]?.takeIf { it.isNotBlank() }?.let { Paths.get(it) },
                vorschlagQuellen = env["VORSCHLAG_QUELLEN"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
                    ?: listOf("openlibrary", "shelfmark"),
                openLibraryUrl = env["OPENLIBRARY_URL"] ?: "https://openlibrary.org",
                vorschlagSprache = (env["VORSCHLAG_SPRACHE"] ?: "ger").trim().takeIf { it.isNotEmpty() },
                webDir = env["LIBER_WEB_DIR"]?.takeIf { it.isNotBlank() }?.let { Paths.get(it) },
                readium = env["READIUM"]?.takeIf { it.isNotBlank() },
                webOrigins = env["LIBER_ORIGIN"].orEmpty().split(',')
                    .map { it.trim().removeSuffix("/") }.filter { it.isNotEmpty() }.toSet(),
                absWebUrl = absWebUrlPruefen(env["ABS_WEB_URL"]),
                verwaltungNurLesen = env["VERWALTUNG_NUR_LESEN"] == "1",
                backend = backendArt(env["LIBER_BACKEND"]),
                schatten = env["LIBER_SCHATTEN"] == "1",
                buecherDir = env["BUECHER_DIR"]?.takeIf { it.isNotBlank() }?.let { Paths.get(it.trim()) } ?: medienDir.resolve("buecher"),
                hoerbuecherDir = env["HOERBUECHER_DIR"]?.takeIf { it.isNotBlank() }?.let { Paths.get(it.trim()) }
                    ?: medienDir.resolve("hoerbuecher"),
                scanZeit = scanZeit(env["LIBER_SCAN_ZEIT"]),
                absWartenMs = absWarten(env["LIBER_ABS_WARTEN_H"]),
                konten = kontenArt(env["LIBER_KONTEN"]),
                ersterAdminDatei = env["LIBER_ERSTER_ADMIN_DATEI"]?.takeIf { it.isNotBlank() }?.let { Paths.get(it.trim()) },
                googleBooksKeyDatei = env["GOOGLE_BOOKS_KEY_FILE"]?.takeIf { it.isNotBlank() }?.let { Paths.get(it.trim()) },
                audibleRegion = env["AUDIBLE_REGION"]?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "de",
            )
        }

        private val log get() = LoggerFactory.getLogger("app.liber.server.Einstellungen")

        /**
         * `nativ` oder `abs` (Gross/Klein egal); fehlt der Wert oder ist er leer: nativ (E19). Ein unbekannter Wert
         * (Tippfehler) bricht den Start mit [IllegalArgumentException] ab, statt still ein Backend zu wählen.
         */
        internal fun backendArt(wert: String?): BackendArt = when (wert?.trim()?.lowercase()) {
            null, "", "nativ" -> BackendArt.NATIV
            "abs" -> BackendArt.ABS
            else -> throw IllegalArgumentException("LIBER_BACKEND «$wert» unbekannt: erlaubt sind nativ oder abs")
        }

        /**
         * `abs` oder `eigen` (Gross/Klein egal); fehlt der Wert oder ist er leer: abs (E22). Ein unbekannter Wert
         * bricht den Start mit [IllegalArgumentException] ab, wie bei [backendArt].
         */
        internal fun kontenArt(wert: String?): KontenArt = when (wert?.trim()?.lowercase()) {
            null, "", "abs" -> KontenArt.ABS
            "eigen" -> KontenArt.EIGEN
            else -> throw IllegalArgumentException("LIBER_KONTEN «$wert» unbekannt: erlaubt sind abs oder eigen")
        }

        /** Ganze Stunden ≥ 0 in ms; fehlt der Wert: [ABS_WARTEN_VORGABE_MS]; Ungültiges: Vorgabe mit Warnung. */
        internal fun absWarten(wert: String?): Long {
            if (wert == null) return ABS_WARTEN_VORGABE_MS
            val h = wert.trim().toLongOrNull()?.takeIf { it in 0..24L * 365 }
            if (h == null) {
                log.warn("LIBER_ABS_WARTEN_H «{}» ungültig (ganze Stunden ≥ 0): 24 h", wert)
                return ABS_WARTEN_VORGABE_MS
            }
            return h * 60 * 60 * 1000
        }

        /** `HH:mm` (24 h); fehlt der Wert: [SCAN_ZEIT_VORGABE]; Ungültiges: Vorgabe mit Warnung. */
        internal fun scanZeit(wert: String?): LocalTime {
            if (wert == null) return SCAN_ZEIT_VORGABE
            return try {
                LocalTime.parse(wert.trim(), DateTimeFormatter.ofPattern("HH:mm"))
            } catch (e: DateTimeParseException) {
                log.warn("LIBER_SCAN_ZEIT «{}» ungültig (HH:mm): Vollscan um {}", wert, SCAN_ZEIT_VORGABE)
                SCAN_ZEIT_VORGABE
            }
        }

        /**
         * Nur absolute `https://`-URLs, `http://` nur für `localhost`/`127.0.0.1`; ohne Zugangsdaten, Query und
         * Fragment. Abschliessende `/` fallen weg. Ungültig = null mit Warnung (der Wert selbst kommt nicht ins Log).
         */
        internal fun absWebUrlPruefen(wert: String?): String? {
            val text = wert?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val uri = try {
                URI(text)
            } catch (e: Exception) {
                null
            }
            val schema = uri?.scheme?.lowercase()
            val host = uri?.host?.lowercase()
            val gueltig = uri != null && uri.isAbsolute && !uri.isOpaque && !host.isNullOrEmpty() &&
                uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
                (schema == "https" || (schema == "http" && host in setOf("localhost", "127.0.0.1")))
            if (!gueltig) {
                LoggerFactory.getLogger("app.liber.server.Einstellungen").warn(
                    "ABS_WEB_URL ungültig (nur https, http nur für localhost; ohne Query und Fragment): kein Knopf «In Audiobookshelf öffnen»",
                )
                return null
            }
            return text.trimEnd('/')
        }
    }
}
