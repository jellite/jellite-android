package com.mobulum.jellite.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheWriter
import com.mobulum.jellite.data.api.JellyfinApiClient
import com.mobulum.jellite.data.db.ServerProfileEntity
import com.mobulum.jellite.data.db.TrackEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

data class PrefetchTarget(
    val cacheKey: String,
    val streamUrl: String,
)

@OptIn(UnstableApi::class)
class LookaheadPrefetcher(
    private val context: Context,
    private val cacheManager: AudioCacheManager,
    private val scope: CoroutineScope,
) {
    private var lookaheadJob: Job? = null
    private var pinJob: Job? = null

    private val _pinProgress = MutableStateFlow<Pair<String, Float>?>(null)
    val pinProgress: StateFlow<Pair<String, Float>?> = _pinProgress.asStateFlow()

    fun isOnWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    fun prefetchUpcoming(
        upstreamClient: OkHttpClient,
        queueTargets: List<PrefetchTarget>,
        currentIndex: Int,
        lookaheadCount: Int,
        wifiOnly: Boolean,
    ) {
        lookaheadJob?.cancel()
        if (lookaheadCount == 0 ||
            (lookaheadCount < 0 && lookaheadCount != LookaheadPlanner.ALL) ||
            (wifiOnly && !isOnWifi())
        ) {
            return
        }

        val keys = queueTargets.map { it.cacheKey }
        val cached = keys.filter { cacheManager.isCached(it) }.toSet()
        val nextKeys = LookaheadPlanner.selectNextTrackIds(keys, currentIndex, lookaheadCount, cached)
        if (nextKeys.isEmpty()) return

        val byKey = queueTargets.associateBy { it.cacheKey }
        val targets = nextKeys.mapNotNull { byKey[it] }

        lookaheadJob = scope.launch(Dispatchers.IO) {
            val dataSource = cacheManager.buildCacheDataSourceFactory(upstreamClient).createDataSource()
            for (target in targets) {
                currentCoroutineContext().ensureActive()
                try {
                    val spec = DataSpec.Builder()
                        .setUri(Uri.parse(target.streamUrl))
                        .setKey(target.cacheKey)
                        .build()
                    CacheWriter(dataSource, spec, null, null).cache()
                } catch (_: Exception) {
                    // Best-effort prefetch; ignore network drops/cancellations
                }
            }
        }
    }

    fun prefetchPlaylist(
        playlistId: String,
        server: ServerProfileEntity,
        tracks: List<TrackEntity>,
        upstreamClient: OkHttpClient,
    ) {
        pinJob?.cancel()
        if (tracks.isEmpty()) return
        pinJob = scope.launch(Dispatchers.IO) {
            val dataSource = cacheManager.buildCacheDataSourceFactory(upstreamClient).createDataSource()
            try {
                tracks.forEachIndexed { idx, track ->
                    val key = cacheManager.cacheKeyFor(server.id, track.id)
                    if (!cacheManager.isCached(key)) {
                        val spec = DataSpec.Builder()
                            .setUri(Uri.parse(JellyfinApiClient.streamUrl(server.baseUrl, track.id)))
                            .setKey(key)
                            .build()
                        CacheWriter(dataSource, spec, null, null).cache()
                    }
                    _pinProgress.value = playlistId to ((idx + 1).toFloat() / tracks.size.toFloat())
                }
            } catch (_: Exception) {
                // Stop quietly on cancellation or error
            } finally {
                _pinProgress.value = null
            }
        }
    }

    fun cancelAll() {
        lookaheadJob?.cancel()
        pinJob?.cancel()
    }
}
