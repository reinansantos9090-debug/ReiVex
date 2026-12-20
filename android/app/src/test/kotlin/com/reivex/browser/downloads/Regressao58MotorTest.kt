package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regressions introduced by the Audit 2.0 PRs #57/#58 (engine/queue). */
class Regressao58MotorTest {

    @Test fun pinnedShortcutTargetsExportedAliasNotUnexportedActivity() {
        // DownloadBrowserActivity is exported=false since #58; the launcher
        // fires pinned shortcuts from another process, so the intent must
        // name the exported activity-alias that forwards to it.
        assertEquals(
            "com.reivex.browser.BrowserShortcutHandler",
            BrowserHomeScreenShortcut.EXPORTED_BROWSER_ALIAS,
        )
    }

    @Test fun crossHostHopExemptsReturnToOriginHost() {
        // Initial derived resource on a CDN: enforced.
        assertTrue(DownloadHttp.isCrossHostHop("nas.local", null, "cdn.example", true))
        // Redirect CDN -> another CDN: enforced.
        assertTrue(DownloadHttp.isCrossHostHop("nas.local", "cdn.example", "cdn2.example", true))
        // Redirect back to the origin host the user chose (LAN NAS): exempt.
        assertFalse(DownloadHttp.isCrossHostHop("nas.local", "cdn.example", "nas.local", true))
        // Same-host redirect on the CDN: not a new hop (pin is kept by caller).
        assertFalse(DownloadHttp.isCrossHostHop("nas.local", "cdn.example", "cdn.example", true))
        // Initial same-host resource: not derived.
        assertFalse(DownloadHttp.isCrossHostHop("nas.local", null, "nas.local", false))
        // Host comparison is case-insensitive.
        assertFalse(DownloadHttp.isCrossHostHop("NAS.local", "cdn.example", "nas.LOCAL", true))
    }

    @Test fun filterValidatorsOnlyUsableWithCachedCopyOnDisk() {
        assertTrue(BrowserFilterLists.validatorsUsable(cacheExists = true, fetchedAt = 123L))
        // Cache deleted/corrupt: a 304 would pin the bundled snapshot forever.
        assertFalse(BrowserFilterLists.validatorsUsable(cacheExists = false, fetchedAt = 123L))
        // Only the bundled snapshot loaded (never fetched): no validators.
        assertFalse(BrowserFilterLists.validatorsUsable(cacheExists = true, fetchedAt = 0L))
        assertFalse(BrowserFilterLists.validatorsUsable(cacheExists = false, fetchedAt = 0L))
    }
}
