package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ConversationEntity::class,
        MessageEntity::class,
        ProviderProfileEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class SaraDatabase : RoomDatabase() {
    abstract fun saraDao(): SaraDao

    companion object {
        @Volatile
        private var INSTANCE: SaraDatabase? = null

        fun getInstance(context: Context): SaraDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    SaraDatabase::class.java,
                    "sara_local.db",
                ).build().also { INSTANCE = it }
            }
        }
    }
}
