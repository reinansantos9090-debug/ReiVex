package com.reivex.browser.dashboard

import com.reivex.browser.downloads.DownloadItem
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class DownloadFocusHubTest {
    @Test fun queueMetricsDoNotCountCancelledOrStaleSpeeds() {
        val source = listOf(
            item("DOWNLOADING", 150), item("DOWNLOADING", 175),
            item("QUEUED"), item("WAITING"), item("VERIFYING"), item("SAVING"),
            item("PAUSED", 9000), item("ERROR"), item("CORRUPT"),
            item("COMPLETE"), item("CANCELLED", 100),
        )
        assertEquals(DownloadHubTotals(2, 4, 3, 1, 325L), downloadHubTotals(source))
        assertEquals(DownloadHubTotals(), downloadHubTotals(emptyList()))
    }

    private fun item(state: String, speed: Long = 0L) =
        DownloadItem(JSONObject().put("state", state).put("speed", speed))
}
