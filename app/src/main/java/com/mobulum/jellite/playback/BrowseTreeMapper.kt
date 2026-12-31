package com.mobulum.jellite.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.mobulum.jellite.data.api.JellyfinApiClient
import com.mobulum.jellite.data.db.PlaylistEntity
import com.mobulum.jellite.data.db.TrackEntity

object BrowseTreeMapper {
    const val ROOT_ID = "jellite_root"
    const val NODE_PLAYLISTS = "jellite_playlists"
    const val NODE_RECENT = "jellite_recent"
    const val NODE_OFFLINE = "jellite_offline"
    const val PLAYLIST_PREFIX = "playlist:"
    const val TRACK_PREFIX = "track:"

    const val EXTRA_SERVER_ID = "server_id"
    const val EXTRA_TRACK_ID = "track_id"
    const val EXTRA_CONTAINER = "container"

    fun playlistMediaId(serverId: String, playlistId: String): String =
        "$PLAYLIST_PREFIX$serverId:$playlistId"

    fun trackMediaId(serverId: String, trackId: String): String =
        "$TRACK_PREFIX$serverId:$trackId"

    fun parsePlaylistMediaId(mediaId: String): Pair<String, String>? {
        if (!mediaId.startsWith(PLAYLIST_PREFIX)) return null
        val rest = mediaId.removePrefix(PLAYLIST_PREFIX)
        val idx = rest.indexOf(':')
        if (idx <= 0 || idx >= rest.lastIndex) return null
        return rest.substring(0, idx) to rest.substring(idx + 1)
    }

    fun parseTrackMediaId(mediaId: String): Pair<String, String>? {
        if (!mediaId.startsWith(TRACK_PREFIX)) return null
        val rest = mediaId.removePrefix(TRACK_PREFIX)
        val idx = rest.indexOf(':')
        if (idx <= 0 || idx >= rest.lastIndex) return null
        return rest.substring(0, idx) to rest.substring(idx + 1)
    }

    /**
     * Converts raw user text into a safe SQLite FTS4 prefix query (e.g. "pink floyd" -> "pink* floyd*").
     */
    fun sanitizeFtsQuery(raw: String): String {
        val tokens = raw
            .trim()
            .split(Regex("\\s+"))
            .map { it.replace(Regex("[^\\p{L}\\p{N}]"), "") }
            .filter { it.isNotBlank() }
        return tokens.joinToString(" ") { "$it*" }
    }

    fun formatCodecBadge(rawContainer: String?): String? {
        if (rawContainer.isNullOrBlank()) return null
        val parts = rawContainer.split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val preferred = listOf("FLAC", "ALAC", "OPUS", "OGG", "M4A", "AAC", "MP3", "WAV", "AIFF", "WMA", "MP4")
        return preferred.firstOrNull { it in parts } ?: parts.first()
    }

    fun folderItem(id: String, title: String, mediaType: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(mediaType)
                    .build(),
            )
            .build()

    fun playlistItem(baseUrl: String, playlist: PlaylistEntity): MediaItem {
        val count = if (playlist.syncedTrackCount > 0) playlist.syncedTrackCount else playlist.trackCount
        val meta = MediaMetadata.Builder()
            .setTitle(playlist.name)
            .setSubtitle("$count")
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
        playlist.coverItemId?.let { coverId ->
            meta.setArtworkUri(Uri.parse(JellyfinApiClient.coverUrl(baseUrl, coverId)))
        }
        return MediaItem.Builder()
            .setMediaId(playlistMediaId(playlist.serverId, playlist.id))
            .setMediaMetadata(meta.build())
            .build()
    }

    fun trackItem(baseUrl: String, track: TrackEntity): MediaItem {
        val streamUri = Uri.parse(JellyfinApiClient.streamUrl(baseUrl, track.id))
        val cacheKey = "${track.serverId}:${track.id}"
        val extras = Bundle().apply {
            putString(EXTRA_SERVER_ID, track.serverId)
            putString(EXTRA_TRACK_ID, track.id)
            track.container?.let { putString(EXTRA_CONTAINER, it) }
        }
        val meta = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setExtras(extras)
        if (track.hasCover) {
            meta.setArtworkUri(Uri.parse(JellyfinApiClient.coverUrl(baseUrl, track.id)))
        }
        return MediaItem.Builder()
            .setMediaId(trackMediaId(track.serverId, track.id))
            .setUri(streamUri)
            .setCustomCacheKey(cacheKey)
            .setMediaMetadata(meta.build())
            .build()
    }
}
