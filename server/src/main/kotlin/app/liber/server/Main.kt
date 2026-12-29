package app.liber.server

import app.liber.server.abs.AbsClient
import app.liber.server.anfrage.Abgleich
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.abs.AbsKonten
import app.liber.server.backend.Backend
import app.liber.server.backend.AbsIdQuelle
import app.liber.server.backend.AbsItemQuelle
import app.liber.server.backend.BackendArt
import app.liber.server.backend.NativFortschritte
import app.liber.server.backend.hybridBauen
import app.liber.server.backend.Fortschritte
import app.liber.server.bibliothek.Aufrufer
import app.liber.server.bibliothek.BibliothekDb
import app.liber.server.bibliothek.ERSTSCAN_BRAUCHT_TOKEN
import app.liber.server.bibliothek.NativeDienst
import app.liber.server.bibliothek.SchattenVergleich
import app.liber.server.lesen.PubProxy
import app.liber.server.lesen.ReadiumDienst
import app.liber.server.quelle.CoverDb
import app.liber.server.quelle.CoverRegister
import app.liber.server.quelle.ShelfmarkClient
import app.liber.server.quelle.sprachCode
import app.liber.server.quelle.coverSchluessel
import app.liber.server.vorschlag.Aufloeser
import app.liber.server.vorschlag.FluechtigerAufloesungsCache
import app.liber.server.vorschlag.OpenLibraryQuelle
import app.liber.server.vorschlag.ShelfmarkQuelle
import app.liber.server.vorschlag.VorschlagDienst
import app.liber.server.vorschlag.VorschlagQuelle
import app.liber.server.vorschlag.VorschlagSpeicher
import app.liber.server.verwaltung.AbsVerwaltung
import app.liber.server.verwaltung.CoverVorschau
import app.liber.server.verwaltung.RechteCache
import app.liber.server.verwaltung.anbieter.anbieterHttp
import app.liber.server.web.WebSitzungen
import io.ktor.client.HttpClient
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopping
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import kotlin.concurrent.thread

/**
 * HTTP-Clients des Servers; Vorgaben sind die Fabriken des Betriebs, Tests setzen `MockEngine`s ein.
 * [anbieter] dient den eigenen Metadaten-Anbietern (erst ab `nativ`+`eigen` verdrahtet).
 */
data class ServerHttp(
    val abs: HttpClient = AbsClient.httpClient(),
    val shelfmark: HttpClient = ShelfmarkClient.httpClient(),
    val anbieter: HttpClient = anbieterHttp(),
    val coverVorschau: HttpClient = CoverVorschau.httpClient(),
    val openLibrary: HttpClient = OpenLibraryQuelle.httpClient(),
)

/**
 * Alles, was [liber] braucht, aus [serverTeileBauen]. [verwaltung] und [rechte] sind schon nach Betriebsart
 * gefiltert (null = `/api/verwaltung/…` antwortet 503). [nativ] ist die eigene Bibliothek (unter `nativ` oder
 * im Schatten), [readium] der Kindprozess fürs Web-Lesen. Gestartet wird erst mit [starten].
 */
class ServerTeile(
    val einst: Einstellungen,
    val backend: Backend,
    val abs: AbsClient,
    val shelfmark: ShelfmarkClient,
    val anfragen: AnfrageDb?,
    val abgleich: Abgleich?,
    val vorschlaege: VorschlagDienst,
    val webSitzungen: WebSitzungen?,
    val readium: ReadiumDienst?,
    val pubProxy: PubProxy?,
    val verwaltung: AbsVerwaltung?,
    val rechte: RechteCache?,
    val coverVorschau: CoverVorschau,
    val schatten: SchattenVergleich?,
    val nativ: NativeDienst?,
) {
    /** Startet die Hintergrundarbeit wie bis 0.9.0: eigene Bibliothek, Abgleich, `readium`. */
    fun starten() {
        nativ?.starten()
        abgleich?.starten()
        readium?.let { r ->
            Runtime.getRuntime().addShutdownHook(thread(start = false, name = "readium-stoppen") { r.stoppen() })
            // Gleich im Hintergrund starten, damit das erste Buch nicht auf den Start warten muss.
            thread(isDaemon = true, name = "readium-start") { runBlocking { r.basis() } }
        }
    }
}

fun main() {
    val einst = Einstellungen.ausUmgebung(System.getenv())
    val teile = serverTeileBauen(einst, ServerHttp())
    teile.starten()
    // Nur lokal erreichbar; Tailscale Serve macht den Rest.
    embeddedServer(Netty, port = einst.port, host = "127.0.0.1") { liber(teile) }.start(wait = true)
}

/** Hängt die Routen an [teile] an; die eigene Bibliothek endet mit der Anwendung. */
fun Application.liber(teile: ServerTeile) {
    // Der Shutdown-Hook von Ktor stoppt den Server und meldet ApplicationStopping (kein Coroutine-Kontext):
    // Watcher und Zeitplan enden dort, bevor die Datenbank zugeht.
    teile.nativ?.let { nativ -> monitor.subscribe(ApplicationStopping) { nativ.stoppen() } }
    liber(
        teile.backend, teile.einst, teile.shelfmark, teile.anfragen, teile.abgleich, teile.vorschlaege,
        teile.webSitzungen, teile.pubProxy,
        verwaltung = teile.verwaltung, rechte = teile.rechte,
        coverVorschau = teile.coverVorschau, abs = teile.abs, schatten = teile.schatten,
    )
}

/**
 * Baut die Teile des Servers nach [einst] (ohne zu starten): unter `abs` alles über Audiobookshelf samt
 * Verwaltung (und Schatten mit `LIBER_SCHATTEN=1`), unter `nativ` den Hybrid ohne Verwaltung.
 */
internal fun serverTeileBauen(einst: Einstellungen, http: ServerHttp): ServerTeile {
    val log = LoggerFactory.getLogger("app.liber.server.Main")
    val absHttp = http.abs
    val abs = AbsClient(einst.absUrl, absHttp)
    // Verwaltung: Rechte je Aufrufer aus ABS, nie mit dem Admin-Schlüssel.
    val verwaltung = AbsVerwaltung(einst.absUrl, absHttp)
    val rechte = RechteCache(verwaltung)
    // Cover-Vorschau der Treffer: eigener Client ohne automatische Weiterleitungen, nur Anbieter-Hosts.
    val coverVorschau = CoverVorschau(http.coverVorschau)
    if (einst.verwaltungNurLesen) log.info("VERWALTUNG_NUR_LESEN=1: Verwaltung nur lesend (Prüfmodus)")
    val anfragen = anfragenDbPfad(einst.stateDir)?.let { anfragenOeffnen(it) }
    // Lese-Schlüssel (ABS_ADMIN_TOKEN_FILE) nur aus Datei (nie aus dem Repo); fehlt sie, bleibt es beim ABS-Ordner-Watcher.
    val adminToken = einst.absAdminTokenDatei?.let { adminTokenLesen(it) }
    // Der Scanner übernimmt die ABS-Item-IDs (E19): nur lesend, mit dem Admin-Token. Ohne Token läuft kein Scan.
    val absIds: AbsIdQuelle? = adminToken?.let { AbsItemQuelle(abs, it) }
    val istAdmin: suspend (String) -> Boolean = { token -> rechte.von(token).admin }
    // Eigene Bibliothek nur unter `nativ` oder im Schatten (LIBER_SCHATTEN=1), und nur mit liber.db.
    val nativ = nativOeffnen(einst, anfragen, istAdmin, absIds)
    // Bibliothek, Fortschritt und Anmeldung der Routen: die eigene Bibliothek (Vorgabe) oder Audiobookshelf (`abs`).
    // Unter `nativ` als Hybrid (E19): ABS-Admins lesen aus der eigenen Bibliothek, Fortschritt über ABS (lokal
    // für Bücher ohne ABS-Gegenstück); alle anderen Konten bekommen je Anfrage den ABS-Weg.
    // Ohne Admin-Token oder solange `buch` leer ist, auch Admins über ABS (Fix-Welle C, I3).
    val backend = hybridBauen(
        backendBauen(einst, abs, nativ) { dienst -> NativFortschritte(abs, dienst.db) },
        abs, einst, istAdmin, nativBereitFuer(absIds != null, nativ?.db),
    )
    // Unter `nativ` keine Verwaltung: `/api/verwaltung/…` antwortet 503 (Etappe 1: Verwaltung bleibt ABS).
    val mitVerwaltung = backend.art == BackendArt.ABS
    if (!mitVerwaltung) {
        log.warn("LIBER_BACKEND=nativ: Hybrid (Anmeldung und Fortschritt über ABS, keine Verwaltung; Nicht-Admins über ABS)")
    }
    // Schattenbericht nur mit eigener Bibliothek und Verwaltung (also unter `abs` mit LIBER_SCHATTEN=1).
    val schatten = nativ?.takeIf { mitVerwaltung }?.let { SchattenVergleich(abs, it.db, it.wurzeln, it.scanner, it.extraktion.audio) }
    // Cover-IDs überstehen Neustarts: stabiler Schlüssel aus STATE_DIR, Zuordnung in der Datenbank.
    val cover = CoverRegister(coverSchluessel(einst.stateDir), anfragen?.let { CoverDb(it) })
    // Angebote ohne eigene Sprachangabe gelten als in der Vorschlagssprache gesucht (ger → de).
    val shelfmark = ShelfmarkClient(
        einst.shelfmarkUrl,
        http.shelfmark,
        cover = cover,
        standardSprache = sprachCode(einst.vorschlagSprache),
    )
    // Der Abgleich läuft im Hintergrund im Namen des Admin-Kontos (Scan nach «fertig»).
    val hintergrund = adminToken?.let { Aufrufer(it, backend.konten::ich) }
    val abgleich = anfragen?.let { Abgleich(it, shelfmark, backend.bibliothek, hintergrund, idTauglich = idTauglichFuer(backend.art, nativ?.db)) }
    val speicher = anfragen?.let { VorschlagSpeicher(it) }
    val vorschlaege = VorschlagDienst(
        shelfmark,
        vorschlagQuellen(einst, shelfmark, http.openLibrary),
        Aufloeser(shelfmark, speicher ?: FluechtigerAufloesungsCache()),
        backend.bibliothek,
        backend.fortschritte,
        speicher,
        anfragen,
        einst.vorschlagSprache,
    )
    // Web-Sitzungen liegen in derselben Datenbank; ohne sie bleibt nur die App (Bearer).
    val webSitzungen = anfragen?.let { WebSitzungen(it) }
    // Web-Oberfläche nur mit einem Build samt index.html; sonst bleibt `/` 404 und die API läuft weiter.
    when {
        einst.webDir == null -> log.info("LIBER_WEB_DIR nicht gesetzt: keine Web-Oberfläche")
        !Files.isRegularFile(einst.webDir.resolve("index.html")) ->
            log.warn("LIBER_WEB_DIR {} enthält keine index.html: keine Web-Oberfläche", einst.webDir)
        else -> log.info("Web-Oberfläche aus {}", einst.webDir)
    }
    // EPUB/PDF fürs Web: readium als Kindprozess, nur 127.0.0.1, nur MEDIEN_DIR; beim Beenden mit stoppen.
    val readium = einst.readium?.let { ReadiumDienst(it, einst.medienDir) }
    if (readium == null) log.info("READIUM nicht gesetzt: kein Lesen von EPUB/PDF im Browser")
    return ServerTeile(
        einst = einst,
        backend = backend,
        abs = abs,
        shelfmark = shelfmark,
        anfragen = anfragen,
        abgleich = abgleich,
        vorschlaege = vorschlaege,
        webSitzungen = webSitzungen,
        readium = readium,
        pubProxy = readium?.let { PubProxy(it) },
        verwaltung = verwaltung.takeIf { mitVerwaltung },
        rechte = rechte.takeIf { mitVerwaltung },
        coverVorschau = coverVorschau,
        schatten = schatten,
        nativ = nativ,
    )
}

/**
 * Die eigene Bibliothek, wenn sie gebraucht wird (`LIBER_BACKEND=nativ` oder `LIBER_SCHATTEN=1`) und `liber.db`
 * offen ist; sonst null. Unter `nativ` bricht eine unzulässige Wurzel den Start ab, im Schatten wird sie nur
 * geloggt, damit der Betrieb über ABS weiterläuft.
 */
internal fun nativOeffnen(
    einst: Einstellungen,
    anfragen: AnfrageDb?,
    istAdmin: suspend (String) -> Boolean,
    absIds: AbsIdQuelle? = null,
): NativeDienst? {
    if (einst.backend != BackendArt.NATIV && !einst.schatten) return null
    val log = LoggerFactory.getLogger("app.liber.server.Main")
    if (anfragen == null) {
        log.error("Eigene Bibliothek braucht liber.db, die nicht offen ist")
        return null
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Ohne Admin-Token keine ID-Übernahme: dann kein Scan, damit `buch` nicht mit eigenen IDs gefüllt wird
    // (Review 19b, I1; auch im Schatten, denn dieselbe liber.db dient später unter `nativ`).
    val gesperrt = if (absIds == null) ERSTSCAN_BRAUCHT_TOKEN else null
    if (gesperrt != null) log.error("ABS_ADMIN_TOKEN_FILE fehlt oder ist unlesbar: eigene Bibliothek ohne Scan, nur Lesen")
    return try {
        NativeDienst(BibliothekDb(anfragen), einst, scope, istAdmin, absIds = absIds, scanGesperrt = gesperrt)
    } catch (e: Exception) {
        log.error("Eigene Bibliothek nicht nutzbar: {}", e.toString())
        scope.cancel()
        if (einst.backend == BackendArt.NATIV) throw e
        null
    }
}

/**
 * Bibliothek, Fortschritt und Anmeldung nach `LIBER_BACKEND`: unter `abs` alles über Audiobookshelf wie bis 0.8.0;
 * unter `nativ` Anmeldung über ABS, Bibliothek aus [nativ] und Fortschritt aus [fortschritte] (Vorgabe: der
 * Platzhalter [NativeDienst.fortschritte] ohne Fortschritt; `main` setzt [NativFortschritte] ein und macht
 * daraus mit [hybridBauen] den Hybrid, E19).
 */
internal fun backendBauen(
    einst: Einstellungen,
    abs: AbsClient,
    nativ: NativeDienst?,
    fortschritte: (NativeDienst) -> Fortschritte = { it.fortschritte },
): Backend = when (einst.backend) {
    BackendArt.ABS -> Backend.abs(abs, einst)
    BackendArt.NATIV -> {
        val dienst = nativ ?: throw IllegalStateException("LIBER_BACKEND=nativ braucht liber.db")
        Backend(BackendArt.NATIV, AbsKonten(abs), dienst.bibliothek, fortschritte(dienst))
    }
}

/**
 * Ob die eigene Bibliothek Admins bedienen kann (Hybrid-Weiche, I3): nur mit Admin-Token ([mitToken], sonst kein
 * Scan und keine ID-Übernahme) und erst, wenn ein erster vollständiger Vollscan durchlief (nicht schon beim ersten
 * Buch, sonst sähe ein Admin während des Erstscans eine halbe Bibliothek).
 */
internal fun nativBereitFuer(mitToken: Boolean, db: BibliothekDb?): suspend () -> Boolean = {
    mitToken && db != null && withContext(Dispatchers.IO) { db.erstscanFertig() }
}

/**
 * Welche Buch-IDs der Abgleich in Anfragen speichern darf (Fix-Welle C, I2): unter `nativ` keine eigene ID, die
 * ABS nicht kennt (`abs_id_offen`), denn Nicht-Admins lesen über ABS und fänden das Buch sonst nicht. IDs, die
 * nicht in `buch` stehen, kommen vom ABS-Weg und passen immer. Unter `abs` (oder ohne [db]) passt jede.
 */
internal fun idTauglichFuer(art: BackendArt, db: BibliothekDb?): (String) -> Boolean {
    if (art != BackendArt.NATIV || db == null) return { true }
    return { id -> db.zeile(id)?.absIdOffen != true }
}

/** Höchstens so gross darf eine Geheimdatei (`ABS_ADMIN_TOKEN_FILE`, `LIBER_ERSTER_ADMIN_DATEI`) sein. */
internal const val MAX_TOKEN_BYTES = 4096L

/** Von systemd verwaltete Credentials liegen hier; ihre Rechte setzt systemd selbst (E24). */
private val RUN_CREDENTIALS: Path = Path.of("/run/credentials")

/**
 * Liest den Lese-Schlüssel aus `ABS_ADMIN_TOKEN_FILE` (ein ABS-Token, nur für den ID-Abgleich; Env-Name bleibt).
 * Regeln wie [geheimDateiLesen].
 */
internal fun adminTokenLesen(datei: Path): String? = geheimDateiLesen(datei, "ABS_ADMIN_TOKEN_FILE")

/**
 * Liest eine Geheimdatei: getrimmt, höchstens [MAX_TOKEN_BYTES]; leer, zu gross oder unlesbar = null (mit Warnung,
 * die [name] nennt, nie den Inhalt). Ist die Datei für Gruppe oder alle lesbar, warnt es (der Inhalt bleibt gültig),
 * ausser sie liegt unter [credentialsDir] (`$CREDENTIALS_DIRECTORY`) oder `/run/credentials/` (E24).
 */
internal fun geheimDateiLesen(
    datei: Path,
    name: String,
    log: Logger = LoggerFactory.getLogger("app.liber.server.Main"),
    credentialsDir: String? = System.getenv("CREDENTIALS_DIRECTORY"),
): String? =
    try {
        val groesse = Files.size(datei)
        if (groesse > MAX_TOKEN_BYTES) {
            log.warn("{} ist {} Bytes gross (höchstens {}): ignoriert", name, groesse, MAX_TOKEN_BYTES)
            null
        } else {
            if (geheimDateiWarnen(datei, credentialsDir)) {
                val rechte = runCatching { Files.getPosixFilePermissions(datei) }.getOrNull().orEmpty()
                if (rechte.any { it == PosixFilePermission.GROUP_READ || it == PosixFilePermission.OTHERS_READ }) {
                    log.warn("{} ist für Gruppe oder alle lesbar: chmod 600 setzen", name)
                }
            }
            Files.readString(datei).trim().takeIf { it.isNotEmpty() }
                ?: null.also { log.warn("{} ist leer", name) }
        }
    } catch (e: Exception) {
        // Die Meldung eines Dateifehlers nennt höchstens den Pfad, nie den Inhalt.
        log.warn("{} nicht lesbar: {}", name, e.message)
        null
    }

/**
 * true, wenn für [datei] die Rechte-Warnung gilt: nicht unter [credentialsDir] und nicht unter `/run/credentials/`.
 * Verglichen werden ganze Pfad-Bestandteile (`/run/credentialsx` liegt nicht darunter).
 */
internal fun geheimDateiWarnen(datei: Path, credentialsDir: String?): Boolean {
    val p = datei.toAbsolutePath().normalize()
    val geschuetzt = listOfNotNull(RUN_CREDENTIALS, credentialsDir?.takeIf { it.isNotBlank() }?.let { Path.of(it) })
    return geschuetzt.none { p.startsWith(it.toAbsolutePath().normalize()) }
}

/** Öffnet die Anfrage-Datenbank; null (mit Log) statt Absturz, damit Lesen und Hören weiterlaufen. */
internal fun anfragenOeffnen(pfad: Path): AnfrageDb? =
    try {
        AnfrageDb(pfad)
    } catch (e: Exception) {
        LoggerFactory.getLogger("app.liber.server.Main").error("Anfrage-Datenbank nicht nutzbar ({}): {}", pfad, e.message)
        null
    }

/** Quellen für «Beliebt in <Genre>» aus `VORSCHLAG_QUELLEN`, in dieser Rangfolge; Unbekanntes wird geloggt und übersprungen. */
internal fun vorschlagQuellen(
    einst: Einstellungen,
    shelfmark: ShelfmarkClient,
    olHttp: HttpClient = OpenLibraryQuelle.httpClient(),
): List<VorschlagQuelle> {
    val log = LoggerFactory.getLogger("app.liber.server.Main")
    return einst.vorschlagQuellen.mapNotNull { name ->
        when (name.lowercase()) {
            "openlibrary" -> OpenLibraryQuelle(einst.openLibraryUrl, olHttp)
            "shelfmark" -> ShelfmarkQuelle(shelfmark)
            else -> {
                log.warn("Unbekannte Vorschlagsquelle «{}» in VORSCHLAG_QUELLEN übersprungen", name)
                null
            }
        }
    }.distinctBy { it.name }
}

/**
 * Pfad der Anfragen-DB `liber.db` in [stateDir]. Gibt es sie noch nicht, aber eine `dogear.db` aus der
 * Zeit vor der Umbenennung (bis 0.6.0), wird diese übernommen: erst `-wal` und `-shm`, zuletzt die
 * Hauptdatei, jeweils atomar im selben Ordner. Bricht der Umzug ab, macht ihn der nächste Start fertig,
 * denn solange `liber.db` fehlt, gilt die alte Datei weiter als Quelle. null = Umzug gescheitert.
 */
internal fun anfragenDbPfad(stateDir: Path): Path? {
    val neu = stateDir.resolve("liber.db")
    val alt = stateDir.resolve("dogear.db")
    if (Files.exists(neu) || !Files.exists(alt)) return neu
    try {
        for (endung in listOf("-wal", "-shm")) {
            val quelle = stateDir.resolve("dogear.db$endung")
            if (Files.exists(quelle)) {
                Files.move(quelle, stateDir.resolve("liber.db$endung"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }
        }
        Files.move(alt, neu, StandardCopyOption.ATOMIC_MOVE)
        LoggerFactory.getLogger("app.liber.server.Main").info("Alte Datenbank {} als {} übernommen", alt, neu)
    } catch (e: Exception) {
        // Keine leere liber.db anlegen, sonst wäre die alte Datei für immer verdeckt: Anfragen fallen bis
        // zum nächsten Start aus, Lesen und Hören laufen weiter.
        LoggerFactory.getLogger("app.liber.server.Main").error("Alte Datenbank {} nicht übernommen: {}", alt, e.message)
        return null
    }
    return neu
}
