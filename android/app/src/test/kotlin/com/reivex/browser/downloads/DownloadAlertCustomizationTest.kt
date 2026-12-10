package com.reivex.browser.downloads

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadAlertCustomizationTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun reset() {
        app.getSharedPreferences("reivex.download_alert_customization", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun boundsWaveformsAndNeverTurnsPausesIntoVibration() {
        assertArrayEquals(longArrayOf(0, 270), downloadVibrationPattern("270"))
        assertArrayEquals(longArrayOf(0, 270, 100, 300), downloadVibrationPattern("0 270,100;300"))
        for (pattern in listOf("", "0", "50 0", "5000 6000", "-1", "0 600 0 -50", "not a number", "1 ".repeat(17))) {
            assertNull(pattern, downloadVibrationPattern(pattern))
        }
    }

    @Test fun onlyExplicitProfileMakesCompletedAlertHighPriorityAndDoesNotReplaceOriginal() {
        val manager = app.getSystemService(NotificationManager::class.java)
        val event = DownloadAlertEvent.SUCCESS
        DownloadOutcomeChannels.ensureEvent(app, event)
        val original = checkNotNull(manager.getNotificationChannel(event.channelId))
        assertFalse(DownloadAlertCustomization.popup(app))
        DownloadAlertCustomization.save(app, event, DownloadAlertSound.Silent,
            DownloadAlertVibration.CUSTOM, longArrayOf(0, 220, 50, 100), requestPopup = true)
        val personalizedId = checkNotNull(DownloadAlertCustomization.resolveChannel(app, event))
        val channel = checkNotNull(manager.getNotificationChannel(personalizedId))
        assertNotEquals(original.id, channel.id)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
        assertArrayEquals(longArrayOf(0, 220, 50, 100), channel.vibrationPattern)
        assertTrue(channel.shouldVibrate())
        assertNull(channel.sound)
        assertFalse(channel.canBypassDnd())
        assertTrue(DownloadAlertCustomization.popup(app))
        assertEquals(original.importance, manager.getNotificationChannel(original.id)?.importance)
        manager.deleteNotificationChannel(channel.id)
        assertNull(DownloadAlertCustomization.resolveChannel(app, event))
    }

    @Test fun cannotCreateAnotherCategoryToBypassAnAndroidBlock() {
        val event = DownloadAlertEvent.QUEUE
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(event.channelId, "Fixture", NotificationManager.IMPORTANCE_NONE))
        assertThrows(IOException::class.java) {
            DownloadAlertCustomization.save(app, event, DownloadAlertSound.Default,
                DownloadAlertVibration.SYSTEM, null, requestPopup = false)
        }
        assertNull(DownloadAlertCustomization.resolveChannel(app, event))
        assertFalse(DownloadAlertCustomization.hasProfile(app, event))
    }
}
