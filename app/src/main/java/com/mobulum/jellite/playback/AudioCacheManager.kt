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
import java.io.File

@OptIn(UnstableApi::class)
class AudioCacheManager(
    context: Context,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
    private val appContext = context.applicationContext
    private val cacheDir: File by lazy { File(appContext.cacheDir, "audio_cache") }
    private val databaseProvider: StandaloneDatabaseProvider by lazy { StandaloneDatabaseProvider(appContext) }
    private val cacheLock = Any()

    @Volatile
    private var _simpleCache: SimpleCache? = null

    val simpleCache: SimpleCache
        get() = getOrCreateCache()

    fun getOrCreateCache(): SimpleCache {
        _simpleCache?.let { return it }
        return synchronized(cacheLock) {
            _simpleCache ?: run {
                if (!cacheDir.exists()) cacheDir.mkdirs()
                SimpleCache(
                    cacheDir,
                    LeastRecentlyUsedCacheEvictor(maxBytes),
                    databaseProvider,
                ).also { _simpleCache = it }
            }
        }
    }

    fun warmUp() {
        try {
            getOrCreateCache()
        } catch (_: Exception) {
            Unit
        }
    }

    fun cacheKeyFor(serverId: String, trackId: String): String = "$serverId:$trackId"

    fun buildCacheDataSource(callFactory: Call.Factory): CacheDataSource {
        val upstreamFactory: DataSource.Factory = OkHttpDataSource.Factory(callFactory)
        return CacheDataSource.Factory()
            .setCache(getOrCreateCache())
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .createDataSource()
    }

    fun buildCacheDataSourceFactory(callFactory: Call.Factory): DataSource.Factory =
        DataSource.Factory { buildCacheDataSource(callFactory) }

    fun isCached(cacheKey: String): Boolean =
        try {
            val cache = getOrCreateCache()
            val spans = cache.getCachedSpans(cacheKey)
            val contentLength = cache.getContentMetadata(cacheKey).get("exo_len", -1L)
            if (spans.isEmpty()) {
                false
            } else if (contentLength > 0L) {
                cache.getCachedBytes(cacheKey, 0L, contentLength) >= contentLength
            } else {
                spans.sumOf { it.length } > 0L
            }
        } catch (_: Exception) {
            false
        }

    fun cachedBytes(): Long = try {
        getOrCreateCache().cacheSpace
    } catch (_: Exception) {
        0L
    }

    fun listCachedKeys(): Set<String> = try {
        getOrCreateCache().keys.toSet()
    } catch (_: Exception) {
        emptySet()
    }

    fun removeCachedKeys(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val cache = try {
            getOrCreateCache()
        } catch (_: Exception) {
            return
        }
        keys.forEach { key ->
            try {
                cache.removeResource(key)
            } catch (_: Exception) {
                Unit
            }
        }
    }

    fun evictServer(serverId: String) {
        val prefix = "$serverId:"
        try {
            val cache = getOrCreateCache()
            cache.keys.toList()
                .filter { it.startsWith(prefix) }
                .forEach { cache.removeResource(it) }
        } catch (_: Exception) {
            Unit
        }
    }

    fun clearCache() {
        try {
            val cache = getOrCreateCache()
            cache.keys.toList().forEach { key ->
                cache.removeResource(key)
            }
        } catch (_: Exception) {
            Unit
        }
    }

    fun release() {
        synchronized(cacheLock) {
            try {
                _simpleCache?.release()
            } catch (_: Exception) {
                Unit
            } finally {
                _simpleCache = null
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_BYTES: Long = 2L * 1024L * 1024L * 1024L // 2 GB
    }
}
