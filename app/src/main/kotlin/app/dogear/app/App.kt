package app.dogear.app

import android.app.Application
import android.os.SystemClock
import app.dogear.app.daten.ServerApi
import app.dogear.app.daten.Sitzung
import app.dogear.app.daten.neuerHttpClient
import app.dogear.app.hoeren.Schlaftimer
import app.dogear.app.hoeren.WiedergabeVerbindung
import app.dogear.app.hoeren.kapitelendeVerfolgen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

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
        ).also { it.kapitelendeVerfolgen(appScope, wiedergabe.zustand) }
    }

    override fun onCreate() {
        super.onCreate()
        sitzung = Sitzung(this)
        api = ServerApi(neuerHttpClient(), sitzung)
    }
}
