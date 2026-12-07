package com.reivex.browser.downloads

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.text.format.Formatter
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadNotificationDetailTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val transferId = "notification-detail-transfer"
    private val formattedSpeed get() = "${Formatter.formatFileSize(app, 3L)}/s"

    @Before fun allowNotifications() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After fun clearNotification() {
        DownloadSnapshots.items.value = emptyList()
        DownloadScheduling.clear(app, transferId)
    }

    private fun publishDetail(state: String, speed: Long? = 3L, total: Long = 303L, estimatedSize: Long = 0L): String {
        val row = JSONObject().put("id", transferId).put("name", "synthetic.bin")
            .put("state", state).put("bytes", 3L).put("total", total)
            .put("detectedSize", estimatedSize)
        speed?.let { row.put("speed", it) }
        DownloadSnapshots.items.value = listOf(DownloadItem(row))
        DownloadScheduling.publish(app)
        val notification = app.getSystemService(NotificationManager::class.java)
            .activeNotifications.single().notification
        return checkNotNull(notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)).toString()
    }

    @Test fun onlyDownloadingShowsMeasuredSpeedAndEta() {
        val downloading = publishDetail("DOWNLOADING")
        assertTrue(downloading, downloading.endsWith(" • $formattedSpeed • 1m 40s"))

        for (state in listOf("PAUSED", "QUEUED", "WAITING", "VERIFYING", "SAVING")) {
            val detail = publishDetail(state)
            assertFalse(detail, detail.contains("/s"))
            assertFalse(detail, detail.contains("1m 40s"))
        }
    }

    @Test fun downloadingWithoutPositiveSpeedOmitsSpeedAndEta() {
        for (speed in listOf(null, 0L, -3L)) {
            val detail = publishDetail("DOWNLOADING", speed = speed)
            assertFalse(detail, detail.contains("/s"))
            assertFalse(detail, detail.contains("1m 40s"))
        }
    }

    @Test fun downloadingWithAnEstimatedSizeShowsSpeedAlone() {
        val detail = publishDetail("DOWNLOADING", total = -1L, estimatedSize = 303L)
        assertTrue(detail, detail.endsWith(" • $formattedSpeed"))
    }
}
