package com.mobulum.jellite.review

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.google.android.play.core.review.ReviewManagerFactory

class InAppReviewManager(context: Context) {
    private val appContext = context.applicationContext
    private val policy = ReviewPromptPolicy()

    @Volatile
    private var hasAttemptedThisSession = false

    private fun prefs() =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun recordAppLaunch(nowMs: Long = System.currentTimeMillis()) {
        val p = prefs()
        if (p.getLong(KEY_FIRST_SEEN_AT_MS, 0L) <= 0L) {
            p.edit().putLong(KEY_FIRST_SEEN_AT_MS, nowMs).apply()
        }
    }

    fun recordTrackPlayed() {
        val p = prefs()
        val current = p.getInt(KEY_ENGAGEMENT_COUNT, 0)
        if (current >= MAX_ENGAGEMENT_CAP) return
        val next = (current + 1).coerceAtMost(MAX_ENGAGEMENT_CAP)
        p.edit().putInt(KEY_ENGAGEMENT_COUNT, next).apply()
    }

    fun getState(): ReviewPromptState {
        val p = prefs()
        return ReviewPromptState(
            firstSeenAtMs = p.getLong(KEY_FIRST_SEEN_AT_MS, 0L),
            engagementCount = p.getInt(KEY_ENGAGEMENT_COUNT, 0),
            lastPromptedAtMs = p.getLong(KEY_LAST_PROMPTED_AT_MS, 0L),
            promptCount = p.getInt(KEY_PROMPT_COUNT, 0),
        )
    }

    private fun recordPrompted(nowMs: Long) {
        val p = prefs()
        val nextPromptCount = p.getInt(KEY_PROMPT_COUNT, 0) + 1
        p.edit()
            .putLong(KEY_LAST_PROMPTED_AT_MS, nowMs)
            .putInt(KEY_PROMPT_COUNT, nextPromptCount)
            .apply()
    }

    fun maybeRequestReview(
        activity: Activity,
        hasActiveServer: Boolean,
        hasBlockingOverlay: Boolean = false,
    ) {
        if (hasAttemptedThisSession || activity.isFinishing || activity.isDestroyed) return
        val nowMs = System.currentTimeMillis()
        if (!policy.canPromptInJellite(getState(), nowMs, hasActiveServer, hasBlockingOverlay)) {
            return
        }

        hasAttemptedThisSession = true
        try {
            val reviewManager = ReviewManagerFactory.create(activity)
            reviewManager.requestReviewFlow().addOnCompleteListener { requestTask ->
                if (!requestTask.isSuccessful || activity.isFinishing || activity.isDestroyed) return@addOnCompleteListener
                val reviewInfo = requestTask.result
                reviewManager.launchReviewFlow(activity, reviewInfo).addOnCompleteListener {
                    recordPrompted(System.currentTimeMillis())
                }
            }
        } catch (_: Throwable) {
            // Safe no-op when Play Store services are unavailable.
        }
    }

    companion object {
        private const val PREFS_NAME = "jellite_review_prefs"
        private const val KEY_FIRST_SEEN_AT_MS = "review_first_seen_at_ms"
        private const val KEY_ENGAGEMENT_COUNT = "review_engagement_count"
        private const val KEY_LAST_PROMPTED_AT_MS = "review_last_prompted_at_ms"
        private const val KEY_PROMPT_COUNT = "review_prompt_count"
        private const val MAX_ENGAGEMENT_CAP = 1_000_000

        fun openStoreListing(context: Context) {
            val packageName = context.packageName
            val addNewTask = context !is Activity
            try {
                val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")).apply {
                    if (addNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(marketIntent)
            } catch (_: Throwable) {
                try {
                    val webIntent = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=$packageName"),
                    ).apply {
                        if (addNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(webIntent)
                } catch (_: Throwable) {
                    // Ignore if no Play Store or browser is installed.
                }
            }
        }
    }
}
