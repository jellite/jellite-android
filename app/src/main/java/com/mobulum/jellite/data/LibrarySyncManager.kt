package com.mobulum.jellite.data

import android.content.Context
import com.mobulum.jellite.data.api.JellyfinApiClient
import com.mobulum.jellite.data.db.JelliteDao
import com.mobulum.jellite.data.db.PlaylistEntity
import com.mobulum.jellite.data.db.PlaylistTrackCrossRef
import com.mobulum.jellite.data.db.ServerProfileEntity
import com.mobulum.jellite.data.db.TrackEntity
import com.mobulum.jellite.playback.AudioCacheManager
import com.mobulum.jellite.security.ClientCertStore
import com.mobulum.jellite.security.MtlsConfig
import com.mobulum.jellite.security.MtlsMode
import com.mobulum.jellite.security.MtlsSocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicLong

sealed interface SyncState {
    data object Idle : SyncState
    data object LoadingCatalog : SyncState
    data class Syncing(
        val playlistId: String,
        val playlistName: String,
        val loaded: Int,
        val total: Int,
        val playlistIndex: Int = 1,
        val playlistTotal: Int = 1,
    ) : SyncState
    data class Error(val message: String) : SyncState
}

class LibrarySyncManager(
    private val context: Context,
    private val dao: JelliteDao,
    private val certStore: ClientCertStore,
    private val deviceIdProvider: suspend () -> String,
    private val scope: CoroutineScope,
) {
    private val _syncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val syncState: StateFlow<SyncState> = _syncState.asStateFlow()

    private val _libraryCacheVersion = MutableStateFlow(0L)
    val libraryCacheVersion: StateFlow<Long> = _libraryCacheVersion.asStateFlow()

    @Volatile
    private var activeSyncJob: Job? = null
    private val runCounter = AtomicLong(0L)

    fun startSync(server: ServerProfileEntity): Job = startCatalogRefresh(server)

    fun startCatalogRefresh(server: ServerProfileEntity, force: Boolean = false): Job = synchronized(this) {
        val current = activeSyncJob
        if (force) {
            current?.cancel()
        } else if (current?.isActive == true) {
            return current
        }
        val runId = runCounter.incrementAndGet()
        val job = scope.launch {
            refreshCatalog(server, runId)
        }
        activeSyncJob = job
        return job
    }

    fun startSyncSelected(server: ServerProfileEntity): Job = synchronized(this) {
        val current = activeSyncJob
        if (current?.isActive == true) {
            return current
        }
        val runId = runCounter.incrementAndGet()
        val job = scope.launch {
            syncPlaylists(
                server = server,
                priorityPlaylistId = null,
                includeOtherEnabled = true,
                runId = runId,
            )
        }
        activeSyncJob = job
        return job
    }

    fun startSyncPlaylistFirst(
        server: ServerProfileEntity,
        priorityPlaylistId: String,
        thenSyncRemainingEnabled: Boolean = false,
    ): Job = synchronized(this) {
        activeSyncJob?.cancel()
        val runId = runCounter.incrementAndGet()
        val job = scope.launch {
            syncPlaylists(
                server = server,
                priorityPlaylistId = priorityPlaylistId,
                includeOtherEnabled = thenSyncRemainingEnabled,
                runId = runId,
            )
        }
        activeSyncJob = job
        return job
    }

    fun cancelSync() = synchronized(this) {
        runCounter.incrementAndGet()
        activeSyncJob?.cancel()
        activeSyncJob = null
        _syncState.value = SyncState.Idle
    }

    suspend fun clearPlaylistCache(
        serverId: String,
        playlistId: String,
        audioCacheManager: AudioCacheManager,
    ) {
        val current = _syncState.value
        if (current is SyncState.Syncing && current.playlistId == playlistId) {
            cancelSync()
        }
        val removedTrackIds = dao.clearPlaylistCache(serverId, playlistId)
        audioCacheManager.removeCachedKeys(
            removedTrackIds.map { audioCacheManager.cacheKeyFor(serverId, it) },
        )
    }

    suspend fun clearAllLibraryCache() {
        cancelSync()
        dao.clearAllLibraryCache()
        _libraryCacheVersion.update { it + 1L }
    }

    fun resolveMtlsConfig(server: ServerProfileEntity): MtlsConfig =
        when (MtlsMode.parse(server.mtlsMode)) {
            MtlsMode.NONE -> MtlsConfig.None
            MtlsMode.PKCS12 -> {
                val loaded = certStore.loadPkcs12(server.id)
                if (loaded != null) MtlsConfig.Pkcs12(loaded.first, loaded.second) else MtlsConfig.None
            }
            MtlsMode.KEYCHAIN -> {
                val alias = server.certRef?.takeIf { it.isNotBlank() }
                if (alias != null) MtlsConfig.SystemKeyChain(alias) else MtlsConfig.None
            }
        }

    suspend fun buildClientForServer(server: ServerProfileEntity): OkHttpClient {
        val rawToken = server.accessToken
        val decryptedToken = certStore.decryptToken(rawToken)
        if (rawToken.isNotBlank() && !certStore.isEncryptedToken(rawToken)) {
            try {
                val encrypted = certStore.encryptToken(rawToken)
                if (certStore.isEncryptedToken(encrypted)) {
                    dao.updateServerAccessToken(server.id, encrypted)
                }
            } catch (_: Exception) {
                // Best-effort lazy migration; keep functioning with decrypted token
            }
        }
        return MtlsSocketFactory.buildOkHttpClient(
            context = context,
            mtlsConfig = resolveMtlsConfig(server),
            accessToken = decryptedToken,
            deviceId = deviceIdProvider(),
            baseUrl = server.baseUrl,
        )
    }

    suspend fun refreshCatalog(
        server: ServerProfileEntity,
        runId: Long = runCounter.get(),
    ): Result<List<PlaylistEntity>> {
        return try {
            _syncState.value = SyncState.LoadingCatalog
            val client = buildClientForServer(server)
            val remotePlaylists = JellyfinApiClient.fetchPlaylists(client, server.baseUrl, server.userId)
            val entities = remotePlaylists.map { pl ->
                PlaylistEntity(
                    serverId = server.id,
                    id = pl.id,
                    name = pl.name,
                    trackCount = pl.trackCount,
                    coverItemId = pl.coverItemId,
                )
            }
            dao.mergePlaylistCatalog(server.id, entities)
            val saved = dao.getPlaylists(server.id)
            if (runCounter.get() == runId) {
                _syncState.value = SyncState.Idle
            }
            Result.success(saved)
        } catch (e: CancellationException) {
            if (runCounter.get() == runId) {
                _syncState.value = SyncState.Idle
            }
            throw e
        } catch (e: Exception) {
            if (runCounter.get() == runId) {
                _syncState.value = SyncState.Error(e.message ?: "Catalog refresh failed")
            }
            Result.failure(e)
        }
    }

    suspend fun syncServer(server: ServerProfileEntity): Result<Int> =
        syncPlaylists(
            server = server,
            priorityPlaylistId = null,
            includeOtherEnabled = true,
            runId = runCounter.get(),
        )

    private suspend fun syncPlaylists(
        server: ServerProfileEntity,
        priorityPlaylistId: String?,
        includeOtherEnabled: Boolean,
        runId: Long,
    ): Result<Int> {
        return try {
            var allPlaylists = dao.getPlaylists(server.id)
            if (allPlaylists.isEmpty()) {
                val catalogResult = refreshCatalog(server, runId)
                allPlaylists = catalogResult.getOrElse { return Result.failure(it) }
            }

            val queue: List<PlaylistEntity> = if (priorityPlaylistId != null) {
                val priority = allPlaylists.firstOrNull { it.id == priorityPlaylistId }
                val others = if (includeOtherEnabled) {
                    allPlaylists.filter { it.id != priorityPlaylistId && it.syncEnabled }
                } else {
                    emptyList()
                }
                if (priority != null) listOf(priority) + others else others
            } else {
                allPlaylists.filter { it.syncEnabled }
            }

            if (queue.isEmpty()) {
                if (runCounter.get() == runId) {
                    _syncState.value = SyncState.Idle
                }
                return Result.success(0)
            }

            val client = buildClientForServer(server)
            val playedMap = dao.getPlayedTimestamps(server.id).associate { it.id to it.lastPlayedMs }
            var totalTracksSynced = 0

            queue.forEachIndexed { idx, pl ->
                _syncState.value = SyncState.Syncing(
                    playlistId = pl.id,
                    playlistName = pl.name,
                    loaded = pl.syncedTrackCount,
                    total = pl.trackCount,
                    playlistIndex = idx + 1,
                    playlistTotal = queue.size,
                )

                val tracks = JellyfinApiClient.fetchPlaylistTracksPaged(
                    client = client,
                    baseUrl = server.baseUrl,
                    userId = server.userId,
                    playlistId = pl.id,
                    pageSize = 500,
                    initialPageSize = 50,
                ) { offset, pageItems, loaded, total ->
                    val trackEntities = pageItems.map { rt ->
                        TrackEntity(
                            serverId = server.id,
                            id = rt.id,
                            title = rt.title,
                            artist = rt.artist,
                            album = rt.album,
                            durationMs = rt.durationMs,
                            container = rt.container,
                            hasCover = rt.hasCover,
                            lastPlayedMs = playedMap[rt.id] ?: 0L,
                            isAudio = rt.isAudio,
                        )
                    }
                    val crossRefs = pageItems.mapIndexed { i, rt ->
                        PlaylistTrackCrossRef(
                            serverId = server.id,
                            playlistId = pl.id,
                            position = offset + i,
                            trackId = rt.id,
                        )
                    }
                    dao.upsertPlaylistTracksPage(
                        serverId = server.id,
                        playlistId = pl.id,
                        tracks = trackEntities,
                        crossRefs = crossRefs,
                        syncedCount = loaded,
                        totalCount = if (total > 0) total else loaded,
                    )
                    if (runCounter.get() == runId) {
                        _syncState.value = SyncState.Syncing(
                            playlistId = pl.id,
                            playlistName = pl.name,
                            loaded = loaded,
                            total = if (total > 0) total else loaded,
                            playlistIndex = idx + 1,
                            playlistTotal = queue.size,
                        )
                    }
                }

                dao.finalizePlaylistSync(
                    serverId = server.id,
                    playlistId = pl.id,
                    finalCount = tracks.size,
                    nowMs = System.currentTimeMillis(),
                )
                totalTracksSynced += tracks.size
            }

            dao.updateServerLastSync(server.id, System.currentTimeMillis())
            if (runCounter.get() == runId) {
                _syncState.value = SyncState.Idle
            }
            Result.success(totalTracksSynced)
        } catch (e: CancellationException) {
            if (runCounter.get() == runId) {
                _syncState.value = SyncState.Idle
            }
            throw e
        } catch (e: Exception) {
            if (runCounter.get() == runId) {
                _syncState.value = SyncState.Error(e.message ?: "Sync failed")
            }
            Result.failure(e)
        }
    }
}
