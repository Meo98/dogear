package app.liber.app

import android.app.Application
import android.os.Build
import android.os.SystemClock
import android.util.Log
import app.liber.app.daten.ServerApi
import app.liber.app.daten.Uhrversatz
import app.liber.app.daten.Sitzung
import app.liber.app.daten.neuerHttpClient
import app.liber.app.daten.lokal.LiberDb
import app.liber.app.daten.lokal.liberDb
import app.liber.app.daten.sync.FortschrittSpeicher
import app.liber.app.daten.sync.syncPlanen
import app.liber.app.hoeren.Schlaftimer
import app.liber.app.hoeren.WiedergabeVerbindung
import app.liber.app.hoeren.anWiedergabeBinden
import app.liber.app.offline.DownloadAblage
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

    /** Uhrversatz je Server, nur im Speicher; ServerApi merkt ihn, der Fortschritts-Abgleich rechnet ihn ein. */
    private val uhrversatz = Uhrversatz()
    lateinit var db: LiberDb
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

    /**
     * Abmelden aus dem Menü (und «Abmelden» bei diesem Gerät): erst den Token beim Server widerrufen, dann lokal.
     * Läuft im App-Scope, damit ein Bildschirmwechsel währenddessen das lokale Abmelden nicht abbricht.
     */
    fun abmelden() {
        appScope.launch { app.liber.app.daten.abmelden(api, sitzung) }
    }

    /** User-Agent der Anmeldung: so heisst dieses Gerät in der Geräteliste (Entscheid 4). */
    private fun geraetName(): String =
        "Liber-App ${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE}; ${Build.MANUFACTURER} ${Build.MODEL})"

    /** [syncPlanen] fragt WorkManager blockierend ab: nie auf dem Haupt-Thread. */
    private fun syncImHintergrund() {
        appScope.launch(Dispatchers.IO) {
            try {
                syncPlanen(this@App)
            } catch (e: Exception) {
                Log.w("LiberFortschritt", "Nachreichen nicht eingeplant", e)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        sitzung = Sitzung(this)
        api = ServerApi(neuerHttpClient(), sitzung, uhrversatz, geraetName = geraetName())
        db = liberDb(this)
        fortschritt = FortschrittSpeicher(
            server = api,
            staende = db.staende(),
            konto = { sitzung.zustand.first()?.let { "${it.serverUrl}|${it.benutzer}" } },
            uhr = System::currentTimeMillis,
            syncAnstossen = ::syncImHintergrund,
            protokoll = { Log.w("LiberFortschritt", it) },
            // Konto = "<serverUrl>|<benutzer>" (siehe konto oben).
            versatzMs = { k -> uhrversatz.ms(k.substringBefore('|')) },
        )
        appScope.launch {
            try {
                downloads.verwaisteWegraeumen()
            } catch (e: Exception) {
                Log.w("LiberDownload", "Aufräumen verwaister Downloads fehlgeschlagen", e)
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
