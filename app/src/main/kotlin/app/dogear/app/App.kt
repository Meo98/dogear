package app.dogear.app

import android.app.Application
import app.dogear.app.daten.ServerApi
import app.dogear.app.daten.Sitzung
import app.dogear.app.daten.neuerHttpClient

/** Hält die gemeinsamen Instanzen von Hand (kein DI-Framework). */
class App : Application() {
    lateinit var sitzung: Sitzung
        private set
    lateinit var api: ServerApi
        private set

    override fun onCreate() {
        super.onCreate()
        sitzung = Sitzung(this)
        api = ServerApi(neuerHttpClient(), sitzung)
    }
}
