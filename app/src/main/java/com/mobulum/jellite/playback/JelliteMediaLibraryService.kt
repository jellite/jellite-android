package com.mobulum.jellite.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.mobulum.jellite.BuildConfig
import com.mobulum.jellite.JelliteApp
import com.mobulum.jellite.MainActivity
import com.mobulum.jellite.R
import com.mobulum.jellite.data.api.JellyfinApiClient
import com.mobulum.jellite.security.MtlsSocketFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

@OptIn(UnstableApi::class)
class JelliteMediaLibraryService : MediaLibraryService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mediaLibrarySession: MediaLibrarySession? = null
    private var player: ExoPlayer? = null

    @Volatile
    private var activeOkHttpClient: OkHttpClient = MtlsSocketFactory.defaultBaseClient()

    private var lastNotifiedServerId: String? = null
    private var lastNotifiedPlaylistIds: Set<String> = emptySet()

    private val appContainer by lazy { (application as JelliteApp).container }

    override fun onCreate() {
        super.onCreate()

        // Initialize upstream mTLS OkHttpClient for the active server before first playback
        serviceScope.launch(Dispatchers.IO) {
            refreshUpstreamClient()
        }

        val mediaSourceFactory = DefaultMediaSourceFactory(
            appContainer.audioCacheManager.buildCacheDataSourceFactory { request ->
                activeOkHttpClient.newCall(request)
            },
        )

        val exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        exoPlayer.repeatMode = Player.REPEAT_MODE_ALL

        exoPlayer.addListener(
            object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    if (BuildConfig.DEBUG) {
                        Log.e("JellitePlayback", "ExoPlayer playback error: ${error.errorCodeName}", error)
                    } else {
                        Log.e("JellitePlayback", "ExoPlayer playback error: ${error.errorCodeName}")
                    }
                }

                override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                    mediaLibrarySession?.setMediaButtonPreferences(
                        buildMediaButtonPreferences(shuffleModeEnabled, exoPlayer.repeatMode),
                    )
                    appContainer.appScope.launch {
                        appContainer.settings.updateShuffleEnabled(shuffleModeEnabled)
                    }
                }

                override fun onRepeatModeChanged(repeatMode: Int) {
                    mediaLibrarySession?.setMediaButtonPreferences(
                        buildMediaButtonPreferences(exoPlayer.shuffleModeEnabled, repeatMode),
                    )
                    appContainer.appScope.launch {
                        appContainer.settings.updateRepeatMode(repeatMode)
                    }
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    val item = mediaItem ?: return
                    val parsed = BrowseTreeMapper.parseTrackMediaId(item.mediaId) ?: return
                    val (serverId, trackId) = parsed
                    // Snapshot ExoPlayer state on the main thread before hopping to Dispatchers.IO.
                    val currentIndex = exoPlayer.currentMediaItemIndex
                    val currentPositionMs = exoPlayer.currentPosition
                    val count = exoPlayer.mediaItemCount
                    val queueMediaIds = ArrayList<String>(count)
                    for (i in 0 until count) {
                        queueMediaIds.add(exoPlayer.getMediaItemAt(i).mediaId)
                    }
                    serviceScope.launch(Dispatchers.IO) {
                        appContainer.database.dao().markTrackPlayed(serverId, trackId, System.currentTimeMillis())
                        serviceScope.launch {
                            mediaLibrarySession?.notifyChildrenChanged(BrowseTreeMapper.NODE_RECENT, Int.MAX_VALUE, null)
                            mediaLibrarySession?.notifyChildrenChanged(BrowseTreeMapper.NODE_OFFLINE, Int.MAX_VALUE, null)
                        }
                        appContainer.settings.saveResumeState(
                            serverId = serverId,
                            playlistId = null,
                            trackIndex = currentIndex,
                            positionMs = currentPositionMs,
                        )
                        val settings = appContainer.settings.settingsFlow.first()
                        if (settings.offlineMode) return@launch
                        val server = appContainer.database.dao().getServerById(serverId) ?: return@launch
                        val targets = mutableListOf<PrefetchTarget>()
                        for (mediaId in queueMediaIds) {
                            val p = BrowseTreeMapper.parseTrackMediaId(mediaId) ?: continue
                            targets.add(
                                PrefetchTarget(
                                    cacheKey = appContainer.audioCacheManager.cacheKeyFor(p.first, p.second),
                                    streamUrl = JellyfinApiClient.streamUrl(server.baseUrl, p.second),
                                ),
                            )
                        }
                        appContainer.lookaheadPrefetcher.prefetchUpcoming(
                            upstreamClient = activeOkHttpClient,
                            queueTargets = targets,
                            currentIndex = currentIndex,
                            lookaheadCount = settings.lookaheadCount,
                            wifiOnly = settings.wifiOnlyPrefetch,
                        )
                    }
                }
            },
        )
        player = exoPlayer

        val sessionActivityIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        mediaLibrarySession = MediaLibrarySession.Builder(this, exoPlayer, LibraryCallback())
            .setSessionActivity(sessionActivityIntent)
            .setBitmapLoader(OkHttpBitmapLoader(serviceScope) { activeOkHttpClient })
            .setMediaButtonPreferences(
                buildMediaButtonPreferences(exoPlayer.shuffleModeEnabled, exoPlayer.repeatMode),
            )
            .build()

        serviceScope.launch {
            val saved = withContext(Dispatchers.IO) { appContainer.settings.settingsFlow.first() }
            exoPlayer.shuffleModeEnabled = saved.shuffleEnabled
            exoPlayer.repeatMode = saved.repeatMode
            mediaLibrarySession?.setMediaButtonPreferences(
                buildMediaButtonPreferences(saved.shuffleEnabled, saved.repeatMode),
            )
        }

        observeLibraryChangesForAndroidAuto()
    }

    private fun buildMediaButtonPreferences(
        shuffleEnabled: Boolean,
        repeatMode: Int,
    ): ImmutableList<CommandButton> {
        val shuffleButton = CommandButton.Builder(
            if (shuffleEnabled) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF,
        )
            .setSessionCommand(CMD_TOGGLE_SHUFFLE)
            .setDisplayName(getString(if (shuffleEnabled) R.string.shuffle_on else R.string.shuffle_off))
            .build()

        val (repeatIcon, repeatLabelRes) = when (repeatMode) {
            Player.REPEAT_MODE_ONE -> CommandButton.ICON_REPEAT_ONE to R.string.repeat_mode_one
            Player.REPEAT_MODE_ALL -> CommandButton.ICON_REPEAT_ALL to R.string.repeat_mode_all
            else -> CommandButton.ICON_REPEAT_OFF to R.string.repeat_mode_off
        }
        val repeatButton = CommandButton.Builder(repeatIcon)
            .setSessionCommand(CMD_CYCLE_REPEAT)
            .setDisplayName(getString(repeatLabelRes))
            .build()

        return ImmutableList.of(shuffleButton, repeatButton)
    }

    companion object {
        val CMD_TOGGLE_SHUFFLE = SessionCommand("com.mobulum.jellite.TOGGLE_SHUFFLE", Bundle.EMPTY)
        val CMD_CYCLE_REPEAT = SessionCommand("com.mobulum.jellite.CYCLE_REPEAT", Bundle.EMPTY)
    }

    @kotlin.OptIn(ExperimentalCoroutinesApi::class)
    private fun observeLibraryChangesForAndroidAuto() {
        val dao = appContainer.database.dao()
        val serverWithPlaylists = dao.observeActiveServer()
            .flatMapLatest { server ->
                if (server == null) {
                    flowOf(null to emptyList())
                } else {
                    dao.observePlaylists(server.id).map { playlists -> server to playlists }
                }
            }
        val offlineModeFlow = appContainer.settings.settingsFlow
            .map { it.offlineMode }
            .distinctUntilChanged()

        serviceScope.launch {
            combine(
                serverWithPlaylists,
                appContainer.syncManager.libraryCacheVersion,
                offlineModeFlow,
            ) { (server, playlists), _, _ ->
                server to playlists
            }.collectLatest { (server, playlists) ->
                withContext(Dispatchers.IO) {
                    refreshUpstreamClient()
                }
                notifyBrowseTreeChanged(server?.id, playlists.map { it.id })
            }
        }
    }

    private fun notifyBrowseTreeChanged(serverId: String?, playlistIds: Collection<String>) {
        val session = mediaLibrarySession ?: return
        val currentIds = playlistIds.toSet()
        val allIdsToNotify = lastNotifiedPlaylistIds + currentIds
        session.notifyChildrenChanged(BrowseTreeMapper.ROOT_ID, 3, null)
        session.notifyChildrenChanged(BrowseTreeMapper.NODE_PLAYLISTS, currentIds.size, null)
        session.notifyChildrenChanged(BrowseTreeMapper.NODE_RECENT, Int.MAX_VALUE, null)
        session.notifyChildrenChanged(BrowseTreeMapper.NODE_OFFLINE, Int.MAX_VALUE, null)
        val prevServerId = lastNotifiedServerId
        if (prevServerId != null) {
            allIdsToNotify.forEach { plId ->
                session.notifyChildrenChanged(BrowseTreeMapper.playlistMediaId(prevServerId, plId), Int.MAX_VALUE, null)
            }
        }
        if (serverId != null && serverId != prevServerId) {
            allIdsToNotify.forEach { plId ->
                session.notifyChildrenChanged(BrowseTreeMapper.playlistMediaId(serverId, plId), Int.MAX_VALUE, null)
            }
        }
        lastNotifiedServerId = serverId
        lastNotifiedPlaylistIds = currentIds
    }

    private suspend fun refreshUpstreamClient(): OkHttpClient {
        val active = appContainer.database.dao().getActiveServer()
        val client = if (active != null) {
            appContainer.syncManager.buildClientForServer(active)
        } else {
            MtlsSocketFactory.defaultBaseClient()
        }
        activeOkHttpClient = client
        return client
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaLibrarySession

    override fun onDestroy() {
        appContainer.lookaheadPrefetcher.cancelAll()
        mediaLibrarySession?.run {
            player.release()
            release()
        }
        mediaLibrarySession = null
        player = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun <T> paginate(items: List<T>, page: Int, pageSize: Int): List<T> {
        if (pageSize <= 0) return items
        if (page < 0) return emptyList()
        val fromIndexLong = page.toLong() * pageSize.toLong()
        if (fromIndexLong >= items.size) return emptyList()
        val fromIndex = fromIndexLong.toInt()
        val toIndex = (fromIndexLong + pageSize.toLong()).coerceAtMost(items.size.toLong()).toInt()
        return items.subList(fromIndex, toIndex)
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {

        @Volatile
        private var lastBrowsedParentId: String? = null

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val isAllowed = controller.packageName == packageName ||
                session.isMediaNotificationController(controller) ||
                session.isAutomotiveController(controller) ||
                session.isAutoCompanionController(controller) ||
                controller.isTrusted
            if (!isAllowed) {
                return MediaSession.ConnectionResult.reject()
            }
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                .buildUpon()
                .add(CMD_TOGGLE_SHUFFLE)
                .add(CMD_CYCLE_REPEAT)
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            val p = player ?: return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_UNKNOWN))
            return when (customCommand.customAction) {
                CMD_TOGGLE_SHUFFLE.customAction -> {
                    p.shuffleModeEnabled = !p.shuffleModeEnabled
                    Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                CMD_CYCLE_REPEAT.customAction -> {
                    p.repeatMode = when (p.repeatMode) {
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_OFF
                        else -> Player.REPEAT_MODE_ALL
                    }
                    Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                else -> super.onCustomCommand(session, controller, customCommand, args)
            }
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> = serviceScope.future(Dispatchers.IO) {
            refreshUpstreamClient()
            val root = BrowseTreeMapper.folderItem(BrowseTreeMapper.ROOT_ID, getString(R.string.app_name))
            LibraryResult.ofItem(root, params)
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = serviceScope.future(Dispatchers.IO) {
            val dao = appContainer.database.dao()
            val server = dao.getActiveServer()
            val offlineMode = appContainer.settings.settingsFlow.first().offlineMode
            val cachedKeys = if (offlineMode || parentId == BrowseTreeMapper.NODE_OFFLINE) {
                appContainer.audioCacheManager.listCachedKeys()
            } else {
                emptySet()
            }

            val items: List<MediaItem> = when {
                parentId == BrowseTreeMapper.ROOT_ID -> listOf(
                    BrowseTreeMapper.folderItem(BrowseTreeMapper.NODE_PLAYLISTS, getString(R.string.tab_library)),
                    BrowseTreeMapper.folderItem(BrowseTreeMapper.NODE_RECENT, getString(R.string.auto_recent)),
                    BrowseTreeMapper.folderItem(BrowseTreeMapper.NODE_OFFLINE, getString(R.string.auto_offline)),
                )
                server == null -> emptyList()
                parentId == BrowseTreeMapper.NODE_PLAYLISTS -> {
                    dao.getPlaylists(server.id)
                        .filter { pl ->
                            pl.syncedTrackCount > 0 && (
                                !offlineMode || dao.getPlaylistTracks(server.id, pl.id)
                                    .any { it.isAudio && cachedKeys.contains(appContainer.audioCacheManager.cacheKeyFor(server.id, it.id)) }
                                )
                        }
                        .map { BrowseTreeMapper.playlistItem(server.baseUrl, it) }
                }
                parentId == BrowseTreeMapper.NODE_RECENT -> {
                    lastBrowsedParentId = parentId
                    dao.getRecentTracks(server.id, 100)
                        .filter { it.isAudio && (!offlineMode || cachedKeys.contains(appContainer.audioCacheManager.cacheKeyFor(server.id, it.id))) }
                        .map { BrowseTreeMapper.trackItem(server.baseUrl, it) }
                }
                parentId == BrowseTreeMapper.NODE_OFFLINE -> {
                    lastBrowsedParentId = parentId
                    dao.getAllTracks(server.id, 20000)
                        .filter { it.isAudio && cachedKeys.contains(appContainer.audioCacheManager.cacheKeyFor(server.id, it.id)) }
                        .map { BrowseTreeMapper.trackItem(server.baseUrl, it) }
                }
                else -> {
                    val parsed = BrowseTreeMapper.parsePlaylistMediaId(parentId)
                    if (parsed != null) {
                        lastBrowsedParentId = parentId
                        val (sId, plId) = parsed
                        val plServer = dao.getServerById(sId) ?: server
                        dao.getPlaylistTracks(sId, plId)
                            .filter { it.isAudio && (!offlineMode || cachedKeys.contains(appContainer.audioCacheManager.cacheKeyFor(sId, it.id))) }
                            .map { BrowseTreeMapper.trackItem(plServer.baseUrl, it) }
                    } else {
                        emptyList()
                    }
                }
            }

            val paged = paginate(items, page, pageSize)
            LibraryResult.ofItemList(ImmutableList.copyOf(paged), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = serviceScope.future(Dispatchers.IO) {
            val dao = appContainer.database.dao()
            val trackRef = BrowseTreeMapper.parseTrackMediaId(mediaId)
            if (trackRef != null) {
                val server = dao.getServerById(trackRef.first)
                val track = dao.getTrackById(trackRef.first, trackRef.second)
                if (server != null && track != null) {
                    return@future LibraryResult.ofItem(BrowseTreeMapper.trackItem(server.baseUrl, track), null)
                }
            }
            val plRef = BrowseTreeMapper.parsePlaylistMediaId(mediaId)
            if (plRef != null) {
                val server = dao.getServerById(plRef.first)
                val pl = dao.getPlaylist(plRef.first, plRef.second)
                if (server != null && pl != null) {
                    return@future LibraryResult.ofItem(BrowseTreeMapper.playlistItem(server.baseUrl, pl), null)
                }
            }
            LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaItemsWithStartPosition> = serviceScope.future(Dispatchers.IO) {
            refreshUpstreamClient()
            val dao = appContainer.database.dao()
            val isSelf = controller.packageName == packageName

            if (mediaItems.size == 1 && (!isSelf || mediaItems[0].localConfiguration?.uri == null)) {
                val trackRef = BrowseTreeMapper.parseTrackMediaId(mediaItems[0].mediaId)
                if (trackRef != null) {
                    val (serverId, trackId) = trackRef
                    val server = dao.getServerById(serverId)
                    if (server != null) {
                        val offlineMode = appContainer.settings.settingsFlow.first().offlineMode
                        val cachedKeys = if (offlineMode || lastBrowsedParentId == BrowseTreeMapper.NODE_OFFLINE) {
                            appContainer.audioCacheManager.listCachedKeys()
                        } else {
                            emptySet()
                        }
                        val browsed = lastBrowsedParentId
                        var tracks = when {
                            browsed == BrowseTreeMapper.NODE_OFFLINE -> {
                                dao.getAllTracks(serverId, 20000)
                                    .filter { it.isAudio && cachedKeys.contains(appContainer.audioCacheManager.cacheKeyFor(serverId, it.id)) }
                            }
                            browsed == BrowseTreeMapper.NODE_RECENT -> {
                                dao.getRecentTracks(serverId, 100)
                                    .filter { it.isAudio && (!offlineMode || cachedKeys.contains(appContainer.audioCacheManager.cacheKeyFor(serverId, it.id))) }
                            }
                            browsed != null && BrowseTreeMapper.parsePlaylistMediaId(browsed)?.first == serverId -> {
                                val plId = BrowseTreeMapper.parsePlaylistMediaId(browsed)!!.second
                                dao.getPlaylistTracks(serverId, plId)
                                    .filter { it.isAudio && (!offlineMode || cachedKeys.contains(appContainer.audioCacheManager.cacheKeyFor(serverId, it.id))) }
                            }
                            else -> emptyList()
                        }
                        if (tracks.none { it.id == trackId }) {
                            val fallbackPlaylistId = dao.findFirstPlaylistIdForTrack(serverId, trackId)
                            tracks = if (fallbackPlaylistId != null) {
                                dao.getPlaylistTracks(serverId, fallbackPlaylistId)
                                    .filter { it.isAudio && (!offlineMode || cachedKeys.contains(appContainer.audioCacheManager.cacheKeyFor(serverId, it.id))) }
                            } else if (offlineMode) {
                                dao.getAllTracks(serverId, 20000)
                                    .filter { it.isAudio && cachedKeys.contains(appContainer.audioCacheManager.cacheKeyFor(serverId, it.id)) }
                            } else {
                                emptyList()
                            }
                        }
                        if (tracks.none { it.id == trackId } && offlineMode) {
                            tracks = dao.getAllTracks(serverId, 20000)
                                .filter { it.isAudio && cachedKeys.contains(appContainer.audioCacheManager.cacheKeyFor(serverId, it.id)) }
                        }
                        val targetIdx = tracks.indexOfFirst { it.id == trackId }
                        if (tracks.isNotEmpty() && targetIdx >= 0) {
                            val items = tracks.map { BrowseTreeMapper.trackItem(server.baseUrl, it) }
                            return@future MediaItemsWithStartPosition(items, targetIdx, startPositionMs)
                        }
                    }
                }
            }

            val resolved = mutableListOf<MediaItem>()
            for (item in mediaItems) {
                if (isSelf && item.localConfiguration?.uri != null) {
                    resolved.add(item)
                    continue
                }
                val trackRef = BrowseTreeMapper.parseTrackMediaId(item.mediaId)
                if (trackRef != null) {
                    val server = dao.getServerById(trackRef.first)
                    val track = dao.getTrackById(trackRef.first, trackRef.second)
                    if (server != null && track != null) {
                        resolved.add(BrowseTreeMapper.trackItem(server.baseUrl, track))
                    }
                }
            }
            val safeIdx = startIndex.coerceIn(0, (resolved.size - 1).coerceAtLeast(0))
            MediaItemsWithStartPosition(resolved, safeIdx, startPositionMs)
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = serviceScope.future(Dispatchers.IO) {
            refreshUpstreamClient()
            val dao = appContainer.database.dao()
            val isSelf = controller.packageName == packageName
            val resolved = mutableListOf<MediaItem>()
            for (item in mediaItems) {
                if (isSelf && item.localConfiguration?.uri != null) {
                    resolved.add(item)
                    continue
                }
                val trackRef = BrowseTreeMapper.parseTrackMediaId(item.mediaId)
                if (trackRef != null) {
                    val server = dao.getServerById(trackRef.first)
                    val track = dao.getTrackById(trackRef.first, trackRef.second)
                    if (server != null && track != null) {
                        resolved.add(BrowseTreeMapper.trackItem(server.baseUrl, track))
                    }
                }
            }
            resolved
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> = serviceScope.future(Dispatchers.IO) {
            val server = appContainer.database.dao().getActiveServer()
            val sanitized = BrowseTreeMapper.sanitizeFtsQuery(query)
            val count = if (server != null && sanitized.isNotEmpty()) {
                appContainer.database.dao().searchTracksFts(server.id, sanitized, 50).size
            } else {
                0
            }
            session.notifySearchResultChanged(browser, query, count, params)
            LibraryResult.ofVoid()
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = serviceScope.future(Dispatchers.IO) {
            val server = appContainer.database.dao().getActiveServer()
            val offlineMode = appContainer.settings.settingsFlow.first().offlineMode
            val cachedKeys = if (offlineMode) appContainer.audioCacheManager.listCachedKeys() else emptySet()
            val sanitized = BrowseTreeMapper.sanitizeFtsQuery(query)
            val items = if (server != null && sanitized.isNotEmpty()) {
                appContainer.database.dao().searchTracksFts(server.id, sanitized, 100)
                    .filter { it.isAudio && (!offlineMode || cachedKeys.contains(appContainer.audioCacheManager.cacheKeyFor(server.id, it.id))) }
                    .map { BrowseTreeMapper.trackItem(server.baseUrl, it) }
            } else {
                emptyList()
            }
            val paged = paginate(items, page, pageSize)
            LibraryResult.ofItemList(ImmutableList.copyOf(paged), params)
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaItemsWithStartPosition> = serviceScope.future(Dispatchers.IO) {
            refreshUpstreamClient()
            val dao = appContainer.database.dao()
            val resume = appContainer.settings.loadResumeState()
            val offlineMode = appContainer.settings.settingsFlow.first().offlineMode
            val cachedKeys = if (offlineMode) appContainer.audioCacheManager.listCachedKeys() else emptySet()
            val server = resume.serverId?.let { dao.getServerById(it) } ?: dao.getActiveServer()
            if (server == null) {
                return@future MediaItemsWithStartPosition(emptyList(), 0, 0L)
            }
            val tracks = if (resume.playlistId != null) {
                dao.getPlaylistTracks(server.id, resume.playlistId)
            } else {
                dao.getRecentTracks(server.id, 50)
            }.filter { it.isAudio && (!offlineMode || cachedKeys.contains(appContainer.audioCacheManager.cacheKeyFor(server.id, it.id))) }
            val items = tracks.map { BrowseTreeMapper.trackItem(server.baseUrl, it) }
            val safeIdx = resume.trackIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
            MediaItemsWithStartPosition(items, safeIdx, resume.positionMs)
        }
    }
}
