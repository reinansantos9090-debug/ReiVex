package com.reivex.browser.overlay

import org.junit.Assert.*
import org.junit.Test

class DownloadOverlayPolicyTest {
    private val progress = DownloadOverlayReading(2, 0, null, 35, 35L, 100L, null, false)

    @Test fun hidesWithoutOptInOrPermissionOrWhileIdle() {
        assertFalse(DownloadOverlayPolicy.show(enabled = false, permitted = true, outsideApp = true, progress))
        assertFalse(DownloadOverlayPolicy.show(enabled = true, permitted = false, outsideApp = true, progress))
        assertFalse(DownloadOverlayPolicy.show(enabled = true, permitted = true, outsideApp = false, progress))
        assertFalse(DownloadOverlayPolicy.show(true, true, true, DownloadOverlayReading(0, 2, null, null, null, null, null, false)))
        assertTrue(DownloadOverlayPolicy.show(true, true, true, progress))
    }

    @Test fun widthAndOpacityStayWithinWindowAndSystemBounds() {
        assertEquals(350, DownloadOverlayPolicy.widthPixels(500, 70, 50))
        assertEquals(150, DownloadOverlayPolicy.widthPixels(500, 10, 50))
        assertEquals(450, DownloadOverlayPolicy.widthPixels(500, 900, 50))
        assertEquals(1, DownloadOverlayPolicy.widthPixels(0, 70, 50))
        assertEquals(.6f, DownloadOverlayPolicy.opacity(90, .6f), .001f)
        assertEquals(.2f, DownloadOverlayPolicy.opacity(0, .8f), .001f)
        assertEquals(.75f, DownloadOverlayPolicy.opacity(100, .8f), .001f)
    }

    @Test fun sanitizesPreferencesWithoutChangingDisabledState() {
        val original = DownloadOverlayConfig(widthPercent = 300, heightDp = 12, foreground = "other", background = "other")
        val safe = DownloadOverlayPolicy.sanitize(original)
        assertFalse(safe.enabled)
        assertEquals(90, safe.widthPercent)
        assertEquals(32, safe.heightDp)
        assertEquals("blue", safe.foreground)
        assertEquals("slate", safe.background)
    }
}

class DownloadOverlayDetailsTest {
    @Test fun measuresOnlyActiveAndNeverInventsMissingTotalsOrRates() {
        val rows = listOf(
            DownloadOverlayTransfer("first", "DOWNLOADING", 10, 100, 1024),
            DownloadOverlayTransfer("next", "DOWNLOADING", 20, 100, null),
            DownloadOverlayTransfer("ignored", "COMPLETE", 900, 900, 1000),
            DownloadOverlayTransfer("waiting", "WAITING", 50, 100, 1000),
        )
        val summary = DownloadOverlayPolicy.reading(rows.asSequence(), DownloadOverlayMode.TOTAL, null)
        assertEquals(2, summary.active)
        assertEquals(1, summary.waiting)
        assertEquals(15, summary.percent)
        assertEquals(30L, summary.bytes)
        assertNull(summary.speed)
        val unknown = DownloadOverlayPolicy.reading(
            (rows + DownloadOverlayTransfer("stream", "DOWNLOADING", 500, null, null, true)).asSequence(),
            DownloadOverlayMode.TOTAL, null,
        )
        assertNull(unknown.percent)
        assertNull(unknown.bytes)
        assertNull(unknown.speed)
    }

    @Test fun individualRemainsOnTheSameActiveTransferUntilItEnds() {
        val rows = listOf(
            DownloadOverlayTransfer("new", "DOWNLOADING", 2, 10, null),
            DownloadOverlayTransfer("existing", "DOWNLOADING", 50, 100, 1000),
        )
        val one = DownloadOverlayPolicy.reading(rows.asSequence(), DownloadOverlayMode.ONE, "existing")
        assertEquals("existing", one.selectedId)
        assertEquals(50, one.percent)
        val next = DownloadOverlayPolicy.reading(rows.take(1).asSequence(), DownloadOverlayMode.ONE, "existing")
        assertEquals("new", next.selectedId)
    }

    @Test fun clampsOffsetsInTheSpaceThatRemainsAfterLayout() {
        val wide = DownloadOverlayPolicy.geometry(700, 360, 650, 140, DownloadOverlayPlacement.TOP_CENTER, -400, 400)
        assertEquals(-25, wide.x)
        assertEquals(220, wide.y)
        val corner = DownloadOverlayPolicy.geometry(400, 320, 600, 512, DownloadOverlayPlacement.BOTTOM_RIGHT, -20, 32)
        assertEquals(400, corner.width)
        assertEquals(320, corner.height)
        assertEquals(0, corner.x)
        assertEquals(0, corner.y)
    }

    @Test fun consentIsNotNeededForAnonymousCountsButFieldsAreExplicit() {
        val initial = DownloadOverlayConfig()
        assertEquals(setOf(DownloadOverlayField.ACTIVE, DownloadOverlayField.PERCENT, DownloadOverlayField.STATUS), initial.fields)
        assertFalse(initial.fields.contains(DownloadOverlayField.BYTES))
        assertFalse(initial.fields.contains(DownloadOverlayField.SPEED))
        assertTrue(DownloadOverlayPolicy.sanitize(initial.copy(fields = emptySet())).fields.isEmpty())
        val first = DownloadOverlayReading(1, 0, "old", 10, 10L, 100L, null, false)
        assertFalse(DownloadOverlayPolicy.shouldPublish(first, first.copy(percent = 11), elapsed = 100))
        assertTrue(DownloadOverlayPolicy.shouldPublish(first, first.copy(percent = 11), elapsed = 4000))
        assertTrue(DownloadOverlayPolicy.shouldPublish(first, first.copy(selectedId = "new"), elapsed = 100))
    }
}
