package com.reivex.browser.downloads

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * HLS tolerance + adaptive HTTP error policy (fix61, items 2/5/7/10).
 * Pure JVM: no network, no Android. Fixtures are inline playlists.
 */
class HlsParserAndHttpErrorTest {
    private val base = "https://cdn.example/show/list.m3u8"

    // --- Item 2: cleartext media allowed, AES key stays HTTPS-only ---

    @Test fun httpsManifestMayNameHttpSegmentInitAndVariant() {
        listOf(
            "http://media.example/seg1.ts",
            "http://media.example/init.mp4",
            "http://media.example/720/video.m3u8",
        ).forEach { resource ->
            DownloadNetworkPolicy.validateManifestResourceUrl(
                "https://cdn.example/master.m3u8", resource,
            )
        }
    }

    @Test fun httpsManifestKeyOverHttpIsRefused() {
        try {
            DownloadHttp.validateSensitiveResourceUrl(
                "https://cdn.example/master.m3u8", "http://media.example/key.bin",
            )
            fail("Cleartext AES key accepted for HTTPS playlist")
        } catch (_: IllegalArgumentException) {
        }
        // HTTPS key, and any key of an HTTP playlist the user chose, still work.
        DownloadHttp.validateSensitiveResourceUrl(
            "https://cdn.example/master.m3u8", "https://media.example/key.bin",
        )
        DownloadHttp.validateSensitiveResourceUrl(
            "http://cdn.example/master.m3u8", "http://media.example/key.bin",
        )
    }

    // --- Item 5: HTTP status preserved, permanent consistently ---

    @Test fun permanentStatusesPreserveCodeForPlaylistAndSegment() {
        for (status in listOf(401, 403, 404, 410)) {
            for (resource in listOf("a playlist HLS", "um segmento HLS", "o manifest DASH")) {
                try {
                    requireAdaptiveHttpStatus(status, 200, resource)
                    fail("HTTP $status accepted for $resource")
                } catch (error: DownloadPermanentHttpFailure) {
                    assertEquals(status, error.status)
                    assertTrue(error.message!!.contains("HTTP $status"))
                    assertTrue(error.message!!.contains(resource))
                    assertTrue(error.message!!.contains("expirado"))
                }
            }
        }
    }

    @Test fun retryableStatusesStayRetryableAndSuccessPasses() {
        for (status in listOf(408, 425, 429, 500, 503)) {
            try {
                throwIfRetryableDownloadHttpStatus(status) { null }
                fail("HTTP $status not retryable")
            } catch (error: DownloadRetryableHttpFailure) {
                assertEquals(status, error.status)
            }
        }
        requireAdaptiveHttpStatus(200, 200, "a playlist HLS")
        requireAdaptiveHttpStatus(206, 206, "um segmento HLS")
        // Range ignored by the server (200 where 206 was required) is a
        // definitive refusal with the code preserved, not a silent retry.
        try {
            requireAdaptiveHttpStatus(200, 206, "um segmento HLS")
            fail("Ignored byte range accepted")
        } catch (error: DownloadPermanentHttpFailure) {
            assertEquals(200, error.status)
        }
    }

    // --- Item 7: tolerant parser ---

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
        // No ENDLIST and no VOD declaration may still be live: refuse rather
        // than publish a truncated file as complete.
        try {
            DownloadHls.parse("#EXTM3U\n#EXTINF:4,\na.ts\n", base)
            fail("Live playlist accepted")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test fun segmentsAfterEndlistAreIgnored() {
        val playlist = DownloadHls.parse(
            "#EXTM3U\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST\n#EXTINF:4,\nb.ts\n", base,
        )
        assertEquals(listOf("https://cdn.example/show/a.ts"), playlist.segments.map { it.url })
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

    @Test fun lowercaseKeyMethodAttributesAndTypeAreTolerated() {
        val playlist = DownloadHls.parse(
            "#EXTM3U\n#EXT-X-KEY:method=aes-128,uri=\"key.bin\",keyformat=\"identity\"\n" +
                "#EXTINF:4,\na.ts\n#EXT-X-ENDLIST", base,
        )
        assertEquals("https://cdn.example/show/key.bin", playlist.segments.single().key)

        val master = "#EXTM3U\n" +
            "#EXT-X-MEDIA:type=audio,group-id=\"audio\",name=\"Main\",default=yes,uri=\"audio.m3u8\"\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=2000000,AUDIO=\"audio\"\nvideo.m3u8\n"
        val variant = HlsAssemblyPlan.chooseVariant(master, "https://cdn.example/master.m3u8")
        val tracks = HlsAssemblyPlan.externalTracks(master, "https://cdn.example/master.m3u8", variant)
        assertEquals(1, tracks.size)
        assertEquals(StreamTrackType.AUDIO, tracks.single().type)
        assertTrue(tracks.single().defaultTrack)
    }

    @Test fun malformedExtinfAndSequenceFailWithClearMessage() {
        listOf(
            "#EXTM3U\n#EXTINF:abc,\na.ts\n#EXT-X-ENDLIST",
            "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:xyz\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST",
        ).forEach { text ->
            try {
                DownloadHls.parse(text, base)
                fail("Malformed playlist accepted: $text")
            } catch (error: IllegalArgumentException) {
                assertTrue(error.message!!.contains("HLS"))
            }
        }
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

    @Test fun conservativeRetryKeepsOnlyUserAgentAndReferer() {
        val headers = mapOf(
            "User-Agent" to "PlayerUA",
            "Referer" to "https://site.example/watch/ep1",
            "Origin" to "https://site.example",
            "X-Playback-Id" to "abc",
            "Cookie" to "session=secret",
        )
        assertEquals(headers, conservativeHlsHeaders(headers, conservative = false))
        assertEquals(
            mapOf("User-Agent" to "PlayerUA",
                "Referer" to "https://site.example/watch/ep1"),
            conservativeHlsHeaders(headers, conservative = true),
        )
    }

    @Test fun conservativeRetryOnlyForPlainIoRefusalShape() {
        assertTrue(hlsConservativeRetryWorthTrying(
            java.io.IOException("O servidor respondeu sem entregar nenhum dado do segmento HLS (resposta vazia)")))
        assertTrue(hlsConservativeRetryWorthTrying(
            java.io.IOException("Pacote MPEG-TS inválido ou erro de transporte")))
        assertFalse(hlsConservativeRetryWorthTrying(
            DownloadPermanentHttpFailure(403, "um segmento HLS")))
        assertFalse(hlsConservativeRetryWorthTrying(
            DownloadRetryableHttpFailure(503, null)))
        assertFalse(hlsConservativeRetryWorthTrying(
            java.net.SocketTimeoutException("timeout")))
        assertFalse(hlsConservativeRetryWorthTrying(
            java.net.UnknownHostException("cdn")))
        assertFalse(hlsConservativeRetryWorthTrying(
            IllegalArgumentException("Playlist HLS inválida")))
        // A named block-page body is exactly the refusal shape the
        // header-shape fallback exists for.
        assertTrue(hlsConservativeRetryWorthTrying(
            HlsSegmentBodyFailure(HlsSegmentBodyKind.HTML)))
    }

    @Test fun attemptHeaderShapesOnlyShrink() {
        val headers = mapOf(
            "User-Agent" to "PlayerUA",
            "Referer" to "https://site.example/watch/ep1",
            "Origin" to "https://site.example",
            "X-Playback-Id" to "abc",
        )
        assertEquals(headers, hlsAttemptHeaders(headers, 0))
        assertEquals(
            mapOf("User-Agent" to "PlayerUA",
                "Referer" to "https://site.example/watch/ep1"),
            hlsAttemptHeaders(headers, 1),
        )
        assertEquals(mapOf("User-Agent" to "PlayerUA"), hlsAttemptHeaders(headers, 2))
    }

    @Test fun segmentRecoveryShapesCoverMidPlaylistFailures() {
        // Plain segment deep into the playlist: header shapes only.
        assertEquals(
            listOf(0, 1, 2),
            hlsSegmentAttempts(encrypted = false, explicitIv = false,
                sequence = 4, index = 4).map { it.headerAttempt },
        )
        // Encryption starting mid-playlist with an explicit IV: fresh key
        // on every retry plus the standard IV derivations encoders use.
        val encrypted = hlsSegmentAttempts(encrypted = true, explicitIv = true,
            sequence = 104, index = 4)
        assertEquals(
            listOf(HlsIvMode.DECLARED, HlsIvMode.DECLARED, HlsIvMode.SEQUENCE,
                HlsIvMode.ZERO, HlsIvMode.INDEX, HlsIvMode.DECLARED,
                HlsIvMode.DECLARED),
            encrypted.map { it.ivMode },
        )
        assertTrue(encrypted.any { it.plaintext })
        assertTrue(encrypted.filter { !it.plaintext }.drop(1).all { it.freshKey })
        assertEquals(2, encrypted.last().headerAttempt)
        // No explicit IV and sequence == index: no duplicate derivations.
        assertEquals(
            listOf(HlsIvMode.DECLARED, HlsIvMode.DECLARED, HlsIvMode.ZERO,
                HlsIvMode.DECLARED, HlsIvMode.DECLARED),
            hlsSegmentAttempts(encrypted = true, explicitIv = false,
                sequence = 4, index = 4).map { it.ivMode },
        )
        // Declared clear after encrypted segments: previous-key shape.
        val afterKey = hlsSegmentAttempts(encrypted = false, explicitIv = false,
            sequence = 4, index = 4, hasPreviousKey = true)
        assertTrue(afterKey.any { it.previousKey })
    }

    @Test fun classifiedBodyFailureRetriesMidPlaylistButPlainIoDoesNot() {
        val unknown = HlsSegmentBodyFailure(HlsSegmentBodyKind.UNKNOWN)
        assertTrue(hlsSegmentRetryWorthTrying(unknown, index = 4, count = 23_000_000))
        assertTrue(hlsSegmentRetryWorthTrying(
            HlsSegmentBodyFailure(HlsSegmentBodyKind.HTML), index = 4, count = 23_000_000))
        assertFalse(hlsSegmentRetryWorthTrying(
            HlsSegmentBodyFailure(HlsSegmentBodyKind.TS_192), index = 4, count = 23_000_000))
        assertFalse(hlsSegmentRetryWorthTrying(
            java.io.IOException("Pacote MPEG-TS inválido ou erro de transporte"),
            index = 4, count = 23_000_000))
        assertTrue(hlsSegmentRetryWorthTrying(
            java.io.IOException("Pacote MPEG-TS inválido ou erro de transporte"),
            index = 0, count = 0))
    }

    @Test fun segmentFailureMessageNamesPositionAndDeclaredCrypto() {
        val unknown = HlsSegmentBodyFailure(HlsSegmentBodyKind.UNKNOWN)
        assertEquals(
            "Segmento HLS 5/146 com conteúdo não reconhecido (sem criptografia declarada)",
            hlsSegmentFailureMessage(unknown, index = 4, total = 146,
                encrypted = false, explicitIv = false, discontinuityBefore = false),
        )
        assertEquals(
            "Segmento HLS 5/146 com conteúdo não reconhecido " +
                "(AES-128 com IV declarado, após discontinuity)",
            hlsSegmentFailureMessage(unknown, index = 4, total = 146,
                encrypted = true, explicitIv = true, discontinuityBefore = true),
        )
    }

    @Test fun lowercaseKeyTagAndMidPlaylistSequenceAreHandled() {
        val playlist = DownloadHls.parse(
            "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE: 10\n#EXTINF:4,\na.ts\n" +
                "#ext-x-key:method=aes-128,uri=\"key.bin\"\n#EXTINF:4,\nb.ts\n" +
                "#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:4,\nc.ts\n#EXT-X-ENDLIST", base,
        )
        assertEquals(listOf(10L, 11L, 12L), playlist.segments.map { it.sequence })
        assertEquals(null, playlist.segments[0].key)
        assertEquals("https://cdn.example/show/key.bin", playlist.segments[1].key)
        assertEquals(playlist.segments[1].key, playlist.segments[2].key)
    }

    @Test fun keyRedeclarationBumpsEpochEvenWithSameUri() {
        val playlist = DownloadHls.parse(
            "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:4,\na.ts\n" +
                "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:4,\nb.ts\n" +
                "#EXT-X-KEY:METHOD=NONE\n#EXTINF:4,\nc.ts\n#EXT-X-ENDLIST", base,
        )
        assertEquals(3, playlist.segments.map { it.keyEpoch }.distinct().size)
        assertEquals(null, playlist.segments[2].key)
        assertEquals(null, playlist.segments[2].iv)
    }
}
