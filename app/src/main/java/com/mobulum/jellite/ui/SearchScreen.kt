package com.mobulum.jellite.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import com.mobulum.jellite.AppContainer
import com.mobulum.jellite.R
import com.mobulum.jellite.data.db.ServerProfileEntity
import com.mobulum.jellite.data.db.TrackEntity
import com.mobulum.jellite.playback.BrowseTreeMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun SearchScreen(
    container: AppContainer,
    activeServer: ServerProfileEntity?,
    offlineMode: Boolean = false,
    onPlayQueue: (List<MediaItem>, Int, Boolean?) -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val observedServer by container.activeServer.collectAsStateWithLifecycle()
    val currentServer = activeServer ?: observedServer
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<TrackEntity>>(emptyList()) }
    val cachedKeys by produceState(initialValue = emptySet<String>(), offlineMode, results.size) {
        value = withContext(Dispatchers.IO) { container.audioCacheManager.listCachedKeys() }
    }
    val playableResults = remember(results, offlineMode, cachedKeys, currentServer?.id) {
        val server = currentServer
        results.filter {
            it.isAudio && (!offlineMode || (server != null && cachedKeys.contains(container.audioCacheManager.cacheKeyFor(server.id, it.id))))
        }
    }

    LaunchedEffect(query, currentServer?.id) {
        val server = currentServer ?: run {
            results = emptyList()
            return@LaunchedEffect
        }
        val fts = BrowseTreeMapper.sanitizeFtsQuery(query)
        if (fts.isBlank()) {
            results = emptyList()
            return@LaunchedEffect
        }
        delay(150L)
        results = withContext(Dispatchers.IO) {
            container.database.dao().searchTracksFts(server.id, fts, 100)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.tab_search), style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            placeholder = { Text(stringResource(R.string.search_hint)) },
        )

        if (results.isEmpty() && query.isNotBlank()) {
            Text(stringResource(R.string.search_empty), style = MaterialTheme.typography.bodyMedium)
        }

        val server = currentServer
        if (server != null) {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(
                    items = results,
                    key = { _, t -> "${t.serverId}:${t.id}" },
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
                        val playableIdx = playableResults.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
                        val items = playableResults.map { BrowseTreeMapper.trackItem(server.baseUrl, it) }
                        onPlayQueue(items, playableIdx, null)
                    }
                }
            }
        }
    }
}
