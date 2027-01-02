package com.mobulum.jellite

import android.content.Context
import android.util.Log
import coil3.ImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.mobulum.jellite.data.LibrarySyncManager
import com.mobulum.jellite.data.NetworkMonitor
import com.mobulum.jellite.data.PlayerSettings
import com.mobulum.jellite.data.PlayerSettingsRepository
import com.mobulum.jellite.data.db.JelliteDatabase
import com.mobulum.jellite.data.db.ServerProfileEntity
import com.mobulum.jellite.playback.AudioCacheManager
import com.mobulum.jellite.playback.LookaheadPrefetcher
import com.mobulum.jellite.review.InAppReviewManager
import com.mobulum.jellite.security.ClientCertStore
import com.mobulum.jellite.security.MtlsSocketFactory
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (BuildConfig.DEBUG) {
            Log.e("JelliteApp", "Unhandled coroutine exception", throwable)
        }
    }

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    val database: JelliteDatabase = JelliteDatabase.getInstance(appContext)
    val certStore: ClientCertStore by lazy { ClientCertStore(appContext) }
    val settings: PlayerSettingsRepository = PlayerSettingsRepository(appContext)
    val networkMonitor: NetworkMonitor = NetworkMonitor(appContext)
    val reviewManager: InAppReviewManager = InAppReviewManager(appContext)

    private val deviceIdDeferred: Deferred<String> = appScope.async(Dispatchers.IO) {
        settings.getOrCreateDeviceId()
    }

    suspend fun getDeviceId(): String = deviceIdDeferred.await()

    val syncManager: LibrarySyncManager = LibrarySyncManager(
        context = appContext,
        dao = database.dao(),
        certStore = certStore,
        deviceIdProvider = ::getDeviceId,
        scope = appScope,
    )

    val audioCacheManager: AudioCacheManager = AudioCacheManager(appContext)
    val lookaheadPrefetcher: LookaheadPrefetcher = LookaheadPrefetcher(
        context = appContext,
        cacheManager = audioCacheManager,
        scope = appScope,
    )

    private val _activeServer = MutableStateFlow<ServerProfileEntity?>(null)
    val activeServer: StateFlow<ServerProfileEntity?> = _activeServer.asStateFlow()

    val servers: StateFlow<List<ServerProfileEntity>> = database.dao()
        .observeServers()
        .distinctUntilChanged()
        .stateIn(appScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val playerSettings: StateFlow<PlayerSettings> = settings.settingsFlow
        .distinctUntilChanged()
        .stateIn(appScope, SharingStarted.Eagerly, PlayerSettings())

    @Volatile
    private var activeArtworkClient: OkHttpClient = MtlsSocketFactory.defaultBaseClient()

    val imageLoader: ImageLoader by lazy {
        ImageLoader.Builder(appContext)
            .components {
                add(
                    OkHttpNetworkFetcherFactory(
                        callFactory = { Call.Factory { request -> activeArtworkClient.newCall(request) } },
                    ),
                )
            }
            .build()
    }

    init {
        appScope.launch(Dispatchers.IO) {
            audioCacheManager.warmUp()
        }
        appScope.launch(Dispatchers.IO) {
            database.dao().observeActiveServer()
                .distinctUntilChanged()
                .collectLatest { server ->
                    _activeServer.value = server
                    activeArtworkClient = if (server != null) {
                        syncManager.buildClientForServer(server)
                    } else {
                        MtlsSocketFactory.defaultBaseClient()
                    }
                }
        }
    }

    suspend fun saveAndActivateServer(profile: ServerProfileEntity): ServerProfileEntity {
        val active = profile.copy(isActive = true)
        database.dao().upsertAndActivateServer(active)
        _activeServer.value = active
        activeArtworkClient = syncManager.buildClientForServer(active)
        return active
    }

    suspend fun activateServer(server: ServerProfileEntity): ServerProfileEntity {
        val active = server.copy(isActive = true)
        database.dao().setActiveServer(server.id)
        _activeServer.value = active
        activeArtworkClient = syncManager.buildClientForServer(active)
        return active
    }

    suspend fun removeServer(serverId: String) {
        syncManager.cancelSync()
        audioCacheManager.evictServer(serverId)
        certStore.deleteCert(serverId)
        database.dao().removeServerAndData(serverId)
        val nextActive = database.dao().getActiveServer()
        _activeServer.value = nextActive
        activeArtworkClient = if (nextActive != null) {
            syncManager.buildClientForServer(nextActive)
        } else {
            MtlsSocketFactory.defaultBaseClient()
        }
    }

    suspend fun refreshActiveServer(): ServerProfileEntity? {
        val current = database.dao().getActiveServer()
        _activeServer.value = current
        if (current != null) {
            activeArtworkClient = syncManager.buildClientForServer(current)
        }
        return current
    }
}
