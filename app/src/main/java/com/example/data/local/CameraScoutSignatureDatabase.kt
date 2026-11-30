package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [DeviceSignatureEntity::class],
    version = 1,
    exportSchema = false
)
abstract class CameraScoutSignatureDatabase : RoomDatabase() {

    abstract fun deviceSignatureDao(): DeviceSignatureDao

    companion object {
        @Volatile
        private var INSTANCE: CameraScoutSignatureDatabase? = null

        fun getInstance(context: Context): CameraScoutSignatureDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    CameraScoutSignatureDatabase::class.java,
                    "camerascout_device_signatures.db"
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
