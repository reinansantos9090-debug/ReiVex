package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadReviewMetadataTest {
    @Test fun selectedBrowserFileIsCheckedWithoutAnExplicitRefresh() {
        val target = "https://media.example/video?id=1&sig=a%2Bb"
        val plan = planDownloadReviewMetadata(" $target ", fromBrowser = true, hlsHint = false)
        assertEquals(target, plan?.url)
        assertEquals(true, plan?.headersOnly)
        assertEquals(true, planDownloadReviewMetadata("https://example.com/file.zip", true, false)?.headersOnly)
    }

    @Test fun knownPlaylistCanUseManifestMetadataButSignedDirectFilesStayLimited() {
        assertEquals(false, planDownloadReviewMetadata("https://example.com/play?sig=1", true, true)?.headersOnly)
        assertEquals(false, planDownloadReviewMetadata("https://example.com/master.m3u8?sig=1", true, false)?.headersOnly)
        assertEquals(false, planDownloadReviewMetadata("https://example.com/manifest.mpd", true, false)?.headersOnly)
        assertEquals(true, planDownloadReviewMetadata("https://example.com/download?token=abc", false, false)?.headersOnly)
        assertEquals(false, planDownloadReviewMetadata("https://example.com/file.zip", false, false)?.headersOnly)
    }

    @Test fun invalidOrCredentialEmbeddedUrlNeverStartsAProbe() {
        for (url in listOf("", "copy link here", "content://local/video", "https://u:p@example.com/video")) {
            assertNull(planDownloadReviewMetadata(url, true, false))
        }
    }
}
