package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadOutcomeNotificationPolicyTest {
    private fun decide(
        outcome: DownloadOutcomeNotificationPolicy.Outcome,
        quiet: Boolean = false,
        permission: Boolean = true,
        appEnabled: Boolean = true,
        channelEnabled: Boolean = true,
    ) = DownloadOutcomeNotificationPolicy.decide(outcome, quiet, permission, appEnabled, channelEnabled)

    @Test fun successUsesItsExistingIndependentCompletionChannel() {
        val delivery = decide(DownloadOutcomeNotificationPolicy.Outcome.SUCCEEDED)
        assertTrue(delivery.shouldPost)
        assertEquals("downloads_complete", delivery.channelId)
        assertTrue(delivery.independentlyCustomizable)
        assertEquals("downloads_complete", DownloadOutcomeNotificationPolicy.settingsChannelId(
            DownloadOutcomeNotificationPolicy.Outcome.SUCCEEDED))
    }

    @Test fun progressAndFailureKeepExistingSharedChannelAndPreferenceSuppression() {
        for (outcome in listOf(DownloadOutcomeNotificationPolicy.Outcome.IN_PROGRESS,
            DownloadOutcomeNotificationPolicy.Outcome.FAILED,
            DownloadOutcomeNotificationPolicy.Outcome.QUEUED)) {
            val delivery = decide(outcome)
            assertTrue(delivery.shouldPost)
            assertEquals("downloads", delivery.channelId)
            assertFalse(delivery.independentlyCustomizable)
            assertFalse(delivery.bypassDoNotDisturb)
        }
        assertEquals(DownloadOutcomeNotificationPolicy.Suppression.USER_PREFERENCE,
            decide(DownloadOutcomeNotificationPolicy.Outcome.FAILED, quiet = true).suppression)
        assertTrue(decide(DownloadOutcomeNotificationPolicy.Outcome.IN_PROGRESS, quiet = true).shouldPost)
    }

    @Test fun globalPermissionAppSettingAndChannelMuteOnlySuppress() {
        assertEquals(DownloadOutcomeNotificationPolicy.Suppression.NOTIFICATION_PERMISSION,
            decide(DownloadOutcomeNotificationPolicy.Outcome.SUCCEEDED, permission = false).suppression)
        assertEquals(DownloadOutcomeNotificationPolicy.Suppression.APP_DISABLED,
            decide(DownloadOutcomeNotificationPolicy.Outcome.FAILED, appEnabled = false).suppression)
        assertEquals(DownloadOutcomeNotificationPolicy.Suppression.CHANNEL_DISABLED,
            decide(DownloadOutcomeNotificationPolicy.Outcome.SUCCEEDED, channelEnabled = false).suppression)
        assertFalse(decide(DownloadOutcomeNotificationPolicy.Outcome.SUCCEEDED, permission = false).shouldPost)
    }

    @Test fun cancelledAndCorruptOutcomesStaySuppressedWithoutNewChannels() {
        for (outcome in listOf(DownloadOutcomeNotificationPolicy.Outcome.CANCELLED,
            DownloadOutcomeNotificationPolicy.Outcome.CORRUPT)) {
            val delivery = decide(outcome)
            assertFalse(delivery.shouldPost)
            assertNull(delivery.channelId)
            assertNull(DownloadOutcomeNotificationPolicy.settingsChannelId(outcome))
        }
    }

    @Test fun failureDoesNotPretendToHaveItsOwnChannelSettings() {
        assertEquals("downloads", DownloadOutcomeNotificationPolicy.settingsChannelId(
            DownloadOutcomeNotificationPolicy.Outcome.FAILED))
        assertEquals("downloads", DownloadOutcomeNotificationPolicy.settingsChannelId(
            DownloadOutcomeNotificationPolicy.Outcome.IN_PROGRESS))
        assertFalse(decide(DownloadOutcomeNotificationPolicy.Outcome.FAILED).independentlyCustomizable)
    }
    @Test fun splitBlockExplainsTheSameConditionsUsedToRouteNewFailures() {
        val policy = DownloadOutcomeNotificationPolicy
        for (quiet in listOf(false, true)) {
            for (appAllows in listOf(false, true)) {
                for (oldAllows in listOf(false, true)) {
                    val expected = when {
                        quiet -> DownloadOutcomeNotificationPolicy.SplitBlock.QUIET_STATUS
                        !appAllows -> DownloadOutcomeNotificationPolicy.SplitBlock.APP_NOTIFICATIONS_DISABLED
                        !oldAllows -> DownloadOutcomeNotificationPolicy.SplitBlock.LEGACY_CHANNEL_RESTRICTED
                        else -> null
                    }
                    assertEquals(expected, policy.splitBlock(quiet, appAllows, oldAllows))
                    assertEquals(expected == null,
                        policy.separateFailureAllowed(true, "DOWNLOADING", oldAllows, appAllows, quiet))
                }
            }
        }
    }

    @Test fun separatesOnlyFreshOptedInFailuresWithoutOverrideOfTheLegacyMute() {
        val policy = DownloadOutcomeNotificationPolicy
        org.junit.Assert.assertTrue(policy.separateFailureAllowed(true, "DOWNLOADING", true, true, false))
        org.junit.Assert.assertFalse(policy.separateFailureAllowed(true, null, true, true, false))
        org.junit.Assert.assertFalse(policy.separateFailureAllowed(true, "ERROR", true, true, false))
        org.junit.Assert.assertFalse(policy.separateFailureAllowed(true, "DOWNLOADING", false, true, false))
        org.junit.Assert.assertFalse(policy.separateFailureAllowed(true, "DOWNLOADING", true, true, true))
        org.junit.Assert.assertFalse(policy.separateFailureAllowed(false, "DOWNLOADING", true, true, false))
        org.junit.Assert.assertFalse(policy.separateFailureAllowed(true, "DOWNLOADING", true, false, false))
    }
}
