package app.dogear.app

import android.app.Application
import app.dogear.app.daten.ServerApi
import app.dogear.app.daten.Sitzung
import app.dogear.app.daten.neuerHttpClient
import app.dogear.app.hoeren.WiedergabeVerbindung

/** Hält die gemeinsamen Instanzen von Hand (kein DI-Framework). */
class App : Application() {
    lateinit var sitzung: Sitzung
        private set
    lateinit var api: ServerApi
        private set

    /** Verbindung zum Wiedergabe-Dienst; verbindet erst beim ersten Gebrauch. */
    val wiedergabe: WiedergabeVerbindung by lazy { WiedergabeVerbindung(this) }

    override fun onCreate() {
        super.onCreate()
        sitzung = Sitzung(this)
        api = ServerApi(neuerHttpClient(), sitzung)
    }
}
