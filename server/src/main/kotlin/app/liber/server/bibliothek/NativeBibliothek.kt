package app.liber.server.bibliothek

import app.liber.server.Durchreiche
import app.liber.server.backend.AdminZugang
import app.liber.server.backend.Bibliothek
import app.liber.server.backend.KeinZugriff
import app.liber.server.backend.NichtGefunden
import app.liber.server.backend.NichtVerfuegbar
import app.liber.server.backend.Zugang
import app.liber.server.bibliothek.scan.Scanner
import app.liber.server.bild.UngueltigesBild
import app.liber.server.lesen.PfadVerboten
import app.liber.server.lokalAusliefern
import app.liber.server.verwaltung.KEINE_BERECHTIGUNG
import app.liber.shared.HoerbuchInhalt
import app.liber.shared.Kapitel
import app.liber.shared.Spur
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.response.header
import io.ktor.server.response.respond
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Path

/** Höchstens so viele Treffer holt die Suche aus dem Index. */
private const val MAX_TREFFER = 200

/** Breite der ausgelieferten Cover-Vorschau (Ruling 16). */
private const val COVER_BREITE = 400

internal const val NUR_ADMINS = "Eigene Bibliothek im Probebetrieb nur für Admins"

/**
 * E18: Im Probebetrieb (Etappe 1) sieht die eigene Bibliothek nur, wer in ABS Admin ist. Erst das Token
 * ([Aufrufer.ich], sonst 401), dann das Recht ([KeinZugriff], 403). Rechte je Benutzer kommen in Etappe 2.
 */
internal suspend fun Aufrufer.nurAdmin(istAdmin: suspend (String) -> Boolean) {
    ich()
    if (!istAdmin(token)) throw KeinZugriff(NUR_ADMINS)
}

/**
 * Die eigene Bibliothek: Bücher aus der [BibliothekDb], Dateien nur von den gespeicherten Pfaden unter den
 * [wurzeln] (real aufgelöst, kein Symlink hinaus), Cover aus der [CoverAblage]. Jede Methode prüft zuerst über
 * [zugang], ob der Aufrufer lesen darf; die Routen prüfen nur, ob ein Token da ist. Mit [AdminZugang] (Hybrid,
 * E18) nur ABS-Admins und kein Löschen (503); mit `KontoZugang` (eigene Konten) jedes aktive Konto, Löschen mit
 * Recht `loeschen` samt Dateien (Entscheid 16). Ohne [scanner] kein Scan.
 */
class NativeBibliothek(
    private val db: BibliothekDb,
    private val wurzeln: List<Wurzel>,
    private val cover: CoverAblage,
    private val scanner: Scanner?,
    private val zugang: Zugang,
) : Bibliothek {

    /** Hybrid wie in Etappe 1: [istAdmin] true = das Token gehört einem ABS-Admin (z. B. `RechteCache.von(token).admin`). */
    constructor(
        db: BibliothekDb,
        wurzeln: List<Wurzel>,
        cover: CoverAblage,
        scanner: Scanner?,
        istAdmin: suspend (token: String) -> Boolean,
    ) : this(db, wurzeln, cover, scanner, AdminZugang(istAdmin) as Zugang)

    private val log = LoggerFactory.getLogger(NativeBibliothek::class.java)

    /** Für angestossene Scans: lebt so lange wie der Server, ein Fehlschlag reisst nichts mit. */
    private val scanScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** true, bis [scansBeenden] lief. */
    internal val scansAktiv: Boolean get() = scanScope.isActive

    /** Bricht angestossene Scans ab (beim Beenden des Dienstes, [NativeDienst.stoppen]). */
    internal fun scansBeenden() = scanScope.cancel()

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private suspend fun zeile(a: Aufrufer, id: String): BuchZeile {
        zugang.lesen(a)
        return io { db.zeile(id) } ?: throw NichtGefunden()
    }

    override suspend fun buecher(a: Aufrufer): List<Buch> {
        zugang.lesen(a)
        return io { db.alle() }
    }

    override suspend fun buch(a: Aufrufer, id: String): Buch = zeile(a, id).buch

    override suspend fun suchen(a: Aufrufer, q: String): List<Buch> {
        zugang.lesen(a)
        val ausdruck = suchausdruck(q) ?: return emptyList()
        return io {
            val ids = db.suchen(ausdruck, MAX_TREFFER)
            if (ids.isEmpty()) return@io emptyList()
            val nachId = db.alle().associateBy { it.id }
            ids.mapNotNull { nachId[it] }
        }
    }

    override suspend fun hoerbuch(a: Aufrufer, id: String): HoerbuchInhalt {
        val z = zeile(a, id)
        val (spuren, kapitel) = io { db.spuren(id) to db.kapitel(id) }
        if (spuren.isEmpty()) throw NichtGefunden("Kein Hörbuch")
        val liste = spuren.map { Spur(index = it.idx, start = it.start, dauer = it.dauer, mime = it.mime) }
        // Wie AbsClient.hoerbuch: ohne Kapitel ist jede Spur ein Kapitel, Titel = Dateiname ohne Endung.
        val kap = if (kapitel.isNotEmpty()) {
            kapitel.mapIndexed { i, k -> Kapitel(i, k.titel, k.start, k.ende) }
        } else {
            spuren.mapIndexed { i, s ->
                Kapitel(i, s.datei.substringAfterLast('/').substringBeforeLast('.'), s.start, s.start + s.dauer)
            }
        }
        return HoerbuchInhalt(buchId = id, dauer = z.buch.dauer ?: liste.sumOf { it.dauer }, kapitel = kap, spuren = liste)
    }

    override suspend fun dateipfad(a: Aufrufer, id: String): Path {
        val z = zeile(a, id)
        val ebook = io { db.dateien(id) }.firstOrNull { it.art == "ebook" } ?: throw NichtGefunden("Kein E-Book")
        return io { geprueft(z, ebook.relPfad) }
    }

    override suspend fun coverAusliefern(a: Aufrufer, id: String, call: ApplicationCall) {
        val z = zeile(a, id)
        val datei = z.cover ?: throw NichtGefunden("Kein Cover")
        val hash = z.coverHash ?: throw NichtGefunden("Kein Cover")
        val etag = "\"${hash.take(16)}-$COVER_BREITE\""
        val bekannt = call.request.header(HttpHeaders.IfNoneMatch)?.split(',')?.map { it.trim() }.orEmpty()
        if (etag in bekannt || "*" in bekannt) {
            call.response.header(HttpHeaders.ETag, etag)
            return call.respond(HttpStatusCode.NotModified)
        }
        val vorschau = try {
            // Real aufgelöst: lokalAusliefern verlangt einen realen Pfad.
            io { cover.vorschau(id, CoverInfo(datei, hash), COVER_BREITE).toRealPath() }
        } catch (e: UngueltigesBild) {
            throw NichtGefunden("Kein Cover") // Original fehlt oder ist kaputt
        } catch (e: IllegalArgumentException) {
            throw NichtGefunden("Kein Cover") // gespeicherter Dateiname oder Hash ungültig
        } catch (e: FileSystemException) {
            throw NichtGefunden("Kein Cover") // Cache nicht les- oder schreibbar: kein 502 «Audiobookshelf»
        }
        call.response.header(HttpHeaders.CacheControl, "max-age=86400")
        call.lokalAusliefern(vorschau, ContentType.Image.JPEG, Durchreiche.BILD, etag = etag)
    }

    override suspend fun dateiAusliefern(a: Aufrufer, id: String, call: ApplicationCall) {
        val pfad = dateipfad(a, id)
        call.lokalAusliefern(pfad, buchTyp(pfad), Durchreiche.BUCH)
    }

    override suspend fun spurAusliefern(a: Aufrufer, id: String, index: Int, call: ApplicationCall) {
        val z = zeile(a, id)
        val spur = io { db.spuren(id) }.firstOrNull { it.idx == index } ?: throw NichtGefunden("Keine Spur $index")
        val pfad = io { geprueft(z, spur.datei) }
        val typ = runCatching { ContentType.parse(spur.mime) }.getOrDefault(ContentType.Application.OctetStream)
        call.lokalAusliefern(pfad, typ, Durchreiche.AUDIO)
    }

    /**
     * Ohne Recht `loeschen` false (403). Im Hybrid ([AdminZugang]) 503 «Im Probebetrieb nicht verfügbar». Sonst
     * (Entscheid 16): Buch real geprüft in den Papierkorb verschieben ([inPapierkorb]; scheitert das, ist nichts
     * verändert), dann Zeile samt Fortschritt und Cover entfernen, zuletzt den Papierkorb-Eintrag leeren (ein Fehler
     * dort nur WARN, den Rest räumt der nächste Start auf). Scheitert das Löschen der Zeile, kommt das Buch aus dem
     * Papierkorb zurück und der Fehler geht weiter; ein Fehler beim Cover ist nur WARN.
     */
    override suspend fun loeschen(a: Aufrufer, id: String): Boolean {
        zugang.lesen(a)
        if (!zugang.rechte(a).loeschen) return false
        if (zugang is AdminZugang) throw NichtVerfuegbar("Im Probebetrieb nicht verfügbar")
        val z = io { db.zeile(id) } ?: throw NichtGefunden()
        val wurzel = wurzeln.firstOrNull { it.id == z.wurzelId } ?: throw NichtGefunden("Wurzel fehlt")
        io {
            val v = verschieben(wurzel.pfad, wurzel.pfad.resolve(z.buch.relPfad), id)
            val eintrag = v.nach
            try {
                db.buchLoeschen(id)
            } catch (e: Exception) {
                // Die Zeile bleibt: das Buch kommt an seinen Ort zurück, sonst stünde es als fehlend da.
                zurueckVerschieben(v)
                throw e
            }
            try {
                cover.entfernen(id)
            } catch (e: Exception) {
                // Die Zeile ist schon weg: Zurückholen liesse das Buch beim nächsten Scan ohne Fortschritt neu erscheinen.
                log.warn("Löschen: Cover von {} nicht entfernt: {}", id, e.toString())
            }
            try {
                papierkorbLeeren(eintrag)
            } catch (e: Exception) {
                log.warn("Löschen: Papierkorb-Eintrag {} nicht geleert: {}", eintrag, e.toString())
            }
        }
        return true
    }

    override suspend fun scanAnstossen(a: Aufrufer) {
        zugang.lesen(a)
        if (!zugang.rechte(a).admin) throw KeinZugriff(KEINE_BERECHTIGUNG)
        val s = scanner ?: throw NichtVerfuegbar("Scan gerade nicht verfügbar")
        s.anstossen(scanScope)
    }

    /**
     * Realer Pfad der Datei [datei] (relativ zum Buch) von [z]: bei einer Einzeldatei der Buchpfad selbst,
     * sonst `<wurzel>/<relpfad>/<datei>`. Muss als reguläre Datei real unter der realen Wurzel liegen,
     * sonst [PfadVerboten] (auch für `..` und Symlinks hinaus); fehlt sie, [NichtGefunden].
     */
    private fun geprueft(z: BuchZeile, datei: String): Path {
        val wurzel = wurzeln.firstOrNull { it.id == z.wurzelId } ?: throw NichtGefunden("Wurzel fehlt")
        val buchPfad = wurzel.pfad.resolve(z.buch.relPfad)
        val roh = if (z.istDatei) buchPfad else buchPfad.resolve(datei)
        return try {
            val realeWurzel = wurzel.pfad.toRealPath()
            val real = roh.toRealPath()
            if (!real.startsWith(realeWurzel) || real == realeWurzel) throw PfadVerboten()
            if (!Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) throw NichtGefunden("Keine Datei")
            real
        } catch (e: NoSuchFileException) {
            throw NichtGefunden("Datei fehlt")
        } catch (e: NotDirectoryException) {
            throw NichtGefunden("Datei fehlt")
        } catch (e: FileSystemException) {
            // Kein Zugriff, Symlink-Schleife u. ä.: verweigert, nie die globale 502 «Audiobookshelf antwortet nicht».
            throw PfadVerboten()
        }
    }

    companion object {
        /** MIME der E-Book-Datei nach Endung. */
        internal fun buchTyp(pfad: Path): ContentType =
            when (pfad.fileName.toString().substringAfterLast('.', "").lowercase()) {
                "epub" -> ContentType.parse("application/epub+zip")
                "pdf" -> ContentType.Application.Pdf
                "cbz" -> ContentType.parse("application/vnd.comicbook+zip")
                "cbr" -> ContentType.parse("application/vnd.comicbook-rar")
                else -> ContentType.Application.OctetStream
            }
    }
}
