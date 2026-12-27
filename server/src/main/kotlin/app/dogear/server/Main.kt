package app.dogear.server

import app.dogear.server.abs.AbsClient
import app.dogear.server.anfrage.Abgleich
import app.dogear.server.anfrage.AnfrageDb
import app.dogear.server.quelle.ShelfmarkClient
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path

fun main() {
    val log = LoggerFactory.getLogger("app.dogear.server.Main")
    val einst = Einstellungen.ausUmgebung(System.getenv())
    val abs = AbsClient(einst.absUrl, AbsClient.httpClient())
    val shelfmark = ShelfmarkClient(einst.shelfmarkUrl, ShelfmarkClient.httpClient())
    val anfragen = anfragenOeffnen(einst.stateDir.resolve("dogear.db"))
    // Admin-Token nur aus Datei (nie aus dem Repo); fehlt sie, bleibt es beim ABS-Ordner-Watcher.
    val adminToken = einst.absAdminTokenDatei?.let { datei ->
        runCatching { Files.readString(datei).trim().takeIf { it.isNotEmpty() } }
            .onFailure { log.warn("ABS_ADMIN_TOKEN_FILE nicht lesbar: {}", it.message) }
            .getOrNull()
    }
    val abgleich = anfragen?.let { Abgleich(it, shelfmark, abs, adminToken) }
    abgleich?.starten()
    // Nur lokal erreichbar; Tailscale Serve macht den Rest.
    embeddedServer(Netty, port = einst.port, host = "127.0.0.1") {
        dogear(abs, einst, shelfmark, anfragen, abgleich)
    }.start(wait = true)
}

/** Öffnet die Anfrage-Datenbank; null (mit Log) statt Absturz, damit Lesen und Hören weiterlaufen. */
internal fun anfragenOeffnen(pfad: Path): AnfrageDb? =
    try {
        AnfrageDb(pfad)
    } catch (e: Exception) {
        LoggerFactory.getLogger("app.dogear.server.Main").error("Anfrage-Datenbank nicht nutzbar ({}): {}", pfad, e.message)
        null
    }
