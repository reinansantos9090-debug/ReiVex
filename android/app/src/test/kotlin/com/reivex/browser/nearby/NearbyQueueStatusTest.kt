package com.reivex.browser.nearby

import com.reivex.browser.downloads.DownloadItem
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NearbyQueueStatusTest {
    @Test fun snapshotContainsOnlyAggregateStatesAndMeasuredActiveRate() {
        val items = listOf(
            item("DOWNLOADING", 500), item("DOWNLOADING", 800), item("PAUSED", 9000),
            item("WAITING"), item("SAVING"), item("COMPLETE"), item("ERROR"), item("CANCELLED"),
            item("UNRECOGNIZED", 999),
        )
        val status = NearbyQueueStatusPolicy.snapshot(items)
        assertEquals(NearbyQueueStatus(2, 1, 1, 1, 1, 1, 1, 1300), status)
        val json = status.toJson()
        assertEquals(9, json.length())
        assertFalse(json.toString().contains("id"))
        assertFalse(json.toString().contains("name"))
        assertFalse(json.toString().contains("url"))
        assertEquals(status, NearbyQueueStatus.fromJson(JSONObject(json.toString())))
    }

    @Test fun parserRejectsVersionMismatchExtraFieldsAndUnboundedNumbers() {
        val base = NearbyQueueStatus(0, 0, 0, 0, 0, 0, 0, 0).toJson()
        assertNull(NearbyQueueStatus.fromJson(JSONObject(base.toString()).put("version", 2)))
        assertNull(NearbyQueueStatus.fromJson(JSONObject(base.toString()).put("title", "secret")))
        assertNull(NearbyQueueStatus.fromJson(JSONObject(base.toString()).put("active", Int.MAX_VALUE)))
        assertNull(NearbyQueueStatus.fromJson(JSONObject(base.toString()).put("bytesPerSecond", -1)))
        assertTrue(NearbyQueueStatus.fromJson(base) != null)
    }

    @Test fun unknownActiveRateDoesNotBecomeAClaimedZero() {
        val status = NearbyQueueStatusPolicy.snapshot(listOf(item("DOWNLOADING", 50), itemWithoutSpeed("DOWNLOADING")))
        assertEquals(2, status.active)
        assertNull(status.bytesPerSecond)
        assertNull(NearbyQueueStatusPolicy.snapshot(listOf(item("DOWNLOADING", 0))).bytesPerSecond)
        assertEquals(JSONObject.NULL, status.toJson().get("bytesPerSecond"))
    }

    private fun item(state: String, speed: Long = 0) = DownloadItem(JSONObject()
        .put("id", "fixture-only")
        .put("name", "must-not-leak")
        .put("virtualUri", "https://example.invalid/fixture")
        .put("state", state)
        .put("speed", speed))

    private fun itemWithoutSpeed(state: String) = DownloadItem(JSONObject().put("state", state))
}
