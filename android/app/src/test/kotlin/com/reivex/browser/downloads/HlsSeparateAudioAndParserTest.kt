package com.reivex.browser.downloads

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HlsSeparateAudioAndParserTest {
    private val base = "https://cdn.example/show/list.m3u8"

    @Test fun separateAudioVariantEnqueuesMasterNotSilentVariant() {
        val master = BrowserMediaOption(
            "https://cdn.example/master.m3u8", "https://page.example/episode",
            "player", "Qualidade não informada", "hls", "source", receivedAt = 100L,
        )
        val variant = master.copy(
            url = "https://cdn.example/720/video.m3u8", quality = "720p",
            origin = "master", mimeHint = "application/vnd.apple.mpegurl",
            separateAudio = true, masterUrl = master.url,
        )
        val muxed = master.copy(
            url = "https://cdn.example/360/video.m3u8", quality = "360p",
            origin = "master", mimeHint = "application/vnd.apple.mpegurl",
            separateAudio = false, masterUrl = master.url,
        )
        val choices = BrowserMediaResults.combine(emptyList(), listOf(master, variant, muxed))
        assertEquals(listOf("720p", "360p"), choices.map { it.quality })
        val separate = choices.first { it.quality == "720p" }
        assertEquals(master.url, separate.masterUrl)
        assertEquals(master.url, separate.downloadUrl)
        // A muxed variant keeps the exact quality the user picked.
        assertEquals(muxed.url, choices.first { it.quality == "360p" }.downloadUrl)
    }

    @Test fun discontinuityIsAcceptedAndFlaggedOnNextSegment() {
        val playlist = DownloadHls.parse(
            "#EXTM3U\n#EXT-X-DISCONTINUITY-SEQUENCE:2\n#EXTINF:4,\na.ts\n" +
                "#EXT-X-DISCONTINUITY\n#EXTINF:4,\nb.ts\n#EXT-X-ENDLIST", base,
        )
        assertEquals(2, playlist.segments.size)
        assertFalse(playlist.segments[0].discontinuityBefore)
        assertTrue(playlist.segments[1].discontinuityBefore)
    }

    @Test fun tsIntegrityRestartsCountersOnlyAtDiscontinuity() {
        fun packet(counter: Int) = ByteArray(188) { 0xff.toByte() }.apply {
            this[0] = 0x47; this[1] = 0x01; this[2] = 0x00
            this[3] = (0x10 or (counter and 15)).toByte()
        }
        val guard = DownloadTsSegmentIntegrity()
        guard.accept(packet(5), 0, 188); guard.finishSegment()
        guard.discontinuity()
        // Counter restart that would otherwise read as lost packets.
        guard.accept(packet(0), 0, 188); guard.finishSegment()
    }

    @Test fun vodWithoutEndlistNeedsExplicitVodType() {
        val vod = DownloadHls.parse(
            "#EXTM3U\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:4,\na.ts\n", base,
        )
        assertEquals(1, vod.segments.size)
        // No ENDLIST and no VOD declaration may still be live: refuse.
        try {
            DownloadHls.parse("#EXTM3U\n#EXTINF:4,\na.ts\n", base)
            fail("Live playlist accepted")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test fun changedInitIsKeptPerSegmentAndCountedAsPart() {
        val playlist = DownloadHls.parse(
            "#EXTM3U\n#EXT-X-MAP:URI=\"init1.mp4\"\n#EXTINF:4,\na.m4s\n" +
                "#EXT-X-DISCONTINUITY\n#EXT-X-MAP:URI=\"init2.mp4\",BYTERANGE=\"200@0\"\n" +
                "#EXTINF:4,\nb.m4s\n#EXTINF:4,\nc.m4s\n#EXT-X-ENDLIST", base,
        )
        assertEquals("https://cdn.example/show/init1.mp4", playlist.init)
        assertEquals(
            listOf("init1.mp4", "init2.mp4", "init2.mp4"),
            playlist.segments.map { it.init?.substringAfterLast('/') },
        )
        assertEquals(200L, playlist.segments[1].initByteSpan?.length)
        // 3 segments + 2 init parts.
        assertEquals(5, playlist.partCount)
    }

    @Test fun bomAndGzipPlaylistsDecode() {
        val text = "#EXTM3U\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST"
        assertEquals(1, DownloadHls.parse("\uFEFF$text", base).segments.size)
        val gzipped = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        }.toByteArray()
        assertEquals(text, DownloadHls.decodePlaylistText(gzipped))
        assertEquals(text, DownloadHls.decodePlaylistText(text.toByteArray(Charsets.UTF_8)))
        try {
            DownloadHls.decodePlaylistText(byteArrayOf(0x1f, 0x8b.toByte(), 1, 2, 3))
            fail("Corrupt gzip accepted")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test fun skipAndGapRefuseInsteadOfTruncatingSilently() {
        listOf(
            "#EXTM3U\n#EXT-X-SKIP:SKIPPED-SEGMENTS=3\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST",
            "#EXTM3U\n#EXTINF:4,\n#EXT-X-GAP\na.ts\n#EXT-X-ENDLIST",
        ).forEach { text ->
            try {
                DownloadHls.parse(text, base)
                fail("Incomplete playlist accepted: $text")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test fun lowercaseKeyMethodAndAttributesAreTolerated() {
        val playlist = DownloadHls.parse(
            "#EXTM3U\n#EXT-X-KEY:method=aes-128,uri=\"key.bin\",keyformat=\"identity\"\n" +
                "#EXTINF:4,\na.ts\n#EXT-X-ENDLIST", base,
        )
        assertEquals("https://cdn.example/show/key.bin", playlist.segments.single().key)
    }

    @Test fun discoveryToleratesBomMaster() {
        val source = BrowserMediaOption(
            "https://cdn.example/master.m3u8", "https://page.example/episode",
            "player", "Qualidade não informada", "hls", "source",
        )
        val variants = BrowserHlsDiscovery.variants(
            "\uFEFF#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720,AUDIO=\"audio\"\n720.m3u8\n",
            source.url, source,
        )
        assertEquals(listOf("720p"), variants.map { it.quality })
        assertTrue(variants.single().separateAudio)
        assertEquals(source.url, variants.single().masterUrl)
    }
}
