package app.liber.server

import app.liber.server.abs.AbsClient
import app.liber.server.anfrage.Abgleich
import app.liber.server.anfrage.AnfrageDb
import app.liber.server.backend.Backend
import app.liber.server.bibliothek.Aufrufer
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
import app.liber.server.web.WebSitzungen
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.concurrent.thread

fun main() {
    val log = LoggerFactory.getLogger("app.liber.server.Main")
    val einst = Einstellungen.ausUmgebung(System.getenv())
    val absHttp = AbsClient.httpClient()
    val abs = AbsClient(einst.absUrl, absHttp)
    // Bibliothek, Fortschritt und Anmeldung der Routen: vorerst über Audiobookshelf.
    val backend = Backend.abs(abs, einst)
    // Verwaltung: Rechte je Aufrufer aus ABS, nie mit dem Admin-Schlüssel.
    val verwaltung = AbsVerwaltung(einst.absUrl, absHttp)
    val rechte = RechteCache(verwaltung)
    // Cover-Vorschau der Treffer: eigener Client ohne automatische Weiterleitungen, nur Anbieter-Hosts.
    val coverVorschau = CoverVorschau(CoverVorschau.httpClient())
    if (einst.verwaltungNurLesen) log.info("VERWALTUNG_NUR_LESEN=1: Verwaltung nur lesend (Prüfmodus)")
    val anfragen = anfragenDbPfad(einst.stateDir)?.let { anfragenOeffnen(it) }
    // Cover-IDs überstehen Neustarts: stabiler Schlüssel aus STATE_DIR, Zuordnung in der Datenbank.
    val cover = CoverRegister(coverSchluessel(einst.stateDir), anfragen?.let { CoverDb(it) })
    // Angebote ohne eigene Sprachangabe gelten als in der Vorschlagssprache gesucht (ger → de).
    val shelfmark = ShelfmarkClient(
        einst.shelfmarkUrl,
        ShelfmarkClient.httpClient(),
        cover = cover,
        standardSprache = sprachCode(einst.vorschlagSprache),
    )
    // Admin-Token nur aus Datei (nie aus dem Repo); fehlt sie, bleibt es beim ABS-Ordner-Watcher.
    val adminToken = einst.absAdminTokenDatei?.let { datei ->
        runCatching { Files.readString(datei).trim().takeIf { it.isNotEmpty() } }
            .onFailure { log.warn("ABS_ADMIN_TOKEN_FILE nicht lesbar: {}", it.message) }
            .getOrNull()
    }
    // Der Abgleich läuft im Hintergrund im Namen des Admin-Kontos (Scan nach «fertig»).
    val hintergrund = adminToken?.let { Aufrufer(it, backend.konten::ich) }
    val abgleich = anfragen?.let { Abgleich(it, shelfmark, backend.bibliothek, hintergrund) }
    abgleich?.starten()
    val speicher = anfragen?.let { VorschlagSpeicher(it) }
    val vorschlaege = VorschlagDienst(
        shelfmark,
        vorschlagQuellen(einst, shelfmark),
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
    if (readium == null) {
        log.info("READIUM nicht gesetzt: kein Lesen von EPUB/PDF im Browser")
    } else {
        Runtime.getRuntime().addShutdownHook(thread(start = false, name = "readium-stoppen") { readium.stoppen() })
        // Gleich im Hintergrund starten, damit das erste Buch nicht auf den Start warten muss.
        thread(isDaemon = true, name = "readium-start") { runBlocking { readium.basis() } }
    }
    // Nur lokal erreichbar; Tailscale Serve macht den Rest.
    embeddedServer(Netty, port = einst.port, host = "127.0.0.1") {
        liber(
            backend, einst, shelfmark, anfragen, abgleich, vorschlaege, webSitzungen, readium?.let { PubProxy(it) },
            verwaltung = verwaltung, rechte = rechte, coverVorschau = coverVorschau, abs = abs,
        )
    }.start(wait = true)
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
internal fun vorschlagQuellen(einst: Einstellungen, shelfmark: ShelfmarkClient): List<VorschlagQuelle> {
    val log = LoggerFactory.getLogger("app.liber.server.Main")
    val olHttp by lazy { OpenLibraryQuelle.httpClient() }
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
