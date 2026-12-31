package com.mobulum.jellite.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.Call
import okhttp3.OkHttpClient
import java.io.File

@OptIn(UnstableApi::class)
class AudioCacheManager(
    context: Context,
    maxBytes: Long = DEFAULT_MAX_BYTES,
) {
    private val cacheDir = File(context.cacheDir, "audio_cache").apply { mkdirs() }
    private val databaseProvider = StandaloneDatabaseProvider(context.applicationContext)

    @Volatile
    var simpleCache: SimpleCache = createCache(maxBytes)
        private set

    private fun createCache(maxBytes: Long): SimpleCache = SimpleCache(
        cacheDir,
        LeastRecentlyUsedCacheEvictor(maxBytes),
        databaseProvider,
    )

    fun cacheKeyFor(serverId: String, trackId: String): String = "$serverId:$trackId"

    fun buildCacheDataSourceFactory(callFactory: Call.Factory): CacheDataSource.Factory {
        val upstreamFactory: DataSource.Factory = OkHttpDataSource.Factory(callFactory)
        return CacheDataSource.Factory()
            .setCache(simpleCache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun isCached(cacheKey: String): Boolean =
        try {
            val spans = simpleCache.getCachedSpans(cacheKey)
            val contentLength = simpleCache.getContentMetadata(cacheKey).get("exo_len", -1L)
            if (spans.isEmpty()) {
                false
            } else if (contentLength > 0L) {
                simpleCache.getCachedBytes(cacheKey, 0L, contentLength) >= contentLength
            } else {
                spans.sumOf { it.length } > 0L
            }
        } catch (_: Exception) {
            false
        }

    fun cachedBytes(): Long = try {
        simpleCache.cacheSpace
    } catch (_: Exception) {
        0L
    }

    fun listCachedKeys(): Set<String> = try {
        simpleCache.keys.toSet()
    } catch (_: Exception) {
        emptySet()
    }

    fun removeCachedKeys(keys: Collection<String>) {
        keys.forEach { key ->
            try {
                simpleCache.removeResource(key)
            } catch (_: Exception) {
                Unit
            }
        }
    }

    fun clearCache() {
        try {
            simpleCache.keys.toList().forEach { key ->
                simpleCache.removeResource(key)
            }
        } catch (_: Exception) {
            Unit
        }
    }

    fun release() {
        try {
            simpleCache.release()
        } catch (_: Exception) {
            Unit
        }
    }

    companion object {
        const val DEFAULT_MAX_BYTES: Long = 2L * 1024L * 1024L * 1024L // 2 GB
    }
}
