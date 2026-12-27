package app.dogear.app.daten.lokal

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface StandDao {
    @Query("SELECT * FROM stand WHERE konto = :konto AND buchId = :buchId")
    suspend fun holen(konto: String, buchId: String): LokalerStand?

    @Query("SELECT * FROM stand WHERE konto = :konto AND offen = 1")
    suspend fun offene(konto: String): List<LokalerStand>

    @Upsert
    suspend fun speichern(s: LokalerStand)
}

@Dao
interface DownloadDao {
    /** Neueste zuerst. */
    @Query("SELECT * FROM download ORDER BY erstellt DESC")
    fun alle(): Flow<List<Download>>

    @Query("SELECT * FROM download WHERE buchId = :buchId")
    fun beobachten(buchId: String): Flow<Download?>

    @Query("SELECT * FROM download WHERE buchId = :buchId")
    suspend fun holen(buchId: String): Download?

    @Upsert
    suspend fun speichern(d: Download)

    /** Nur Aktualisierung: legt nie eine Zeile an (ein gelöschter Download bleibt gelöscht). Liefert die Anzahl geänderter Zeilen. */
    @Query("UPDATE download SET zustand = :zustand, anteil = :anteil, groesse = :groesse, fehler = :fehler WHERE buchId = :buchId")
    suspend fun stand(buchId: String, zustand: DownloadZustand, anteil: Float, groesse: Long, fehler: String?): Int

    @Query("DELETE FROM download WHERE buchId = :buchId")
    suspend fun loeschen(buchId: String)
}
