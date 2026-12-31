package com.mobulum.jellite.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ServerProfileEntity::class,
        PlaylistEntity::class,
        TrackEntity::class,
        TrackFtsEntity::class,
        PlaylistTrackCrossRef::class,
    ],
    version = 3,
    exportSchema = false,
)
abstract class JelliteDatabase : RoomDatabase() {
    abstract fun dao(): JelliteDao

    companion object {
        @Volatile
        private var instance: JelliteDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE playlists ADD COLUMN syncedTrackCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE playlists ADD COLUMN syncEnabled INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE playlists ADD COLUMN syncOrder INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN isAudio INTEGER NOT NULL DEFAULT 1")
                db.execSQL("UPDATE playlists SET syncEnabled = 0 WHERE syncedTrackCount = 0")
            }
        }

        fun getInstance(context: Context): JelliteDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    JelliteDatabase::class.java,
                    "jellite.db",
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3).build().also { instance = it }
            }
        }
    }
}
