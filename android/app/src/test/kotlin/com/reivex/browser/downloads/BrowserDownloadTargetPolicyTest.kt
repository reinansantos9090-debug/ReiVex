package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserDownloadTargetPolicyTest {
    @Test fun landingPageIsNeverPromotedByAFileNameOrMediaHint() {
        val url = "https://ads-fixture.example/landers/campaign/index.php?video=1"
        assertFalse(BrowserDownloadTargetPolicy.allows(url, "video/mp4"))
        assertFalse(BrowserDownloadTargetPolicy.allows(url, "video/mp4", responseObserved = true))
        assertFalse(BrowserDownloadTargetPolicy.allows(url, "video/mp4", playerConfirmed = true))
    }

    @Test fun anHtmlWrapperDoesNotBecomeAnMp4FromItsQueryOrDomHint() {
        assertFalse(BrowserDownloadTargetPolicy.allows("https://site.example/embed/4?name=movie.mp4", "video/mp4"))
        assertFalse(BrowserDownloadTargetPolicy.allows("https://site.example/index.php?video=1", "video/mp4"))
        assertFalse(BrowserDownloadTargetPolicy.allows("https://site.example/file.mp4", "text/html", responseObserved = true))
    }

    @Test fun transportSegmentsAreNotStandaloneDownloads() {
        assertFalse(BrowserDownloadTargetPolicy.allows(
            "https://cdn.example/part.bin", "video/iso.segment", responseObserved = true,
        ))
        assertFalse(BrowserDownloadTargetPolicy.allows(
            "https://cdn.example/segment.ts", "video/mp2t", responseObserved = true,
        ))
    }

    @Test fun evidenceOfAnActualFilePreservesPhpAndOpaqueEndpoints() {
        assertTrue(BrowserDownloadTargetPolicy.allows("https://site.example/index.php?sig=a%2Bb", "video/mp4", responseObserved = true))
        assertTrue(BrowserDownloadTargetPolicy.allows("https://site.example/watch/episode.mp4"))
        assertTrue(BrowserDownloadTargetPolicy.allows("https://site.example/download", "application/zip",
            "attachment; filename=pack.zip", responseObserved = true))
        assertTrue(BrowserDownloadTargetPolicy.allows("https://cdn.example/secure?token=a%2Bb", "audio/mpeg",
            responseObserved = true))
    }

    @Test fun acceptsConfirmedOrdinaryFilesWithoutPromotingHtmlErrorPages() {
        assertTrue(BrowserDownloadTargetPolicy.allows("https://example.test/index.php", "image/webp", responseObserved = true))
        assertTrue(BrowserDownloadTargetPolicy.allows("https://example.test/watch/report.docx"))
        assertFalse(BrowserDownloadTargetPolicy.allows("https://example.test/app.apk", "text/html",
            "attachment; filename=app.apk", responseObserved = true))
        assertTrue(BrowserDownloadTargetPolicy.allows("https://example.test/download", "text/html",
            "attachment; filename=report.html", responseObserved = true))
    }

    @Test fun observedEpubDoesNotGiveDeclaredHintsObservedResponsePrivileges() {
        val url = "https://cdn.example/index.php?id=book"
        assertTrue(BrowserDownloadTargetPolicy.allows(url, "application/epub+zip", responseObserved = true))
        assertFalse(BrowserDownloadTargetPolicy.allows(url, "application/epub+zip"))
        assertFalse(BrowserDownloadTargetPolicy.allows("https://site.example/page.html", "application/pdf"))
    }
}
