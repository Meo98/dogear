package ch.buecherei.app

import android.app.Application
import ch.buecherei.app.daten.ServerApi
import ch.buecherei.app.daten.Sitzung
import ch.buecherei.app.daten.neuerHttpClient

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
