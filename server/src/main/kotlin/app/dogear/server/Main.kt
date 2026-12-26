package app.dogear.server

import app.dogear.server.abs.AbsClient
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty

fun main() {
    val einst = Einstellungen.ausUmgebung(System.getenv())
    val abs = AbsClient(einst.absUrl, AbsClient.httpClient())
    // Nur lokal erreichbar; Tailscale Serve macht den Rest.
    embeddedServer(Netty, port = einst.port, host = "127.0.0.1") {
        dogear(abs, einst)
    }.start(wait = true)
}
