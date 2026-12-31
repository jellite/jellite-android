package com.mobulum.jellite.playback

/**
 * Pure JVM-testable lookahead queue planner.
 * Selects the next [count] uncached track IDs starting strictly after [currentIndex].
 */
object LookaheadPlanner {

    const val ALL: Int = -1

    fun selectNextTrackIds(
        queueTrackKeys: List<String>,
        currentIndex: Int,
        count: Int,
        alreadyCachedKeys: Set<String>,
    ): List<String> {
        if (count == 0 || (count < 0 && count != ALL) || queueTrackKeys.isEmpty()) return emptyList()
        val start = (currentIndex + 1).coerceAtLeast(0)
        if (start >= queueTrackKeys.size) return emptyList()

        val selectAll = count == ALL
        val selected = if (selectAll) ArrayList<String>() else ArrayList(count)
        for (i in start until queueTrackKeys.size) {
            val key = queueTrackKeys[i]
            if (key in alreadyCachedKeys) continue
            selected.add(key)
            if (!selectAll && selected.size >= count) break
        }
        return selected
    }
}
