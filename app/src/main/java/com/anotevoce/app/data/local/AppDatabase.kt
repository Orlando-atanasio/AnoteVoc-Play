package com.anotevoce.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.anotevoce.app.data.local.dao.DraftCheckpointDao
import com.anotevoce.app.data.local.dao.FolderDao
import com.anotevoce.app.data.local.dao.NoteDao
import com.anotevoce.app.data.local.entity.DraftCheckpointEntity
import com.anotevoce.app.data.local.entity.FolderEntity
import com.anotevoce.app.data.local.entity.NoteEntity

@Database(
    entities = [
        FolderEntity::class,
        NoteEntity::class,
        DraftCheckpointEntity::class
    ],
    version = 5,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun folderDao(): FolderDao
    abstract fun noteDao(): NoteDao
    abstract fun draftCheckpointDao(): DraftCheckpointDao

    companion object {
        const val DATABASE_NAME = "anotevoce.db"

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DATABASE_NAME
                )
                    .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
