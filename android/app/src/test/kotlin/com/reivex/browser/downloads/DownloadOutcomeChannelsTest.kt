package com.reivex.browser.downloads

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadOutcomeChannelsTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun reset() {
        app.getSharedPreferences("download_outcome_notifications", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun independentChannelsKeepExistingIdsAndNewQueueSoundIsSilentByDefault() {
        assertFalse(DownloadOutcomeChannels.userOptedIn(app))
        assertFalse(DownloadOutcomeChannels.queueFinishedEnabled(app))
        assertFalse(DownloadOutcomeChannels.alertEachIntercept(app))
        val manager = app.getSystemService(NotificationManager::class.java)
        DownloadAlertEvent.entries.forEach { event ->
            DownloadOutcomeChannels.ensureEvent(app, event)
            val channel = checkNotNull(manager.getNotificationChannel(event.channelId))
            assertEquals(event.channelId, channel.id)
            assertEquals(event.channelId, DownloadOutcomeChannels.settings(app, event.channelId)
                .getStringExtra(Settings.EXTRA_CHANNEL_ID))
        }
        val queue = checkNotNull(manager.getNotificationChannel(DownloadAlertEvent.QUEUE.channelId))
        assertEquals(Notification.VISIBILITY_PRIVATE, queue.lockscreenVisibility)
        assertNull(queue.sound)
        assertFalse(queue.shouldVibrate())
        assertFalse(queue.canBypassDnd())
        DownloadOutcomeChannels.setQueueFinishedEnabled(app, true)
        assertTrue(DownloadOutcomeChannels.queueFinishedEnabled(app))
        assertFalse(DownloadOutcomeChannels.userOptedIn(app))
    }

    @Test fun legacyPreferencesRememberEachAuditoryAndHapticSettingIndependently() {
        DownloadOutcomeChannels.setLegacyAlert(app, DownloadAlertEvent.INTERCEPTION, sound = true, enabled = true)
        DownloadOutcomeChannels.setLegacyAlert(app, DownloadAlertEvent.FAILURE, sound = false, enabled = true)
        assertTrue(DownloadOutcomeChannels.legacyAlert(app, DownloadAlertEvent.INTERCEPTION, sound = true))
        assertFalse(DownloadOutcomeChannels.legacyAlert(app, DownloadAlertEvent.INTERCEPTION, sound = false))
        assertTrue(DownloadOutcomeChannels.legacyAlert(app, DownloadAlertEvent.FAILURE, sound = false))
        assertFalse(DownloadOutcomeChannels.legacyAlert(app, DownloadAlertEvent.FAILURE, sound = true))
        for (event in listOf(DownloadAlertEvent.SUCCESS, DownloadAlertEvent.QUEUE)) {
            assertFalse(DownloadOutcomeChannels.legacyAlert(app, event, sound = true))
            assertFalse(DownloadOutcomeChannels.legacyAlert(app, event, sound = false))
        }
    }
}
