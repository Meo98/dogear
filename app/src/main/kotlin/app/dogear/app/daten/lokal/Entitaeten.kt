package app.dogear.app.daten.lokal

import androidx.room.Entity
import androidx.room.PrimaryKey
import app.dogear.shared.BuchFormat

/**
 * Lokaler Lesestand pro Konto (`<serverUrl>|<benutzer>`) und Buch.
 * [offen] = noch nicht beim Server (beim Nachreichen immer mit dem Server verglichen; auch kurz vor
 * jedem direkten PUT gesetzt); [vergleichen] = diese Lesesitzung stammt aus einer Offline-Phase, auch
 * neue Speicherungen gehen erst über den Vergleich; [ausdruecklichSeit] = Zeit einer ausdrücklichen Aktion
 * (z. B. «Von vorn»), die beim Vergleich gegen einen älteren Server-Stand gewinnt.
 */
@Entity(tableName = "stand", primaryKeys = ["konto", "buchId"])
data class LokalerStand(
    val konto: String,
    val buchId: String,
    /** [app.dogear.shared.FortschrittSetzen] als JSON. */
    val fortschritt: String,
    val zeit: Long,
    val offen: Boolean,
    val vergleichen: Boolean,
    val ausdruecklichSeit: Long?,
)

enum class DownloadZustand { WARTET, LAEDT, FERTIG, FEHLER }

@Entity(tableName = "download")
data class Download(
    @PrimaryKey val buchId: String,
    val titel: String,
    val format: BuchFormat,
    /** [app.dogear.shared.BuchDetail] als JSON. */
    val detail: String,
    val zustand: DownloadZustand,
    val anteil: Float,
    val groesse: Long,
    val fehler: String?,
    val erstellt: Long,
)
