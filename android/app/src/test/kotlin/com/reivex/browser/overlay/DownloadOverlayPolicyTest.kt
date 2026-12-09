package com.reivex.browser.overlay

import com.reivex.browser.widgets.DownloadWidgetSnapshot
import org.junit.Assert.*
import org.junit.Test

class DownloadOverlayPolicyTest {
    private val progress = DownloadWidgetSnapshot(2, 0, 35, false)

    @Test fun hidesWithoutOptInOrPermissionOrWhileIdle() {
        assertFalse(DownloadOverlayPolicy.show(enabled = false, permitted = true, outsideApp = true, progress))
        assertFalse(DownloadOverlayPolicy.show(enabled = true, permitted = false, outsideApp = true, progress))
        assertFalse(DownloadOverlayPolicy.show(enabled = true, permitted = true, outsideApp = false, progress))
        assertFalse(DownloadOverlayPolicy.show(true, true, true, DownloadWidgetSnapshot(0, 2, null, false)))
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
