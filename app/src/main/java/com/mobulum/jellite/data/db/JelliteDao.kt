package com.mobulum.jellite.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface JelliteDao {

    // ── Servers ───────────────────────────────────────────────────────────────

    @Query("SELECT * FROM servers ORDER BY isActive DESC, name ASC")
    fun observeServers(): Flow<List<ServerProfileEntity>>

    @Query("SELECT * FROM servers WHERE isActive = 1 LIMIT 1")
    fun observeActiveServer(): Flow<ServerProfileEntity?>

    @Query("SELECT * FROM servers WHERE isActive = 1 LIMIT 1")
    suspend fun getActiveServer(): ServerProfileEntity?

    @Query("SELECT * FROM servers WHERE id = :id LIMIT 1")
    suspend fun getServerById(id: String): ServerProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertServer(server: ServerProfileEntity)

    @Query("UPDATE servers SET isActive = CASE WHEN id = :serverId THEN 1 ELSE 0 END")
    suspend fun setActiveServer(serverId: String)

    @Transaction
    suspend fun upsertAndActivateServer(server: ServerProfileEntity) {
        upsertServer(server.copy(isActive = true))
        setActiveServer(server.id)
    }

    @Query("UPDATE servers SET lastSyncMs = :tsMs WHERE id = :serverId")
    suspend fun updateServerLastSync(serverId: String, tsMs: Long)

    @Query("UPDATE servers SET accessToken = :encryptedToken WHERE id = :serverId")
    suspend fun updateServerAccessToken(serverId: String, encryptedToken: String)

    @Query("DELETE FROM servers WHERE id = :serverId")
    suspend fun deleteServer(serverId: String)

    @Query("DELETE FROM playlists WHERE serverId = :serverId")
    suspend fun deletePlaylistsForServer(serverId: String)

    @Query("DELETE FROM playlist_tracks WHERE serverId = :serverId")
    suspend fun deleteCrossRefsForServer(serverId: String)

    @Query("DELETE FROM tracks WHERE serverId = :serverId")
    suspend fun deleteTracksForServer(serverId: String)

    @Transaction
    suspend fun removeServerAndData(serverId: String) {
        deleteCrossRefsForServer(serverId)
        deletePlaylistsForServer(serverId)
        deleteTracksForServer(serverId)
        deleteServer(serverId)
    }

    // ── Playlists ─────────────────────────────────────────────────────────────

    @Query("SELECT * FROM playlists WHERE serverId = :serverId ORDER BY syncEnabled DESC, syncOrder ASC, name COLLATE NOCASE ASC")
    fun observePlaylists(serverId: String): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlists WHERE serverId = :serverId ORDER BY syncEnabled DESC, syncOrder ASC, name COLLATE NOCASE ASC")
    suspend fun getPlaylists(serverId: String): List<PlaylistEntity>

    @Query("SELECT * FROM playlists WHERE serverId = :serverId AND id = :playlistId LIMIT 1")
    suspend fun getPlaylist(serverId: String, playlistId: String): PlaylistEntity?

    @Query("UPDATE playlists SET isPinnedOffline = :pinned WHERE serverId = :serverId AND id = :playlistId")
    suspend fun setPlaylistPinned(serverId: String, playlistId: String, pinned: Boolean)

    @Query("UPDATE playlists SET syncEnabled = :enabled WHERE serverId = :serverId AND id = :playlistId")
    suspend fun setPlaylistSyncEnabled(serverId: String, playlistId: String, enabled: Boolean)

    @Query("SELECT MAX(syncOrder) FROM playlists WHERE serverId = :serverId AND syncEnabled = 1")
    suspend fun getMaxSelectedSyncOrder(serverId: String): Int?

    @Transaction
    suspend fun setPlaylistSyncSelection(serverId: String, playlistId: String, enabled: Boolean) {
        if (enabled) {
            val nextOrder = (getMaxSelectedSyncOrder(serverId) ?: -1) + 1
            setPlaylistSyncOrder(serverId, playlistId, nextOrder)
            setPlaylistSyncEnabled(serverId, playlistId, true)
        } else {
            setPlaylistSyncEnabled(serverId, playlistId, false)
        }
    }

    @Query("UPDATE playlists SET syncOrder = :order WHERE serverId = :serverId AND id = :playlistId")
    suspend fun setPlaylistSyncOrder(serverId: String, playlistId: String, order: Int)

    @Transaction
    suspend fun swapPlaylistOrder(
        serverId: String,
        firstId: String,
        firstOrder: Int,
        secondId: String,
        secondOrder: Int,
    ) {
        setPlaylistSyncOrder(serverId, firstId, secondOrder)
        setPlaylistSyncOrder(serverId, secondId, firstOrder)
    }

    @Query(
        """
        UPDATE playlists
        SET syncedTrackCount = :syncedCount,
            trackCount = CASE WHEN :totalCount > trackCount THEN :totalCount ELSE trackCount END
        WHERE serverId = :serverId AND id = :playlistId
        """,
    )
    suspend fun updatePlaylistSyncProgress(
        serverId: String,
        playlistId: String,
        syncedCount: Int,
        totalCount: Int,
    )

    @Query(
        """
        UPDATE playlists
        SET trackCount = :finalCount,
            syncedTrackCount = :finalCount,
            updatedAtMs = :nowMs
        WHERE serverId = :serverId AND id = :playlistId
        """,
    )
    suspend fun markPlaylistSynced(
        serverId: String,
        playlistId: String,
        finalCount: Int,
        nowMs: Long,
    )

    @Query("DELETE FROM playlist_tracks WHERE serverId = :serverId AND playlistId = :playlistId AND position >= :fromPosition")
    suspend fun deleteCrossRefsFromPosition(serverId: String, playlistId: String, fromPosition: Int)

    @Query("DELETE FROM playlists WHERE serverId = :serverId AND id = :playlistId")
    suspend fun deletePlaylist(serverId: String, playlistId: String)

    @Transaction
    suspend fun mergePlaylistCatalog(serverId: String, remote: List<PlaylistEntity>) {
        val existing = getPlaylists(serverId).associateBy { it.id }
        val remoteIds = remote.map { it.id }.toSet()
        existing.keys.filter { it !in remoteIds }.forEach { removedId ->
            deleteCrossRefsForPlaylist(serverId, removedId)
            deletePlaylist(serverId, removedId)
        }
        var nextOrder = (existing.values.maxOfOrNull { it.syncOrder } ?: -1) + 1
        val merged = remote.map { item ->
            val prev = existing[item.id]
            if (prev != null) {
                item.copy(
                    syncedTrackCount = prev.syncedTrackCount,
                    syncEnabled = prev.syncEnabled,
                    syncOrder = prev.syncOrder,
                    isPinnedOffline = prev.isPinnedOffline,
                    updatedAtMs = prev.updatedAtMs,
                )
            } else {
                item.copy(
                    syncedTrackCount = 0,
                    syncEnabled = false,
                    syncOrder = nextOrder++,
                )
            }
        }
        upsertPlaylists(merged)
    }

    @Transaction
    suspend fun upsertPlaylistTracksPage(
        serverId: String,
        playlistId: String,
        tracks: List<TrackEntity>,
        crossRefs: List<PlaylistTrackCrossRef>,
        syncedCount: Int,
        totalCount: Int,
    ) {
        upsertTracks(tracks)
        insertCrossRefs(crossRefs)
        updatePlaylistSyncProgress(serverId, playlistId, syncedCount, totalCount)
    }

    @Query("SELECT trackId FROM playlist_tracks WHERE serverId = :serverId AND playlistId = :playlistId")
    suspend fun getPlaylistTrackIds(serverId: String, playlistId: String): List<String>

    @Query("SELECT DISTINCT trackId FROM playlist_tracks WHERE serverId = :serverId")
    suspend fun getReferencedTrackIds(serverId: String): List<String>

    @Query("DELETE FROM tracks WHERE serverId = :serverId AND id NOT IN (SELECT trackId FROM playlist_tracks WHERE serverId = :serverId)")
    suspend fun deleteOrphanedTracks(serverId: String)

    @Query("UPDATE playlists SET syncedTrackCount = 0, isPinnedOffline = 0, updatedAtMs = 0 WHERE serverId = :serverId AND id = :playlistId")
    suspend fun resetPlaylistSyncState(serverId: String, playlistId: String)

    @Transaction
    suspend fun clearPlaylistCache(serverId: String, playlistId: String): List<String> {
        val trackIds = getPlaylistTrackIds(serverId, playlistId)
        deleteCrossRefsForPlaylist(serverId, playlistId)
        deleteOrphanedTracks(serverId)
        resetPlaylistSyncState(serverId, playlistId)
        val remaining = getReferencedTrackIds(serverId).toSet()
        return trackIds.filter { it !in remaining }
    }

    @Query("DELETE FROM playlist_tracks")
    suspend fun deleteAllCrossRefs()

    @Query("DELETE FROM playlists")
    suspend fun deleteAllPlaylists()

    @Query("DELETE FROM tracks")
    suspend fun deleteAllTracks()

    @Query("UPDATE servers SET lastSyncMs = 0")
    suspend fun resetAllServersLastSync()

    @Transaction
    suspend fun clearAllLibraryCache() {
        deleteAllCrossRefs()
        deleteAllPlaylists()
        deleteAllTracks()
        resetAllServersLastSync()
    }

    @Transaction
    suspend fun finalizePlaylistSync(
        serverId: String,
        playlistId: String,
        finalCount: Int,
        nowMs: Long,
    ) {
        deleteCrossRefsFromPosition(serverId, playlistId, finalCount)
        markPlaylistSynced(serverId, playlistId, finalCount, nowMs)
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaylists(playlists: List<PlaylistEntity>)

    // ── Tracks & FTS4 ─────────────────────────────────────────────────────────

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTracks(tracks: List<TrackEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCrossRefs(refs: List<PlaylistTrackCrossRef>)

    @Query("DELETE FROM playlist_tracks WHERE serverId = :serverId AND playlistId = :playlistId")
    suspend fun deleteCrossRefsForPlaylist(serverId: String, playlistId: String)

    @Query(
        """
        SELECT t.* FROM playlist_tracks pt
        JOIN tracks t ON t.serverId = pt.serverId AND t.id = pt.trackId
        WHERE pt.serverId = :serverId AND pt.playlistId = :playlistId
        ORDER BY pt.position ASC
        """,
    )
    fun observePlaylistTracks(serverId: String, playlistId: String): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT t.* FROM playlist_tracks pt
        JOIN tracks t ON t.serverId = pt.serverId AND t.id = pt.trackId
        WHERE pt.serverId = :serverId AND pt.playlistId = :playlistId
        ORDER BY pt.position ASC
        """,
    )
    suspend fun getPlaylistTracks(serverId: String, playlistId: String): List<TrackEntity>

    @Query(
        """
        SELECT t.* FROM tracks t
        JOIN tracks_fts fts ON fts.rowid = t.rowId
        WHERE t.serverId = :serverId AND tracks_fts MATCH :ftsQuery
        LIMIT :limit
        """,
    )
    suspend fun searchTracksFts(serverId: String, ftsQuery: String, limit: Int = 100): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE serverId = :serverId AND lastPlayedMs > 0 ORDER BY lastPlayedMs DESC LIMIT :limit")
    suspend fun getRecentTracks(serverId: String, limit: Int = 50): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE serverId = :serverId AND id = :trackId LIMIT 1")
    suspend fun getTrackById(serverId: String, trackId: String): TrackEntity?

    @Query("SELECT playlistId FROM playlist_tracks WHERE serverId = :serverId AND trackId = :trackId LIMIT 1")
    suspend fun findFirstPlaylistIdForTrack(serverId: String, trackId: String): String?

    @Query("SELECT * FROM tracks WHERE serverId = :serverId LIMIT :limit")
    suspend fun getAllTracks(serverId: String, limit: Int = 500): List<TrackEntity>

    @Query("UPDATE tracks SET lastPlayedMs = :nowMs WHERE serverId = :serverId AND id = :trackId")
    suspend fun markTrackPlayed(serverId: String, trackId: String, nowMs: Long)

    @Query("SELECT id, lastPlayedMs FROM tracks WHERE serverId = :serverId AND lastPlayedMs > 0")
    suspend fun getPlayedTimestamps(serverId: String): List<PlayedTimestamp>

    @Query("SELECT id FROM playlists WHERE serverId = :serverId AND isPinnedOffline = 1")
    suspend fun getPinnedPlaylistIds(serverId: String): List<String>

    @Transaction
    suspend fun replaceServerLibrary(
        serverId: String,
        playlists: List<PlaylistEntity>,
        tracks: List<TrackEntity>,
        crossRefs: List<PlaylistTrackCrossRef>,
        syncTimestampMs: Long,
    ) {
        val playedMap = getPlayedTimestamps(serverId).associate { it.id to it.lastPlayedMs }
        val pinnedSet = getPinnedPlaylistIds(serverId).toSet()

        deleteCrossRefsForServer(serverId)
        deletePlaylistsForServer(serverId)
        deleteTracksForServer(serverId)

        upsertPlaylists(
            playlists.map { it.copy(isPinnedOffline = pinnedSet.contains(it.id)) },
        )
        upsertTracks(
            tracks.map { it.copy(lastPlayedMs = playedMap[it.id] ?: 0L) },
        )
        crossRefs.chunked(1000).forEach { insertCrossRefs(it) }
        updateServerLastSync(serverId, syncTimestampMs)
    }
}

data class PlayedTimestamp(
    val id: String,
    val lastPlayedMs: Long,
)
