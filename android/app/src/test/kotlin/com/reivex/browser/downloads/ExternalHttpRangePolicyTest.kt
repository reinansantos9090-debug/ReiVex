package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class ExternalHttpRangePolicyTest {
    @Test fun protectsOpaqueSignedAndRedirectedExternalOffers() {
        val direct = "https://cdn.example/episode.mp4"
        val opaque = "https://cdn.example/handoff/opaque"
        val signed = "$direct?token=fixture"
        assertTrue(ExternalHttpRangePolicy.keepResponse(true, opaque, opaque))
        assertTrue(ExternalHttpRangePolicy.keepResponse(true, signed, signed))
        assertTrue(ExternalHttpRangePolicy.keepResponse(true, direct, "$direct?ticket=fixture"))
        assertTrue(ExternalHttpRangePolicy.keepResponse(true, direct, "https://other.example/episode.mp4"))
    }

    @Test fun ordinaryUnsignedDirectFilesAndNonHandoffDownloadsRetainParallelSupport() {
        val direct = "https://cdn.example/episode.mp4"
        assertFalse(ExternalHttpRangePolicy.keepResponse(true, direct, direct))
        assertFalse(ExternalHttpRangePolicy.keepResponse(false, "https://cdn.example/opaque", direct))
        assertEquals(32, downloadConnectionCount("32", 0))
    }
}
