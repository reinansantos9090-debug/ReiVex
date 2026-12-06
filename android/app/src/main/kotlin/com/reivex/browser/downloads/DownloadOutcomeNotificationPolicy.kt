package com.reivex.browser.downloads

/** Pure routing/suppression policy for the existing download notification channels. */
internal object DownloadOutcomeNotificationPolicy {
    const val ACTIVE_CHANNEL_ID = "downloads"
    const val SUCCESS_CHANNEL_ID = "downloads_complete"
    const val FAILURE_CHANNEL_ID = "downloads_failed_v1"

    enum class Outcome { IN_PROGRESS, QUEUED, FAILED, SUCCEEDED, CANCELLED, CORRUPT, OTHER }
    enum class Suppression {
        USER_PREFERENCE, NOTIFICATION_PERMISSION, APP_DISABLED, CHANNEL_DISABLED, OUTCOME_NOT_NOTIFIED,
    }

    data class Delivery(
        val shouldPost: Boolean,
        val channelId: String?,
        val suppression: Suppression? = null,
        /** True only when this outcome already has an independent channel in the current app. */
        val independentlyCustomizable: Boolean = false,
        /** The policy never requests or applies a Do Not Disturb bypass. */
        val bypassDoNotDisturb: Boolean = false,
    )

    /**
     * Reflects existing routing. User/app/channel decisions can only suppress a post; this helper
     * never changes channel settings or requests notification permission.
     */
    fun decide(
        outcome: Outcome,
        userQuietStatusPreference: Boolean,
        notificationPermissionGranted: Boolean,
        appNotificationsEnabled: Boolean,
        existingChannelEnabled: Boolean,
    ): Delivery {
        val channel = channelFor(outcome) ?: return Delivery(false, null, Suppression.OUTCOME_NOT_NOTIFIED)
        if (outcome == Outcome.QUEUED || outcome == Outcome.FAILED) {
            if (userQuietStatusPreference) return suppressed(channel, Suppression.USER_PREFERENCE)
        }
        if (!notificationPermissionGranted) return suppressed(channel, Suppression.NOTIFICATION_PERMISSION)
        if (!appNotificationsEnabled) return suppressed(channel, Suppression.APP_DISABLED)
        if (!existingChannelEnabled) return suppressed(channel, Suppression.CHANNEL_DISABLED)
        return Delivery(
            shouldPost = true,
            channelId = channel,
            independentlyCustomizable = outcome == Outcome.SUCCEEDED,
        )
    }

    enum class SplitBlock { QUIET_STATUS, APP_NOTIFICATIONS_DISABLED, LEGACY_CHANNEL_RESTRICTED }

    /** Settings can explain these restrictions without changing how future failures are routed. */
    fun splitBlock(quiet: Boolean, appAllows: Boolean, oldChannelAllows: Boolean): SplitBlock? = when {
        quiet -> SplitBlock.QUIET_STATUS
        !appAllows -> SplitBlock.APP_NOTIFICATIONS_DISABLED
        !oldChannelAllows -> SplitBlock.LEGACY_CHANNEL_RESTRICTED
        else -> null
    }

    /** Split only a newly observed failure from a running task, never a historical error. */
    fun separateFailureAllowed(
        optedIn: Boolean,
        previousState: String?,
        oldChannelAllows: Boolean,
        appAllows: Boolean,
        quiet: Boolean,
        alreadySplit: Boolean = false,
    ): Boolean = optedIn && splitBlock(quiet, appAllows, oldChannelAllows) == null &&
        (alreadySplit || previousState in setOf("DOWNLOADING", "VERIFYING", "SAVING"))

    /** The original completion and progress channels are never replaced. */
    fun settingsChannelId(outcome: Outcome): String? = channelFor(outcome)

    private fun channelFor(outcome: Outcome): String? = when (outcome) {
        Outcome.CANCELLED, Outcome.CORRUPT -> null
        Outcome.SUCCEEDED -> SUCCESS_CHANNEL_ID
        else -> ACTIVE_CHANNEL_ID
    }

    private fun suppressed(channel: String, reason: Suppression) =
        Delivery(false, channel, suppression = reason,
            independentlyCustomizable = channel == SUCCESS_CHANNEL_ID)
}
