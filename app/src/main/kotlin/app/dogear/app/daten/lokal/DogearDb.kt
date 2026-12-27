package app.dogear.app.daten.lokal

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [LokalerStand::class, Download::class], version = 1)
abstract class DogearDb : RoomDatabase() {
    abstract fun staende(): StandDao
    abstract fun downloads(): DownloadDao
}

fun dogearDb(context: Context): DogearDb =
    Room.databaseBuilder(context.applicationContext, DogearDb::class.java, "dogear.db").build()
