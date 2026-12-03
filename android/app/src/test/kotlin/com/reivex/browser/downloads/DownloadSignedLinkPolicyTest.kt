package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadSignedLinkPolicyTest {
    @Test fun avoidsExtraRequestsBeforeTransferForSignedLinks() {
        assertTrue(DownloadSignedLinkPolicy.avoidPrefetch(
            "https://media.example/resource/video.mp4?sign=abc&t=99999"))
        assertTrue(DownloadSignedLinkPolicy.avoidPrefetch(
            "https://storage.example/movie.mp4?X-Amz-Signature=a&X-Amz-Expires=300"))
        assertTrue(DownloadSignedLinkPolicy.avoidPrefetch(
            "https://cdn.example/media?token=opaque"))
    }
    @Test fun conservativelyAvoidsPrefetchWhenTheSignatureIsEncodedOrBeyondTheScanLimit() {
        assertTrue(DownloadSignedLinkPolicy.avoidPrefetch(
            "https://media.example/asset?%73%69gnature=opaque"))
        val overLimit = "https://media.example/asset?" + (1..101).joinToString("&") { "x$it=1" }
        assertTrue(DownloadSignedLinkPolicy.avoidPrefetch(overLimit))
        assertFalse(DownloadSignedLinkPolicy.hasSignature(overLimit))
        assertTrue(DownloadSignedLinkPolicy.hasSignature("https://media.example/asset?%73%69gnature=opaque"))
        assertFalse(DownloadSignedLinkPolicy.avoidPrefetch(
            "https://media.example/asset?%71uality=720&name=a%2Bb"))
    }

    @Test fun allowsSafeMetadataPreviewForOrdinaryUrls() {
        assertFalse(DownloadSignedLinkPolicy.avoidPrefetch(
            "https://example.org/downloads/movie.mp4?quality=720"))
        assertFalse(DownloadSignedLinkPolicy.avoidPrefetch(
            "https://example.org/downloads/movie.mp4"))
    }
}
