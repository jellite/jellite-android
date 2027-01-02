package com.mobulum.jellite

import android.content.ComponentName
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.mobulum.jellite.data.PlayerSettings
import com.mobulum.jellite.data.db.PlaylistEntity
import com.mobulum.jellite.playback.BrowseTreeMapper
import com.mobulum.jellite.playback.JelliteMediaLibraryService
import com.mobulum.jellite.ui.LibraryScreen
import com.mobulum.jellite.ui.NowPlayingSheet
import com.mobulum.jellite.ui.PlaylistDetailScreen
import com.mobulum.jellite.ui.SearchScreen
import com.mobulum.jellite.ui.ServersScreen
import com.mobulum.jellite.ui.theme.JelliteTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        val container = (application as JelliteApp).container
        container.reviewManager.recordAppLaunch()
        setContent {
            JelliteTheme {
                JelliteRoot(container)
            }
        }
    }
}

private enum class RootTab(val route: String, val labelRes: Int) {
    LIBRARY("library", R.string.tab_library),
    SEARCH("search", R.string.tab_search),
    SERVERS("servers", R.string.tab_servers),
}

private fun navigateToTab(navController: NavHostController, tab: RootTab) {
    val currentRoute = navController.currentDestination?.route
    if (currentRoute == tab.route) return
    if (tab == RootTab.LIBRARY) {
        if (!navController.popBackStack(RootTab.LIBRARY.route, inclusive = false)) {
            navController.navigate(RootTab.LIBRARY.route) {
                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                launchSingleTop = true
                restoreState = false
            }
        }
    } else {
        navController.navigate(tab.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
}

@Composable
private fun JelliteRoot(container: AppContainer) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val uiScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val showMessage: (String) -> Unit = { message ->
        uiScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }
    val activeServer by container.activeServer.collectAsStateWithLifecycle()
    val settings by container.playerSettings.collectAsStateWithLifecycle()
    val isOnline by container.networkMonitor.isOnline.collectAsStateWithLifecycle()
    var showOfflinePrompt by rememberSaveable { mutableStateOf(false) }
    var dismissedWhileOffline by rememberSaveable { mutableStateOf(false) }
    var cachedTrackCountForDialog by remember { mutableIntStateOf(0) }

    LaunchedEffect(isOnline, settings.offlineMode, activeServer?.id) {
        if (isOnline) {
            dismissedWhileOffline = false
            showOfflinePrompt = false
        } else if (!settings.offlineMode && !dismissedWhileOffline) {
            val server = activeServer
            val count = if (server != null) {
                withContext(Dispatchers.IO) {
                    val cachedKeys = container.audioCacheManager.listCachedKeys()
                    container.database.dao().getAllTracks(server.id, 20000)
                        .count { it.isAudio && cachedKeys.contains(container.audioCacheManager.cacheKeyFor(server.id, it.id)) }
                }
            } else {
                0
            }
            cachedTrackCountForDialog = count
            showOfflinePrompt = true
        }
    }

    var controller by remember { mutableStateOf<MediaController?>(null) }
    var currentItem by remember { mutableStateOf<MediaItem?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var showNowPlaying by remember { mutableStateOf(false) }
    var playbackVersion by remember { mutableLongStateOf(0L) }
    var activeQueuePlaylistId by remember { mutableStateOf<String?>(null) }
    var pendingAutoPlayPlaylistId by remember { mutableStateOf<String?>(null) }
    var activeQueueShuffle by remember { mutableStateOf<Boolean?>(null) }

    val watchedPlaylistId = pendingAutoPlayPlaylistId ?: activeQueuePlaylistId
    val watchedTracks by remember(activeServer?.id, watchedPlaylistId) {
        val serverId = activeServer?.id
        if (serverId != null && watchedPlaylistId != null) {
            container.database.dao().observePlaylistTracks(serverId, watchedPlaylistId)
        } else {
            flowOf(emptyList())
        }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    LaunchedEffect(watchedTracks, controller, activeServer?.id, pendingAutoPlayPlaylistId, activeQueuePlaylistId, settings.offlineMode) {
        val mc = controller ?: return@LaunchedEffect
        val server = activeServer ?: return@LaunchedEffect
        val cachedKeys = if (settings.offlineMode) {
            withContext(Dispatchers.IO) { container.audioCacheManager.listCachedKeys() }
        } else {
            emptySet()
        }
        val audioTracks = watchedTracks.filter {
            it.isAudio && (!settings.offlineMode || cachedKeys.contains(container.audioCacheManager.cacheKeyFor(server.id, it.id)))
        }
        if (audioTracks.isEmpty()) return@LaunchedEffect

        val pendingId = pendingAutoPlayPlaylistId
        if (pendingId != null) {
            val items = audioTracks.map { BrowseTreeMapper.trackItem(server.baseUrl, it) }
            val explicitShuffle = activeQueueShuffle
            activeQueuePlaylistId = pendingId
            pendingAutoPlayPlaylistId = null
            activeQueueShuffle = null
            if (explicitShuffle != null) {
                mc.shuffleModeEnabled = explicitShuffle
            }
            mc.setMediaItems(items, 0, 0L)
            mc.prepare()
            mc.play()
            return@LaunchedEffect
        }

        if (activeQueuePlaylistId != null) {
            val existingIds = HashSet<String>(mc.mediaItemCount)
            for (i in 0 until mc.mediaItemCount) {
                existingIds.add(mc.getMediaItemAt(i).mediaId)
            }
            val matchesCurrentQueue = mc.mediaItemCount > 0 &&
                audioTracks.any { BrowseTreeMapper.trackMediaId(server.id, it.id) in existingIds }
            if (!matchesCurrentQueue) {
                activeQueuePlaylistId = null
                return@LaunchedEffect
            }
            val delta = audioTracks
                .filter { BrowseTreeMapper.trackMediaId(server.id, it.id) !in existingIds }
                .map { BrowseTreeMapper.trackItem(server.baseUrl, it) }
            if (delta.isNotEmpty()) {
                mc.addMediaItems(delta)
            }
        }
    }

    DisposableEffect(context) {
        val token = SessionToken(context, ComponentName(context, JelliteMediaLibraryService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        var listener: Player.Listener? = null
        var lastCountedMediaId: String? = null
        future.addListener(
            {
                val mc = try {
                    future.get()
                } catch (_: ExecutionException) {
                    return@addListener
                } catch (_: CancellationException) {
                    return@addListener
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return@addListener
                }
                controller = mc
                currentItem = mc.currentMediaItem
                isPlaying = mc.isPlaying
                listener = object : Player.Listener {
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        currentItem = mediaItem
                        playbackVersion++
                        val mediaId = mediaItem?.mediaId
                        if (mc.isPlaying && mediaId != null && mediaId != lastCountedMediaId) {
                            lastCountedMediaId = mediaId
                            container.reviewManager.recordTrackPlayed()
                        }
                    }

                    override fun onIsPlayingChanged(playing: Boolean) {
                        isPlaying = playing
                        playbackVersion++
                        val mediaId = mc.currentMediaItem?.mediaId
                        if (playing && mediaId != null && mediaId != lastCountedMediaId) {
                            lastCountedMediaId = mediaId
                            container.reviewManager.recordTrackPlayed()
                        }
                    }

                    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                        playbackVersion++
                    }

                    override fun onRepeatModeChanged(repeatMode: Int) {
                        playbackVersion++
                    }
                }
                mc.addListener(listener!!)
            },
            ContextCompat.getMainExecutor(context),
        )
        onDispose {
            listener?.let { controller?.removeListener(it) }
            MediaController.releaseFuture(future)
            controller = null
        }
    }

    LaunchedEffect(activeServer?.id, currentItem != null, showNowPlaying, showOfflinePrompt) {
        if (activeServer != null && currentItem != null && !showNowPlaying && !showOfflinePrompt) {
            (context as? android.app.Activity)?.let {
                container.reviewManager.maybeRequestReview(
                    activity = it,
                    hasActiveServer = true,
                    hasBlockingOverlay = false,
                )
            }
        }
    }

    val playQueue: (List<MediaItem>, Int, Boolean?, String?) -> Unit = { items, startIndex, shuffle, sourcePlaylistId ->
        pendingAutoPlayPlaylistId = null
        activeQueuePlaylistId = sourcePlaylistId
        activeQueueShuffle = shuffle
        controller?.let { mc ->
            if (shuffle != null) {
                mc.shuffleModeEnabled = shuffle
            }
            mc.setMediaItems(items, startIndex, 0L)
            mc.prepare()
            mc.play()
        }
    }

    val playAllCachedTracks: () -> Unit = {
        val server = activeServer
        if (server == null) {
            showMessage(context.getString(R.string.error_offline_no_cached_tracks))
        } else {
            uiScope.launch {
                val items = withContext(Dispatchers.IO) {
                    val cachedKeys = container.audioCacheManager.listCachedKeys()
                    container.database.dao().getAllTracks(server.id, 20000)
                        .filter { it.isAudio && cachedKeys.contains(container.audioCacheManager.cacheKeyFor(server.id, it.id)) }
                        .map { BrowseTreeMapper.trackItem(server.baseUrl, it) }
                }
                if (items.isEmpty()) {
                    showMessage(context.getString(R.string.error_offline_no_cached_tracks))
                } else {
                    playQueue(items, 0, false, null)
                }
            }
        }
    }

    val playPlaylistLive: (PlaylistEntity, Boolean?, Boolean) -> Unit = { playlist, shuffle, syncRemaining ->
        val server = activeServer
        if (server != null) {
            if (settings.offlineMode) {
                uiScope.launch {
                    val items = withContext(Dispatchers.IO) {
                        val cachedKeys = container.audioCacheManager.listCachedKeys()
                        container.database.dao().getPlaylistTracks(server.id, playlist.id)
                            .filter { it.isAudio && cachedKeys.contains(container.audioCacheManager.cacheKeyFor(server.id, it.id)) }
                            .map { BrowseTreeMapper.trackItem(server.baseUrl, it) }
                    }
                    if (items.isEmpty()) {
                        showMessage(context.getString(R.string.error_offline_no_cached_tracks))
                    } else {
                        playQueue(items, 0, shuffle, null)
                    }
                }
            } else {
                activeQueueShuffle = shuffle
                activeQueuePlaylistId = null
                pendingAutoPlayPlaylistId = playlist.id
                val needsSync = playlist.syncedTrackCount == 0 ||
                    playlist.syncedTrackCount < playlist.trackCount ||
                    syncRemaining
                if (needsSync) {
                    container.syncManager.startSyncPlaylistFirst(
                        server = server,
                        priorityPlaylistId = playlist.id,
                        thenSyncRemainingEnabled = syncRemaining,
                    )
                }
            }
        }
    }

    val backStack by navController.currentBackStackEntryAsState()
    val route = backStack?.destination?.route

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            Column {
                val item = currentItem
                if (item != null) {
                    Surface(
                        tonalElevation = 6.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showNowPlaying = true },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.mediaMetadata.title?.toString().orEmpty(),
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = item.mediaMetadata.artist?.toString().orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row {
                                IconButton(
                                    onClick = {
                                        controller?.let { if (it.isPlaying) it.pause() else it.play() }
                                    },
                                ) {
                                    Icon(
                                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = null,
                                    )
                                }
                                IconButton(onClick = { controller?.seekToNextMediaItem() }) {
                                    Icon(Icons.Default.SkipNext, contentDescription = null)
                                }
                            }
                        }
                    }
                }

                NavigationBar {
                    RootTab.entries.forEach { tab ->
                        val icon = when (tab) {
                            RootTab.LIBRARY -> Icons.Default.LibraryMusic
                            RootTab.SEARCH -> Icons.Default.Search
                            RootTab.SERVERS -> Icons.Default.Cloud
                        }
                        NavigationBarItem(
                            selected = route?.startsWith(tab.route) == true,
                            onClick = { navigateToTab(navController, tab) },
                            icon = { Icon(icon, contentDescription = null) },
                            label = { Text(stringResource(tab.labelRes)) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
        ) {
            if (settings.offlineMode) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.CloudOff, contentDescription = null)
                            Text(
                                text = stringResource(R.string.offline_banner_text),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(
                            onClick = {
                                container.appScope.launch { container.settings.updateOfflineMode(false) }
                            },
                        ) {
                            Text(stringResource(R.string.offline_banner_disable))
                        }
                    }
                }
            }

            NavHost(
                navController = navController,
                startDestination = RootTab.LIBRARY.route,
                modifier = Modifier.weight(1f),
            ) {
                composable(RootTab.LIBRARY.route) {
                    LibraryScreen(
                        container = container,
                        activeServer = activeServer,
                        onOpenPlaylist = { playlistId ->
                            navController.navigate("library/playlist/$playlistId")
                        },
                        onOpenServers = { navigateToTab(navController, RootTab.SERVERS) },
                        onPlayPlaylist = { playlist -> playPlaylistLive(playlist, null, false) },
                        onShowMessage = showMessage,
                    )
                }
                composable(
                    route = "library/playlist/{playlistId}",
                    arguments = listOf(navArgument("playlistId") { type = NavType.StringType }),
                ) { entry ->
                    val playlistId = entry.arguments?.getString("playlistId").orEmpty()
                    PlaylistDetailScreen(
                        container = container,
                        activeServer = activeServer,
                        playlistId = playlistId,
                        offlineMode = settings.offlineMode,
                        onBack = { navController.popBackStack() },
                        onPlayQueue = playQueue,
                        onShowMessage = showMessage,
                    )
                }
                composable(RootTab.SEARCH.route) {
                    SearchScreen(
                        container = container,
                        activeServer = activeServer,
                        offlineMode = settings.offlineMode,
                        onPlayQueue = { items, startIndex, shuffle ->
                            playQueue(items, startIndex, shuffle, null)
                        },
                        onShowMessage = showMessage,
                    )
                }
                composable(RootTab.SERVERS.route) {
                    ServersScreen(
                        container = container,
                        onSyncAndOpenLibrary = { server ->
                            container.syncManager.startSyncSelected(server)
                            navigateToTab(navController, RootTab.LIBRARY)
                        },
                        onServerConnected = { server ->
                            container.syncManager.startCatalogRefresh(server, force = true)
                            navigateToTab(navController, RootTab.LIBRARY)
                        },
                        onShowMessage = showMessage,
                    )
                }
            }
        }
    }

    if (showOfflinePrompt) {
        AlertDialog(
            onDismissRequest = {
                showOfflinePrompt = false
                dismissedWhileOffline = true
            },
            icon = { Icon(Icons.Default.CloudOff, contentDescription = null) },
            title = { Text(stringResource(R.string.offline_dialog_title)) },
            text = { Text(stringResource(R.string.offline_dialog_message, cachedTrackCountForDialog)) },
            confirmButton = {
                Button(
                    onClick = {
                        showOfflinePrompt = false
                        container.appScope.launch { container.settings.updateOfflineMode(true) }
                        playAllCachedTracks()
                    },
                ) {
                    Text(stringResource(R.string.offline_dialog_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showOfflinePrompt = false
                        dismissedWhileOffline = true
                    },
                ) {
                    Text(stringResource(R.string.offline_dialog_dismiss))
                }
            },
        )
    }

    if (showNowPlaying && currentItem != null && controller != null) {
        NowPlayingSheet(
            container = container,
            activeServer = activeServer,
            controller = controller!!,
            currentItem = currentItem!!,
            isPlaying = isPlaying,
            playbackVersion = playbackVersion,
            onDismiss = { showNowPlaying = false },
        )
    }
}
