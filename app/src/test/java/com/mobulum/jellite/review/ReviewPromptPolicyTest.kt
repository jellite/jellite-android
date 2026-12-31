package com.mobulum.jellite.review

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewPromptPolicyTest {
    private val policy = ReviewPromptPolicy()
    private val hourMs = 60L * 60L * 1000L
    private val dayMs = 24L * hourMs

    @Test
    fun freshInstallIsBlocked() {
        val state = ReviewPromptState(firstSeenAtMs = 0L, engagementCount = 50)
        assertFalse(policy.shouldPrompt(state, nowMs = 100 * dayMs))
    }

    @Test
    fun youngerThan48HoursIsBlocked() {
        val firstSeen = 1_000_000L
        val state = ReviewPromptState(firstSeenAtMs = firstSeen, engagementCount = 10)
        assertFalse(policy.shouldPrompt(state, nowMs = firstSeen + 47 * hourMs))
    }

    @Test
    fun insufficientTrackPlaysIsBlocked() {
        val firstSeen = 1_000_000L
        val state = ReviewPromptState(firstSeenAtMs = firstSeen, engagementCount = 4)
        assertFalse(policy.shouldPrompt(state, nowMs = firstSeen + 72 * hourMs))
    }

    @Test
    fun eligibleAfter48HoursAnd5PlaysWithActiveServerAndNoOverlay() {
        val firstSeen = 1_000_000L
        val state = ReviewPromptState(firstSeenAtMs = firstSeen, engagementCount = 5)
        assertTrue(
            policy.canPromptInJellite(
                state = state,
                nowMs = firstSeen + 48 * hourMs,
                hasActiveServer = true,
                hasBlockingOverlay = false,
            ),
        )
    }

    @Test
    fun missingServerOrBlockingOverlayIsBlocked() {
        val firstSeen = 1_000_000L
        val state = ReviewPromptState(firstSeenAtMs = firstSeen, engagementCount = 10)
        assertFalse(
            policy.canPromptInJellite(
                state = state,
                nowMs = firstSeen + 72 * hourMs,
                hasActiveServer = false,
                hasBlockingOverlay = false,
            ),
        )
        assertFalse(
            policy.canPromptInJellite(
                state = state,
                nowMs = firstSeen + 72 * hourMs,
                hasActiveServer = true,
                hasBlockingOverlay = true,
            ),
        )
    }

    @Test
    fun cooldownAndMaxPromptsAreEnforced() {
        val firstSeen = 1_000_000L
        val promptedAt = firstSeen + 5 * dayMs
        val cooling = ReviewPromptState(
            firstSeenAtMs = firstSeen,
            engagementCount = 20,
            lastPromptedAtMs = promptedAt,
            promptCount = 1,
        )
        assertFalse(policy.shouldPrompt(cooling, nowMs = promptedAt + 59 * dayMs))
        assertTrue(policy.shouldPrompt(cooling, nowMs = promptedAt + 60 * dayMs))

        val exhausted = cooling.copy(promptCount = 3, lastPromptedAtMs = promptedAt)
        assertFalse(policy.shouldPrompt(exhausted, nowMs = promptedAt + 365 * dayMs))
    }
}
