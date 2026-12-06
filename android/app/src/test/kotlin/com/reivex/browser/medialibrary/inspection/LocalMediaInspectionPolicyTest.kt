package com.reivex.browser.medialibrary.inspection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMediaInspectionPolicyTest {
    private val policy = LocalMediaInspectionPolicy

    @Test
    fun videoTrackKeepsOnlyKnownVideoFields() {
        val track = policy.track(
            index = 2,
            rawMime = "video/avc",
            width = 1920,
            height = 1080,
            durationUs = 9_500_000L,
            channels = 2,
            sampleRateHz = 48_000,
            bitrateBps = 3_500_000,
        )!!
        assertEquals(2, track.index)
        assertEquals("video/avc", track.mime)
        assertEquals(1920, track.width)
        assertEquals(1080, track.height)
        assertEquals(9_500L, track.durationMs)
        assertNull(track.channels)
        assertNull(track.sampleRateHz)
        assertEquals(3_500_000, track.bitrateBps)
    }

    @Test
    fun audioTrackOmitsVideoDimensionsAndUnknownOrInvalidValues() {
        val track = policy.track(
            index = 0,
            rawMime = "audio/mp4a-latm",
            width = 1920,
            height = 1080,
            durationUs = null,
            channels = 2,
            sampleRateHz = 44_100,
            bitrateBps = -1,
        )!!
        assertNull(track.width)
        assertNull(track.height)
        assertNull(track.durationMs)
        assertEquals(2, track.channels)
        assertEquals(44_100, track.sampleRateHz)
        assertNull(track.bitrateBps)
    }

    @Test
    fun partialResolutionAndNonMediaTracksAreNotReportedAsFacts() {
        val partial = policy.track(0, "video/hevc", width = 1280, height = null,
            durationUs = 0L, channels = null, sampleRateHz = null, bitrateBps = null)!!
        assertNull(partial.width)
        assertNull(partial.height)
        assertNull(partial.durationMs)
        assertNull(policy.track(1, "text/vtt", null, null, null, null, null, null))
        assertNull(policy.track(1, "bad mime", null, null, null, null, null, null))
    }

    @Test
    fun mimeAndTrackCountsAreBounded() {
        assertNull(policy.mime("x".repeat(policy.MAX_MIME_LENGTH + 1)))
        assertNull(policy.mime("video/mp4\n"))
        val tracks = (0 until policy.MAX_TRACKS + 4).map { index ->
            policy.track(index, "audio/opus", null, null, null, 2, 48_000, null)!!
        }
        assertEquals(policy.MAX_TRACKS, policy.boundedTracks(tracks).size)
        assertEquals((0 until policy.MAX_TRACKS).toList(), policy.boundedTracks(tracks).map { it.index })
    }

    @Test
    fun outOfRangeExtractorValuesStayUnknown() {
        val track = policy.track(
            index = 0,
            rawMime = "audio/opus",
            width = null,
            height = null,
            durationUs = (LocalMediaInspectionPolicy.MAX_DURATION_MS + 1) * 1_000,
            channels = LocalMediaInspectionPolicy.MAX_CHANNELS + 1,
            sampleRateHz = LocalMediaInspectionPolicy.MAX_SAMPLE_RATE_HZ + 1,
            bitrateBps = LocalMediaInspectionPolicy.MAX_BITRATE_BPS + 1,
        )!!
        assertNull(track.durationMs)
        assertNull(track.channels)
        assertNull(track.sampleRateHz)
        assertNull(track.bitrateBps)
    }

    @Test
    fun onlyPlainContentDocumentUrisFromLocalSafProvidersAreEligible() {
        assertTrue(policy.isLocalDocumentUri(
            scheme = "content", authority = "com.android.externalstorage.documents",
            hasQuery = false, hasFragment = false, isDocumentUri = true,
        ))
        assertFalse(policy.isLocalDocumentUri(
            scheme = "https", authority = "com.android.externalstorage.documents",
            hasQuery = false, hasFragment = false, isDocumentUri = true,
        ))
        assertFalse(policy.isLocalDocumentUri(
            scheme = "content", authority = "cloud.drive.documents",
            hasQuery = false, hasFragment = false, isDocumentUri = true,
        ))
        assertFalse(policy.isLocalDocumentUri(
            scheme = "content", authority = "com.android.externalstorage.documents",
            hasQuery = true, hasFragment = false, isDocumentUri = true,
        ))
        assertFalse(policy.isLocalDocumentUri(
            scheme = "content", authority = "com.android.externalstorage.documents",
            hasQuery = false, hasFragment = false, isDocumentUri = false,
        ))
    }

    @Test
    fun reportedDurationUsesActualRetrieverValueOrKnownTrackMaximumOnly() {
        val first = policy.track(0, "audio/aac", null, null, 1_000_000L, 2, 44_100, null)!!
        val second = policy.track(1, "video/avc", 640, 480, 2_500_000L, null, null, null)!!
        assertEquals(3_000L, policy.durationMs(3_000L, listOf(first, second)))
        assertEquals(2_500L, policy.durationMs(null, listOf(first, second)))
        assertNull(policy.durationMs(null, emptyList()))
        assertNull(policy.durationMs(-1L, emptyList()))
    }
    @Test
    fun trackKeepsOnlyReportedLanguageAndFractionalVideoRate() {
        val video = policy.track(0, "video/hevc", 1920, 1080, null, null, null, null,
            language = "pt-BR", frameRate = 23.976, colorTransfer = 6)!!
        assertEquals("pt-BR", video.language)
        assertEquals(23.976, video.frameRate!!, 0.00001)
        assertEquals(LocalMediaInspectionPolicy.ColorTransfer.PQ, video.colorTransfer)
        val audio = policy.track(1, "audio/opus", null, null, null, 2, 48_000, null,
            language = "jpn", frameRate = 30.0, colorTransfer = 7)!!
        assertEquals("jpn", audio.language)
        assertNull(audio.frameRate)
        assertNull(audio.colorTransfer)
    }

    @Test
    fun missingAndInvalidTechnicalValuesAreNeverInferred() {
        for (rate in listOf(null, 0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, policy.MAX_FRAME_RATE + 1.0)) {
            val track = policy.track(0, "video/hevc", 3840, 2160, null, null, null, null,
                frameRate = rate)!!
            assertNull(track.frameRate)
            // HEVC and 4K alone do not prove HDR, bit depth or a transfer function.
            assertNull(track.colorTransfer)
            assertNull(track.language)
        }
        for (tag in listOf(null, "", "und", "UND", "pt BR", "pt-BR\n", "\u202Ept", "x".repeat(64))) {
            assertNull(policy.language(tag))
        }
        assertEquals("zh-Hant-TW", policy.language("zh-Hant-TW"))
    }

    @Test
    fun codecsAndTransferFunctionsUseActualKnownIdentifiersOnly() {
        assertEquals("H.264 / AVC", policy.codecLabel("video/avc"))
        assertEquals("H.265 / HEVC", policy.codecLabel("VIDEO/HEVC"))
        assertEquals("MPEG Audio", policy.codecLabel("audio/mpeg"))
        assertNull(policy.codecLabel("video/unknown-vendor-codec"))
        assertEquals(LocalMediaInspectionPolicy.ColorTransfer.HLG, policy.colorTransfer(7))
        assertEquals(LocalMediaInspectionPolicy.ColorTransfer.SDR, policy.colorTransfer(3))
        assertEquals(LocalMediaInspectionPolicy.ColorTransfer.LINEAR, policy.colorTransfer(1))
        assertNull(policy.colorTransfer(0))
        assertNull(policy.colorTransfer(999))
    }

}
