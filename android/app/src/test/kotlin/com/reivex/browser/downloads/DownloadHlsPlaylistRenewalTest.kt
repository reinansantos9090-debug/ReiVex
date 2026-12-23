package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadHlsPlaylistRenewalTest {
    private fun playlist(token: String, host: String = "cdn.example", count: Int = 146): String =
        buildString {
            append("#EXTM3U\n#EXT-X-TARGETDURATION:10\n")
            for (i in 0 until count) {
                append("#EXTINF:10.0,\nhttps://$host/seg$i.ts?token=$token\n")
            }
            append("#EXT-X-ENDLIST\n")
        }

    @Test fun tokenRotationKeepsStructuralFingerprintAndCompatibility() {
        val old = DownloadHls.parse(playlist("velho"), "https://cdn.example/list.m3u8")
        val fresh = DownloadHls.parse(playlist("novo"), "https://cdn.example/list.m3u8")
        assertEquals(hlsStructuralFingerprint(old), hlsStructuralFingerprint(fresh))
        assertTrue(hlsRenewalCompatible(old, fresh))
        // CDN host rotation is legitimate too.
        val moved = DownloadHls.parse(
            playlist("novo", host = "cdn2.example"), "https://cdn.example/list.m3u8")
        assertTrue(hlsRenewalCompatible(old, moved))
    }

    @Test fun differentTimelineIsNotCompatible() {
        val old = DownloadHls.parse(playlist("a"), "https://cdn.example/list.m3u8")
        val shorter = DownloadHls.parse(playlist("b", count = 145), "https://cdn.example/list.m3u8")
        assertFalse(hlsRenewalCompatible(old, shorter))
        val otherDuration = DownloadHls.parse(
            playlist("b").replace("#EXTINF:10.0,", "#EXTINF:9.0,"),
            "https://cdn.example/list.m3u8")
        assertFalse(hlsRenewalCompatible(old, otherDuration))
    }
}
