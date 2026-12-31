package com.mobulum.jellite

import com.mobulum.jellite.playback.BrowseTreeMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowseTreeMapperTest {

    @Test
    fun roundTripsPlaylistAndTrackMediaIds() {
        val plId = BrowseTreeMapper.playlistMediaId("srv1", "abc123")
        assertEquals("srv1" to "abc123", BrowseTreeMapper.parsePlaylistMediaId(plId))
        assertNull(BrowseTreeMapper.parsePlaylistMediaId("bad"))

        val trId = BrowseTreeMapper.trackMediaId("srv1", "track-99")
        assertEquals("srv1" to "track-99", BrowseTreeMapper.parseTrackMediaId(trId))
        assertNull(BrowseTreeMapper.parseTrackMediaId(plId))
    }

    @Test
    fun sanitizesFts4QueriesSafely() {
        assertEquals("pink* floyd*", BrowseTreeMapper.sanitizeFtsQuery("  pink   floyd  "))
        assertEquals("daft* punk*", BrowseTreeMapper.sanitizeFtsQuery("daft \"punk\"!"))
        assertEquals("", BrowseTreeMapper.sanitizeFtsQuery("   !!!   "))
    }

    @Test
    fun formatsCodecBadgeFromContainerList() {
        assertEquals("M4A", BrowseTreeMapper.formatCodecBadge("mov,mp4,m4a,3gp,3g2,mj2"))
        assertEquals("FLAC", BrowseTreeMapper.formatCodecBadge("flac"))
        assertEquals("OPUS", BrowseTreeMapper.formatCodecBadge("ogg,opus"))
        assertEquals("WEBM", BrowseTreeMapper.formatCodecBadge("webm"))
        assertNull(BrowseTreeMapper.formatCodecBadge("   "))
        assertNull(BrowseTreeMapper.formatCodecBadge(null))
    }
}
