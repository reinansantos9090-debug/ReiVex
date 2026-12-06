package com.reivex.browser.downloads

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class FreshLinkWorklistTest {
    private fun row(state: String, status: Int) = JSONObject().put("state", state).put("lastHttpStatus", status)

    @Test fun onlyFailedHttpRowsThatCanBeReviewedAreListed() {
        for (code in listOf(401, 403, 404, 410)) {
            assertTrue(BrowserLinkRenewalPolicy.needsFreshLink(row("ERROR", code)))
            for (state in listOf("QUEUED", "DOWNLOADING", "WAITING", "PAUSED", "COMPLETE", "CORRUPT", "CANCELLED"))
                assertFalse(BrowserLinkRenewalPolicy.needsFreshLink(row(state, code)))
        }
        for (code in listOf(-1, 408, 429, 500, 502, 503))
            assertFalse(BrowserLinkRenewalPolicy.needsFreshLink(row("ERROR", code)))
    }

    @Test fun alternateProtocolsAndPendingCleanupNeverEnterTheWorklist() {
        for (marker in listOf(DOWNLOAD_WEBDAV_SOURCE, DOWNLOAD_SFTP_SOURCE, DOWNLOAD_FTPS_SOURCE,
            "transferCleanupPending")) {
            assertFalse(BrowserLinkRenewalPolicy.needsFreshLink(row("ERROR", 403).put(marker, true)))
        }
    }
}
