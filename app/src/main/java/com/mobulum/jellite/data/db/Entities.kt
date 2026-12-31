package com.mobulum.jellite.data.db

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "servers")
data class ServerProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val baseUrl: String,
    val userId: String,
    val username: String,
    val accessToken: String,
    val mtlsMode: String = "NONE",
    val certRef: String? = null,
    val isActive: Boolean = false,
    val lastSyncMs: Long = 0L,
)

@Entity(
    tableName = "playlists",
    primaryKeys = ["serverId", "id"],
)
data class PlaylistEntity(
    val serverId: String,
    val id: String,
    val name: String,
    val trackCount: Int,
    val coverItemId: String? = null,
    val updatedAtMs: Long = 0L,
    val isPinnedOffline: Boolean = false,
    val syncedTrackCount: Int = 0,
    val syncEnabled: Boolean = true,
    val syncOrder: Int = 0,
)

@Entity(
    tableName = "tracks",
    indices = [
        Index(value = ["serverId", "id"], unique = true),
        Index(value = ["serverId", "lastPlayedMs"]),
    ],
)
data class TrackEntity(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0,
    val serverId: String,
    val id: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val container: String? = null,
    val hasCover: Boolean = false,
    val lastPlayedMs: Long = 0L,
    val isAudio: Boolean = true,
)

@Fts4(contentEntity = TrackEntity::class)
@Entity(tableName = "tracks_fts")
data class TrackFtsEntity(
    val title: String,
    val artist: String,
    val album: String,
)

@Entity(
    tableName = "playlist_tracks",
    primaryKeys = ["serverId", "playlistId", "position"],
    indices = [
        Index(value = ["serverId", "playlistId", "position"]),
        Index(value = ["serverId", "trackId"]),
    ],
)
data class PlaylistTrackCrossRef(
    val serverId: String,
    val playlistId: String,
    val position: Int,
    val trackId: String,
)
