package com.mobulum.jellite

import com.mobulum.jellite.playback.LookaheadPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LookaheadPlannerTest {

    @Test
    fun selectsNextUncachedTracksRespectingCountAndBoundaries() {
        val queue = listOf("a", "b", "c", "d", "e", "f")
        assertEquals(
            listOf("b", "d", "e"),
            LookaheadPlanner.selectNextTrackIds(queue, currentIndex = 0, count = 3, alreadyCachedKeys = setOf("c")),
        )
        assertEquals(
            listOf("f"),
            LookaheadPlanner.selectNextTrackIds(queue, currentIndex = 4, count = 3, alreadyCachedKeys = emptySet()),
        )
        assertTrue(
            LookaheadPlanner.selectNextTrackIds(queue, currentIndex = 5, count = 3, alreadyCachedKeys = emptySet()).isEmpty(),
        )
        assertTrue(
            LookaheadPlanner.selectNextTrackIds(queue, currentIndex = 0, count = 0, alreadyCachedKeys = emptySet()).isEmpty(),
        )
    }

    @Test
    fun selectsAllRemainingUncachedTracksWhenCountIsAll() {
        val queue = listOf("a", "b", "c", "d", "e", "f")
        assertEquals(
            listOf("b", "d", "e", "f"),
            LookaheadPlanner.selectNextTrackIds(
                queueTrackKeys = queue,
                currentIndex = 0,
                count = LookaheadPlanner.ALL,
                alreadyCachedKeys = setOf("c"),
            ),
        )
        assertTrue(
            LookaheadPlanner.selectNextTrackIds(
                queueTrackKeys = queue,
                currentIndex = 0,
                count = -2,
                alreadyCachedKeys = emptySet(),
            ).isEmpty(),
        )
    }
}
