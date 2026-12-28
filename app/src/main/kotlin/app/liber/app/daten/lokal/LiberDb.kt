package app.liber.app.daten.lokal

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [LokalerStand::class, Download::class], version = 1)
abstract class LiberDb : RoomDatabase() {
    abstract fun staende(): StandDao
    abstract fun downloads(): DownloadDao
}

fun liberDb(context: Context): LiberDb =
    Room.databaseBuilder(context.applicationContext, LiberDb::class.java, "liber.db").build()
