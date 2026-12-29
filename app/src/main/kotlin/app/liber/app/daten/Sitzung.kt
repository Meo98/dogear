package app.liber.app.daten

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class SitzungZustand(val serverUrl: String, val token: String, val benutzer: String)

private val Context.sitzungStore: DataStore<Preferences> by preferencesDataStore(name = "sitzung")

/** Angemeldeter Zustand, dauerhaft im DataStore. `null` = nicht angemeldet. */
class Sitzung(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.sitzungStore)

    val zustand: Flow<SitzungZustand?> = store.data.map { p ->
        val url = p[URL]
        val token = p[TOKEN]
        val benutzer = p[BENUTZER]
        if (url != null && token != null && benutzer != null) SitzungZustand(url, token, benutzer) else null
    }

    /** Adresse der letzten Anmeldung; bleibt nach dem Abmelden stehen, damit die Anmeldung sie vorbelegt. */
    val letzterServer: Flow<String?> = store.data.map { it[LETZTER_SERVER] ?: it[URL] }

    suspend fun speichern(serverUrl: String, token: String, benutzer: String) {
        store.edit {
            it[URL] = serverUrl
            it[TOKEN] = token
            it[BENUTZER] = benutzer
            it[LETZTER_SERVER] = serverUrl
        }
    }

    /** Meldet ab; nur die Server-Adresse bleibt für die nächste Anmeldung. */
    suspend fun abmelden() {
        store.edit {
            val url = it[LETZTER_SERVER] ?: it[URL]
            it.clear()
            if (url != null) it[LETZTER_SERVER] = url
        }
    }

    private companion object {
        val URL = stringPreferencesKey("server_url")
        val TOKEN = stringPreferencesKey("token")
        val BENUTZER = stringPreferencesKey("benutzer")
        val LETZTER_SERVER = stringPreferencesKey("letzter_server")
    }
}

/**
 * Abmelden aus der App: erst den Token beim Server widerrufen (best effort, siehe [ServerApi.abmelden]), dann lokal
 * wie bisher. Offline-Downloads und gespeicherte Lesestände bleiben (sie hängen am Konto-Schlüssel
 * `"<serverUrl>|<benutzer>"`), ebenso die Adresse für die nächste Anmeldung.
 */
suspend fun abmelden(api: ServerApi, sitzung: Sitzung) {
    api.abmelden()
    sitzung.abmelden()
}
