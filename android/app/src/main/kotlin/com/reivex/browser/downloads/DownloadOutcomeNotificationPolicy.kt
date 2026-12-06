package com.reivex.browser.downloads

import java.util.UUID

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

    /** Channel for a verified, unhandled failure occurrence. Android still controls delivery. */
    fun liveFailureChannel(optedIn: Boolean, oldChannelAllows: Boolean, appAllows: Boolean, quiet: Boolean): String? =
        when (splitBlock(quiet, appAllows, oldChannelAllows)) {
            SplitBlock.QUIET_STATUS, SplitBlock.APP_NOTIFICATIONS_DISABLED -> null
            SplitBlock.LEGACY_CHANNEL_RESTRICTED -> ACTIVE_CHANNEL_ID
            null -> if (optedIn) FAILURE_CHANNEL_ID else ACTIVE_CHANNEL_ID
        }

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

/**
 * Evidence is committed alongside ERROR, but only the worker's current process can consume it.
 * The default WorkManager worker, UIDT service and notification receiver share the app process.
 */
internal class DownloadFailureNoticeSession(private val process: UUID = UUID.randomUUID()) {
    data class Key(val taskId: String, val generation: Long, val occurrence: UUID)
    data class Stamp(val key: Key, val handled: Boolean)

    fun newKey(taskId: String, generation: Long): Key = Key(taskId, generation, UUID.randomUUID())

    fun encode(key: Key, handled: Boolean): String =
        "$process|${key.taskId}|${key.generation}|${key.occurrence}|${if (handled) 1 else 0}"

    fun read(encoded: String, taskId: String, generation: Long): Stamp? {
        if (generation < 0L || encoded.length !in 1..160) return null
        val fields = encoded.split('|')
        if (fields.size != 5 || fields[0] != process.toString() ||
            fields[1] != taskId || fields[2] != generation.toString()) return null
        val occurrence = runCatching { UUID.fromString(fields[3]) }.getOrNull()
            ?.takeIf { it.toString() == fields[3] } ?: return null
        val handled = when (fields[4]) {
            "0" -> false
            "1" -> true
            else -> return null
        }
        return Stamp(Key(taskId, generation, occurrence), handled)
    }

    companion object {
        const val ROW_KEY = "failureNoticeV1"
        val current = DownloadFailureNoticeSession()
        val activeStates = setOf("DOWNLOADING", "VERIFYING", "SAVING")
    }
}
