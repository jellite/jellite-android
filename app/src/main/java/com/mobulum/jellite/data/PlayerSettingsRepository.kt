package com.mobulum.jellite.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.media3.common.Player
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.jellitePrefs by preferencesDataStore(name = "jellite_prefs")

data class PlayerSettings(
    val cacheMaxBytes: Long = 2L * 1024L * 1024L * 1024L, // 2 GB
    val lookaheadCount: Int = 3,
    val wifiOnlyPrefetch: Boolean = false,
    val offlineMode: Boolean = false,
    val shuffleEnabled: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_ALL,
) {
    companion object {
        const val LOOKAHEAD_ALL: Int = -1
    }
}

data class PlaybackResumeState(
    val serverId: String?,
    val playlistId: String?,
    val trackIndex: Int,
    val positionMs: Long,
)

class PlayerSettingsRepository(private val context: Context) {

    private object Keys {
        val DEVICE_ID = stringPreferencesKey("device_id")
        val CACHE_MAX_BYTES = longPreferencesKey("cache_max_bytes")
        val LOOKAHEAD_COUNT = intPreferencesKey("lookahead_count")
        val WIFI_ONLY_PREFETCH = booleanPreferencesKey("wifi_only_prefetch")
        val OFFLINE_MODE = booleanPreferencesKey("offline_mode")
        val SHUFFLE_ENABLED = booleanPreferencesKey("shuffle_enabled")
        val REPEAT_MODE = intPreferencesKey("repeat_mode")
        val LAST_SERVER_ID = stringPreferencesKey("last_server_id")
        val LAST_PLAYLIST_ID = stringPreferencesKey("last_playlist_id")
        val LAST_TRACK_INDEX = intPreferencesKey("last_track_index")
        val LAST_POSITION_MS = longPreferencesKey("last_position_ms")
    }

    val settingsFlow: Flow<PlayerSettings> = context.jellitePrefs.data.map { prefs ->
        PlayerSettings(
            cacheMaxBytes = prefs[Keys.CACHE_MAX_BYTES] ?: (2L * 1024L * 1024L * 1024L),
            lookaheadCount = prefs[Keys.LOOKAHEAD_COUNT] ?: 3,
            wifiOnlyPrefetch = prefs[Keys.WIFI_ONLY_PREFETCH] ?: false,
            offlineMode = prefs[Keys.OFFLINE_MODE] ?: false,
            shuffleEnabled = prefs[Keys.SHUFFLE_ENABLED] ?: false,
            repeatMode = prefs[Keys.REPEAT_MODE] ?: Player.REPEAT_MODE_ALL,
        )
    }

    suspend fun getOrCreateDeviceId(): String {
        val existing = context.jellitePrefs.data.first()[Keys.DEVICE_ID]
        if (!existing.isNullOrBlank()) return existing
        val generated = UUID.randomUUID().toString()
        context.jellitePrefs.edit { it[Keys.DEVICE_ID] = generated }
        return generated
    }

    suspend fun updateLookaheadCount(count: Int) {
        val normalized = if (count == PlayerSettings.LOOKAHEAD_ALL) {
            PlayerSettings.LOOKAHEAD_ALL
        } else {
            count.coerceIn(0, 10)
        }
        context.jellitePrefs.edit { it[Keys.LOOKAHEAD_COUNT] = normalized }
    }

    suspend fun updateWifiOnlyPrefetch(enabled: Boolean) {
        context.jellitePrefs.edit { it[Keys.WIFI_ONLY_PREFETCH] = enabled }
    }

    suspend fun updateOfflineMode(enabled: Boolean) {
        context.jellitePrefs.edit { it[Keys.OFFLINE_MODE] = enabled }
    }

    suspend fun updateShuffleEnabled(enabled: Boolean) {
        context.jellitePrefs.edit { it[Keys.SHUFFLE_ENABLED] = enabled }
    }

    suspend fun updateRepeatMode(mode: Int) {
        val valid = if (mode in setOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_ALL)) {
            mode
        } else {
            Player.REPEAT_MODE_ALL
        }
        context.jellitePrefs.edit { it[Keys.REPEAT_MODE] = valid }
    }

    suspend fun updateCacheMaxBytes(bytes: Long) {
        context.jellitePrefs.edit { it[Keys.CACHE_MAX_BYTES] = bytes }
    }

    suspend fun saveResumeState(serverId: String, playlistId: String?, trackIndex: Int, positionMs: Long) {
        context.jellitePrefs.edit { prefs ->
            prefs[Keys.LAST_SERVER_ID] = serverId
            if (playlistId != null) prefs[Keys.LAST_PLAYLIST_ID] = playlistId else prefs.remove(Keys.LAST_PLAYLIST_ID)
            prefs[Keys.LAST_TRACK_INDEX] = trackIndex.coerceAtLeast(0)
            prefs[Keys.LAST_POSITION_MS] = positionMs.coerceAtLeast(0L)
        }
    }

    suspend fun loadResumeState(): PlaybackResumeState {
        val prefs = context.jellitePrefs.data.first()
        return PlaybackResumeState(
            serverId = prefs[Keys.LAST_SERVER_ID],
            playlistId = prefs[Keys.LAST_PLAYLIST_ID],
            trackIndex = prefs[Keys.LAST_TRACK_INDEX] ?: 0,
            positionMs = prefs[Keys.LAST_POSITION_MS] ?: 0L,
        )
    }
}
