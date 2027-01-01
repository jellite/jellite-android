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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
    private val lock = Any()
    private var lookaheadJob: Job? = null
    private var pinJob: Job? = null

    private val _pinProgress = MutableStateFlow<Pair<String, Float>?>(null)
    val pinProgress: StateFlow<Pair<String, Float>?> = _pinProgress.asStateFlow()

    fun isOnWifi(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        } catch (_: SecurityException) {
            false
        }
    }

    fun prefetchUpcoming(
        upstreamClient: OkHttpClient,
        queueTargets: List<PrefetchTarget>,
        currentIndex: Int,
        lookaheadCount: Int,
        wifiOnly: Boolean,
    ) {
        synchronized(lock) {
            lookaheadJob?.cancel()
            lookaheadJob = null
            if (lookaheadCount == 0 ||
                (lookaheadCount < 0 && lookaheadCount != LookaheadPlanner.ALL) ||
                (wifiOnly && !isOnWifi())
            ) {
                return
            }

            lookaheadJob = scope.launch(Dispatchers.IO) {
                val keys = queueTargets.map { it.cacheKey }
                val cached = keys.filter { cacheManager.isCached(it) }.toSet()
                val nextKeys = LookaheadPlanner.selectNextTrackIds(keys, currentIndex, lookaheadCount, cached)
                if (nextKeys.isEmpty()) return@launch

                val byKey = queueTargets.associateBy { it.cacheKey }
                val targets = nextKeys.mapNotNull { byKey[it] }

                val dataSource = cacheManager.buildCacheDataSource(upstreamClient)
                for (target in targets) {
                    currentCoroutineContext().ensureActive()
                    try {
                        val spec = DataSpec.Builder()
                            .setUri(Uri.parse(target.streamUrl))
                            .setKey(target.cacheKey)
                            .build()
                        CacheWriter(dataSource, spec, null, null).cache()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Best-effort prefetch; ignore transient network drops
                    }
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
        if (tracks.isEmpty()) {
            synchronized(lock) {
                pinJob?.cancel()
                pinJob = null
            }
            _pinProgress.value = null
            return
        }
        lateinit var job: Job
        synchronized(lock) {
            pinJob?.cancel()
            job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                val dataSource = cacheManager.buildCacheDataSource(upstreamClient)
                try {
                    tracks.forEachIndexed { idx, track ->
                        currentCoroutineContext().ensureActive()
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
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Stop quietly on error
                } finally {
                    synchronized(lock) {
                        if (pinJob === job) {
                            _pinProgress.value = null
                        }
                    }
                }
            }
            pinJob = job
            job.start()
        }
    }

    fun cancelAll() {
        synchronized(lock) {
            lookaheadJob?.cancel()
            lookaheadJob = null
            pinJob?.cancel()
            pinJob = null
        }
        _pinProgress.value = null
    }
}
