package app.dogear.app

import android.app.Application
import android.os.SystemClock
import android.util.Log
import app.dogear.app.daten.ServerApi
import app.dogear.app.daten.Sitzung
import app.dogear.app.daten.neuerHttpClient
import app.dogear.app.daten.lokal.DogearDb
import app.dogear.app.daten.lokal.dogearDb
import app.dogear.app.daten.sync.FortschrittSpeicher
import app.dogear.app.daten.sync.syncPlanen
import app.dogear.app.hoeren.Schlaftimer
import app.dogear.app.hoeren.WiedergabeVerbindung
import app.dogear.app.hoeren.anWiedergabeBinden
import app.dogear.app.offline.DownloadAblage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Hält die gemeinsamen Instanzen von Hand (kein DI-Framework). */
class App : Application() {
    lateinit var sitzung: Sitzung
        private set
    lateinit var api: ServerApi
        private set
    lateinit var db: DogearDb
        private set

    /** Fortschritt mit lokaler Kopie; offline Gesammeltes reicht der SyncWorker nach. */
    lateinit var fortschritt: FortschrittSpeicher
        private set

    /** Heruntergeladene Bücher; lädt per DownloadWorker. */
    val downloads: DownloadAblage by lazy { DownloadAblage(this, db.downloads()) }

    /** Verbindung zum Wiedergabe-Dienst; verbindet erst beim ersten Gebrauch. */
    val wiedergabe: WiedergabeVerbindung by lazy { WiedergabeVerbindung(this) }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Läuft über Player und Bildschirme hinaus; pausiert über die Wiedergabe-Verbindung. */
    val schlaftimer: Schlaftimer by lazy {
        Schlaftimer(
            uhr = SystemClock::elapsedRealtime,
            scope = appScope,
            aufStopp = wiedergabe::pausieren,
            lautstaerke = wiedergabe::lautstaerke,
            verbunden = { wiedergabe.zustand.value.buchId != null },
        ).also { it.anWiedergabeBinden(appScope, wiedergabe.zustand) }
    }

    /** [syncPlanen] fragt WorkManager blockierend ab: nie auf dem Haupt-Thread. */
    private fun syncImHintergrund() {
        appScope.launch(Dispatchers.IO) {
            try {
                syncPlanen(this@App)
            } catch (e: Exception) {
                Log.w("DogearFortschritt", "Nachreichen nicht eingeplant", e)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        sitzung = Sitzung(this)
        api = ServerApi(neuerHttpClient(), sitzung)
        db = dogearDb(this)
        fortschritt = FortschrittSpeicher(
            server = api,
            staende = db.staende(),
            konto = { sitzung.zustand.first()?.let { "${it.serverUrl}|${it.benutzer}" } },
            uhr = System::currentTimeMillis,
            syncAnstossen = ::syncImHintergrund,
            protokoll = { Log.w("DogearFortschritt", it) },
        )
        appScope.launch {
            try {
                downloads.verwaisteWegraeumen()
            } catch (e: Exception) {
                Log.w("DogearDownload", "Aufräumen verwaister Downloads fehlgeschlagen", e)
            }
        }
        // Abmelden (auch durch ein 401) beendet Ton und Timer; ein Start ohne Sitzung fasst den Dienst nicht an.
        // Start mit Sitzung und jede neue Anmeldung planen das Nachreichen offener Stände ein.
        appScope.launch {
            var angemeldet = false
            sitzung.zustand.collect { z ->
                if (z != null) {
                    if (!angemeldet) syncImHintergrund()
                    angemeldet = true
                } else if (angemeldet) {
                    angemeldet = false
                    schlaftimer.aus()
                    if (wiedergabe.zustand.value.buchId != null) wiedergabe.stoppen()
                }
            }
        }
    }
}
