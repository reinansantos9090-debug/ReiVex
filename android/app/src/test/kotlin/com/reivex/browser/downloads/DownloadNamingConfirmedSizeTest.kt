package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadNamingConfirmedSizeTest {
    private val url = "https://example.org/item.pdf"
    private val name = "item.pdf"
    private val prefix = DownloadRenameRule.Operation.Prefix("large-")
    private val sized = requireNotNull(DownloadNamingRules.validated("example.org", "pdf", prefix, 10, 30))
    private val fallback = requireNotNull(DownloadNamingRules.validated(null, "pdf", DownloadRenameRule.Operation.Prefix("other-")))
    private fun suggestion(size: Long?, manual: Boolean = false) = DownloadNamingRules.suggest(
        listOf(sized, fallback), url, name, newFileReview = true, userChoseName = manual, confirmedSize = size,
    )?.proposedFilename

    @Test fun optionalBoundsAreInclusiveAndRequireConfirmedSize() {
        assertEquals("large-item.pdf", suggestion(10))
        assertEquals("large-item.pdf", suggestion(30))
        for (value in listOf(null, 0L, 9L, 31L)) assertEquals("other-item.pdf", suggestion(value))
        assertNull(suggestion(20, manual = true))
        assertNull(DownloadNamingRules.validated(null, null, prefix, 10, 30))
        assertNull(DownloadNamingRules.validated("example.org", "pdf", prefix, -1, 30))
        assertNull(DownloadNamingRules.validated("example.org", "pdf", prefix, 31, 30))
    }

    @Test fun nonCurrentOrUnverifiedProbeCannotQualifyABound() {
        assertEquals(20L, DownloadNamingRules.confirmedSize(20, true, "head", url, url))
        for (source in listOf(null, "hydrax-url", "googlevideo-uri", "shared-metadata")) {
            assertNull(DownloadNamingRules.confirmedSize(20, true, source, url, url))
        }
        assertNull(DownloadNamingRules.confirmedSize(20, false, "head", url, url))
        assertNull(DownloadNamingRules.confirmedSize(20, true, "head", url + "?old", url))
        assertNull(DownloadNamingRules.confirmedSize(0, true, "head", url, url))
    }
}
