package com.mobulum.jellite

import android.content.Context
import com.mobulum.jellite.data.LibrarySyncManager
import com.mobulum.jellite.data.NetworkMonitor
import com.mobulum.jellite.data.PlayerSettingsRepository
import com.mobulum.jellite.data.db.JelliteDatabase
import com.mobulum.jellite.playback.AudioCacheManager
import com.mobulum.jellite.playback.LookaheadPrefetcher
import com.mobulum.jellite.review.InAppReviewManager
import com.mobulum.jellite.security.ClientCertStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: JelliteDatabase = JelliteDatabase.getInstance(appContext)
    val certStore: ClientCertStore = ClientCertStore(appContext)
    val settings: PlayerSettingsRepository = PlayerSettingsRepository(appContext)
    val networkMonitor: NetworkMonitor = NetworkMonitor(appContext)
    val reviewManager: InAppReviewManager = InAppReviewManager(appContext)
    val deviceId: String = runBlocking { settings.getOrCreateDeviceId() }

    val syncManager: LibrarySyncManager = LibrarySyncManager(
        context = appContext,
        dao = database.dao(),
        certStore = certStore,
        deviceId = deviceId,
        scope = appScope,
    )

    val audioCacheManager: AudioCacheManager = AudioCacheManager(appContext)
    val lookaheadPrefetcher: LookaheadPrefetcher = LookaheadPrefetcher(
        context = appContext,
        cacheManager = audioCacheManager,
        scope = appScope,
    )
}
