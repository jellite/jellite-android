package com.mobulum.jellite.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import com.mobulum.jellite.AppContainer
import com.mobulum.jellite.R
import com.mobulum.jellite.data.SyncState
import com.mobulum.jellite.data.db.PlaylistEntity
import com.mobulum.jellite.data.db.ServerProfileEntity
import com.mobulum.jellite.data.db.TrackEntity
import com.mobulum.jellite.playback.BrowseTreeMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun LibraryScreen(
    container: AppContainer,
    activeServer: ServerProfileEntity?,
    onOpenPlaylist: (String) -> Unit,
    onOpenServers: () -> Unit,
    onPlayPlaylist: (PlaylistEntity) -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val observedServer by container.activeServer.collectAsStateWithLifecycle()
    val currentServer = activeServer ?: observedServer
    val syncState by container.syncManager.syncState.collectAsStateWithLifecycle()
    val cacheVersion by container.syncManager.libraryCacheVersion.collectAsStateWithLifecycle()
    var lastLoadedCatalogKey by rememberSaveable { mutableStateOf<String?>(null) }

    val playlists by remember(currentServer?.id) {
        val serverId = currentServer?.id
        if (serverId != null) {
            container.database.dao().observePlaylists(serverId)
        } else {
            flowOf(emptyList())
        }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    LaunchedEffect(currentServer?.id, cacheVersion, playlists.isEmpty()) {
        val server = currentServer ?: run {
            lastLoadedCatalogKey = null
            return@LaunchedEffect
        }
        val key = "${server.id}:$cacheVersion"
        if (playlists.isEmpty() && lastLoadedCatalogKey != key) {
            // Give Room a brief window to emit cached playlists on cold launch.
            delay(500L)
            if (playlists.isEmpty() && lastLoadedCatalogKey != key) {
                lastLoadedCatalogKey = key
                container.syncManager.startCatalogRefresh(server)
            }
        }
    }

    val selectedPlaylists = remember(playlists) { playlists.filter { it.syncEnabled } }
    val availablePlaylists = remember(playlists) { playlists.filter { !it.syncEnabled } }
    val firstEnabledPlaylist = selectedPlaylists.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.tab_library), style = MaterialTheme.typography.headlineSmall)
                if (currentServer != null) {
                    Text(currentServer.name, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (currentServer != null) {
                IconButton(
                    onClick = { container.syncManager.startCatalogRefresh(currentServer, force = true) },
                    enabled = syncState !is SyncState.LoadingCatalog && syncState !is SyncState.Syncing,
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.action_reload))
                }
            }
        }

        when (val state = syncState) {
            SyncState.LoadingCatalog -> {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.sync_catalog),
                    style = MaterialTheme.typography.bodySmall,
                )
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                )
            }
            is SyncState.Syncing -> {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        val label = if (state.playlistTotal > 1) {
                            "[${state.playlistIndex}/${state.playlistTotal}] ${state.playlistName}"
                        } else {
                            state.playlistName
                        }
                        Text(
                            text = stringResource(R.string.sync_progress, label, state.loaded, state.total),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (state.total > 0) {
                            val progress = (state.loaded.toFloat() / state.total.toFloat()).coerceIn(0f, 1f)
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                            )
                        }
                    }
                    IconButton(onClick = { container.syncManager.cancelSync() }) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.action_cancel_sync),
                        )
                    }
                }
            }
            is SyncState.Error -> {
                Column(
                    modifier = Modifier.padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = state.message,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (currentServer != null) {
                        OutlinedButton(
                            onClick = { container.syncManager.startCatalogRefresh(currentServer, force = true) },
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(R.string.action_reload),
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                    }
                }
            }
            SyncState.Idle -> Unit
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (currentServer == null) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.empty_server_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.empty_server_desc), style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onOpenServers) {
                            Text(stringResource(R.string.action_add_server))
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val found = withContext(Dispatchers.IO) {
                                        container.refreshActiveServer()
                                    }
                                    if (found != null) {
                                        container.syncManager.startCatalogRefresh(found, force = true)
                                    }
                                }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(R.string.action_reload),
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                    }
                }
            }
            return@Column
        }

        if (playlists.isNotEmpty()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                shape = MaterialTheme.shapes.medium,
                tonalElevation = 2.dp,
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (firstEnabledPlaylist != null) {
                                R.string.sync_select_hint
                            } else {
                                R.string.sync_no_playlists_selected
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = { container.syncManager.startSyncSelected(currentServer) },
                        enabled = firstEnabledPlaylist != null && syncState !is SyncState.Syncing,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Sync,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.action_sync_selected),
                            maxLines = 1,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
            }
        }

        if (playlists.isEmpty()) {
            if (syncState !is SyncState.LoadingCatalog) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.empty_playlists), style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(
                        onClick = { container.syncManager.startCatalogRefresh(currentServer, force = true) },
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.action_reload),
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (selectedPlaylists.isNotEmpty()) {
                    item(key = "header_selected", contentType = "header") {
                        Text(
                            text = stringResource(R.string.section_selected_playlists),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(vertical = 2.dp),
                        )
                    }
                    itemsIndexed(
                        items = selectedPlaylists,
                        key = { _, it -> "${it.serverId}:${it.id}" },
                        contentType = { _, _ -> "playlist" },
                    ) { index, pl ->
                        val syncingThis = (syncState as? SyncState.Syncing)?.takeIf { it.playlistId == pl.id }
                        PlaylistCard(
                            playlist = pl,
                            showReorderControls = true,
                            canMoveUp = index > 0,
                            canMoveDown = index < selectedPlaylists.lastIndex,
                            syncProgress = syncingThis,
                            onToggleEnabled = { enabled ->
                                container.appScope.launch {
                                    container.database.dao().setPlaylistSyncSelection(pl.serverId, pl.id, enabled)
                                }
                            },
                            onMoveUp = {
                                if (index > 0) {
                                    val prev = selectedPlaylists[index - 1]
                                    val prevOrder = if (prev.syncOrder == pl.syncOrder) index - 1 else prev.syncOrder
                                    val curOrder = if (prev.syncOrder == pl.syncOrder) index else pl.syncOrder
                                    container.appScope.launch {
                                        container.database.dao().swapPlaylistOrder(
                                            serverId = pl.serverId,
                                            firstId = prev.id,
                                            firstOrder = prevOrder,
                                            secondId = pl.id,
                                            secondOrder = curOrder,
                                        )
                                    }
                                }
                            },
                            onMoveDown = {
                                if (index < selectedPlaylists.lastIndex) {
                                    val next = selectedPlaylists[index + 1]
                                    val curOrder = if (next.syncOrder == pl.syncOrder) index else pl.syncOrder
                                    val nextOrder = if (next.syncOrder == pl.syncOrder) index + 1 else next.syncOrder
                                    container.appScope.launch {
                                        container.database.dao().swapPlaylistOrder(
                                            serverId = pl.serverId,
                                            firstId = pl.id,
                                            firstOrder = curOrder,
                                            secondId = next.id,
                                            secondOrder = nextOrder,
                                        )
                                    }
                                }
                            },
                            onClearCache = {
                                container.appScope.launch {
                                    container.syncManager.clearPlaylistCache(
                                        serverId = pl.serverId,
                                        playlistId = pl.id,
                                        audioCacheManager = container.audioCacheManager,
                                    )
                                }
                                onShowMessage(context.getString(R.string.playlist_cache_cleared, pl.name))
                            },
                            onPlay = { onPlayPlaylist(pl) },
                            onClick = { onOpenPlaylist(pl.id) },
                        )
                    }
                }

                if (availablePlaylists.isNotEmpty()) {
                    item(key = "header_available", contentType = "header") {
                        Text(
                            text = stringResource(R.string.section_available_playlists),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = if (selectedPlaylists.isNotEmpty()) 8.dp else 2.dp, bottom = 2.dp),
                        )
                    }
                    items(
                        items = availablePlaylists,
                        key = { "${it.serverId}:${it.id}" },
                        contentType = { "playlist" },
                    ) { pl ->
                        val syncingThis = (syncState as? SyncState.Syncing)?.takeIf { it.playlistId == pl.id }
                        PlaylistCard(
                            playlist = pl,
                            showReorderControls = false,
                            canMoveUp = false,
                            canMoveDown = false,
                            syncProgress = syncingThis,
                            onToggleEnabled = { enabled ->
                                container.appScope.launch {
                                    container.database.dao().setPlaylistSyncSelection(pl.serverId, pl.id, enabled)
                                }
                            },
                            onMoveUp = {},
                            onMoveDown = {},
                            onClearCache = {
                                container.appScope.launch {
                                    container.syncManager.clearPlaylistCache(
                                        serverId = pl.serverId,
                                        playlistId = pl.id,
                                        audioCacheManager = container.audioCacheManager,
                                    )
                                }
                                onShowMessage(context.getString(R.string.playlist_cache_cleared, pl.name))
                            },
                            onPlay = { onPlayPlaylist(pl) },
                            onClick = { onOpenPlaylist(pl.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistCard(
    playlist: PlaylistEntity,
    showReorderControls: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    syncProgress: SyncState.Syncing?,
    onToggleEnabled: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onClearCache: () -> Unit,
    onPlay: () -> Unit,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = playlist.syncEnabled,
                    onCheckedChange = onToggleEnabled,
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                ) {
                    Text(
                        text = playlist.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = when {
                        playlist.syncedTrackCount == 0 ->
                            stringResource(R.string.playlist_not_synced, playlist.trackCount)
                        playlist.syncedTrackCount < playlist.trackCount ->
                            stringResource(R.string.playlist_sync_progress, playlist.syncedTrackCount, playlist.trackCount)
                        else ->
                            stringResource(R.string.playlist_track_count, playlist.syncedTrackCount)
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (showReorderControls) {
                        IconButton(
                            onClick = onMoveUp,
                            enabled = canMoveUp,
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                Icons.Default.ArrowUpward,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        IconButton(
                            onClick = onMoveDown,
                            enabled = canMoveDown,
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                Icons.Default.ArrowDownward,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    if (playlist.syncedTrackCount > 0) {
                        IconButton(
                            onClick = onClearCache,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = stringResource(R.string.action_clear_playlist_cache),
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (playlist.isPinnedOffline) {
                        Icon(
                            Icons.Default.OfflinePin,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.padding(end = 2.dp),
                        )
                    }
                    IconButton(onClick = onPlay) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = stringResource(R.string.action_play),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            if (syncProgress != null) {
                if (syncProgress.total > 0) {
                    LinearProgressIndicator(
                        progress = { (syncProgress.loaded.toFloat() / syncProgress.total.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
fun PlaylistDetailScreen(
    container: AppContainer,
    activeServer: ServerProfileEntity?,
    playlistId: String,
    offlineMode: Boolean = false,
    onBack: () -> Unit,
    onPlayQueue: (List<MediaItem>, Int, Boolean?, String?) -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val observedServer by container.activeServer.collectAsStateWithLifecycle()
    val server = activeServer ?: observedServer ?: return
    val tracks by remember(server.id, playlistId) {
        container.database.dao().observePlaylistTracks(server.id, playlistId)
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val syncState by container.syncManager.syncState.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf("") }

    val filtered = remember(tracks, filter) {
        val q = filter.trim().lowercase()
        if (q.isEmpty()) {
            tracks
        } else {
            tracks.filter {
                it.title.lowercase().contains(q) ||
                    it.artist.lowercase().contains(q) ||
                    it.album.lowercase().contains(q)
            }
        }
    }
    val cachedKeys by produceState(initialValue = emptySet<String>(), tracks.size, offlineMode) {
        value = withContext(Dispatchers.IO) { container.audioCacheManager.listCachedKeys() }
    }
    val playableFiltered = remember(filtered, offlineMode, cachedKeys) {
        filtered.filter {
            it.isAudio && (!offlineMode || cachedKeys.contains(container.audioCacheManager.cacheKeyFor(server.id, it.id)))
        }
    }
    val sourcePlaylistId = if (filter.isBlank() && !offlineMode) playlistId else null

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
            }
            Text(
                text = stringResource(R.string.playlist_track_count, filtered.size),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
        }

        val syncingThis = (syncState as? SyncState.Syncing)?.takeIf { it.playlistId == playlistId }
        if (syncingThis != null) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.playlist_sync_progress, syncingThis.loaded, syncingThis.total),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (syncingThis.total > 0) {
                    LinearProgressIndicator(
                        progress = { (syncingThis.loaded.toFloat() / syncingThis.total.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    val items = playableFiltered.map { BrowseTreeMapper.trackItem(server.baseUrl, it) }
                    onPlayQueue(items, 0, null, sourcePlaylistId)
                },
                modifier = Modifier.weight(1f),
                enabled = playableFiltered.isNotEmpty(),
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null)
                Text(stringResource(R.string.action_play))
            }
            OutlinedButton(
                onClick = {
                    val items = playableFiltered.map { BrowseTreeMapper.trackItem(server.baseUrl, it) }
                    onPlayQueue(items, 0, true, sourcePlaylistId)
                },
                modifier = Modifier.weight(1f),
                enabled = playableFiltered.isNotEmpty(),
            ) {
                Icon(Icons.Default.Shuffle, contentDescription = null)
                Text(stringResource(R.string.action_shuffle))
            }
        }

        OutlinedTextField(
            value = filter,
            onValueChange = { filter = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.search_hint)) },
        )

        LazyColumn(
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            itemsIndexed(
                items = filtered,
                key = { index, t -> "${t.serverId}:${t.id}:$index" },
                contentType = { _, _ -> "track" },
            ) { _, track ->
                val isCached = cachedKeys.contains(container.audioCacheManager.cacheKeyFor(server.id, track.id))
                TrackRow(
                    track = track,
                    isCached = isCached,
                    offlineMode = offlineMode,
                    onNonAudioClick = { onShowMessage(context.getString(R.string.error_not_audio_file)) },
                    onUnavailableOfflineClick = { onShowMessage(context.getString(R.string.error_offline_track_not_cached)) },
                ) {
                    val playableIdx = playableFiltered.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
                    val items = playableFiltered.map { BrowseTreeMapper.trackItem(server.baseUrl, it) }
                    onPlayQueue(items, playableIdx, null, sourcePlaylistId)
                }
            }
        }
    }
}

@Composable
fun TrackRow(
    track: TrackEntity,
    isCached: Boolean,
    offlineMode: Boolean = false,
    onNonAudioClick: (() -> Unit)? = null,
    onUnavailableOfflineClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val isUnavailableOffline = track.isAudio && offlineMode && !isCached
    val isPlayable = track.isAudio && !isUnavailableOffline
    Card(
        colors = if (isPlayable) {
            CardDefaults.cardColors()
        } else {
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            )
        },
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (isPlayable) 1f else 0.5f)
            .clickable {
                when {
                    !track.isAudio -> onNonAudioClick?.invoke()
                    isUnavailableOffline -> onUnavailableOfflineClick?.invoke()
                    else -> onClick()
                }
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = listOf(track.artist, track.album).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!track.isAudio) {
                Icon(
                    imageVector = Icons.Default.Movie,
                    contentDescription = stringResource(R.string.error_not_audio_file),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (isUnavailableOffline) {
                Icon(
                    imageVector = Icons.Default.CloudOff,
                    contentDescription = stringResource(R.string.error_offline_track_not_cached),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (isCached) {
                Icon(
                    imageVector = Icons.Default.CloudDone,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                )
            }
        }
    }
}
