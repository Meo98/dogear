package app.dogear.app

import android.app.Application
import android.os.SystemClock
import app.dogear.app.daten.ServerApi
import app.dogear.app.daten.Sitzung
import app.dogear.app.daten.neuerHttpClient
import app.dogear.app.hoeren.Schlaftimer
import app.dogear.app.hoeren.WiedergabeVerbindung
import app.dogear.app.hoeren.anWiedergabeBinden
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Hält die gemeinsamen Instanzen von Hand (kein DI-Framework). */
class App : Application() {
    lateinit var sitzung: Sitzung
        private set
    lateinit var api: ServerApi
        private set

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

    override fun onCreate() {
        super.onCreate()
        sitzung = Sitzung(this)
        api = ServerApi(neuerHttpClient(), sitzung)
        // Abmelden (auch durch ein 401) beendet Ton und Timer; ein Start ohne Sitzung fasst den Dienst nicht an.
        appScope.launch {
            var angemeldet = false
            sitzung.zustand.collect { z ->
                if (z != null) {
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
