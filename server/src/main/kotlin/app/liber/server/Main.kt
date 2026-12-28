package app.liber.server

import app.liber.server.abs.AbsClient
import app.liber.server.anfrage.Abgleich
import app.liber.server.anfrage.AnfrageDb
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
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path

fun main() {
    val log = LoggerFactory.getLogger("app.liber.server.Main")
    val einst = Einstellungen.ausUmgebung(System.getenv())
    val abs = AbsClient(einst.absUrl, AbsClient.httpClient())
    val anfragen = anfragenOeffnen(einst.stateDir.resolve("liber.db"))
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
    val abgleich = anfragen?.let { Abgleich(it, shelfmark, abs, adminToken) }
    abgleich?.starten()
    val speicher = anfragen?.let { VorschlagSpeicher(it) }
    val vorschlaege = VorschlagDienst(
        shelfmark,
        vorschlagQuellen(einst, shelfmark),
        Aufloeser(shelfmark, speicher ?: FluechtigerAufloesungsCache()),
        abs,
        speicher,
        anfragen,
        einst.vorschlagSprache,
    )
    // Nur lokal erreichbar; Tailscale Serve macht den Rest.
    embeddedServer(Netty, port = einst.port, host = "127.0.0.1") {
        liber(abs, einst, shelfmark, anfragen, abgleich, vorschlaege)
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
