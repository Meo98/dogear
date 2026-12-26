package ch.buecherei.app.daten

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

    suspend fun speichern(serverUrl: String, token: String, benutzer: String) {
        store.edit {
            it[URL] = serverUrl
            it[TOKEN] = token
            it[BENUTZER] = benutzer
        }
    }

    suspend fun abmelden() {
        store.edit { it.clear() }
    }

    private companion object {
        val URL = stringPreferencesKey("server_url")
        val TOKEN = stringPreferencesKey("token")
        val BENUTZER = stringPreferencesKey("benutzer")
    }
}
