package com.reivex.browser.downloads

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class BrowserHlsPeakBandwidthTest {
    private val page = "https://site.example.test/watch"
    private val master = "https://media.example.test/master.m3u8?token=example"
    private val variant = "https://media.example.test/video.m3u8?token=x%2FY&part=1"
    private val alternate = "https://media.example.test/video.m3u8?part=1&token=x%2fY"
    private val source = BrowserMediaOption(master, page, "frame", "Qualidade não informada", "hls", "source")

    private fun receipt(attributes: String, url: String = variant, observedAt: Long = 100L) =
        BrowserHlsPeakBandwidth.fromNativeMaster("#EXT-X-STREAM-INF:$attributes", page, url, master, observedAt)

    private fun option(url: String = variant, evidence: BrowserHlsPeakBandwidth? = null, receivedAt: Long = 100L) =
        source.copy(url = url, origin = "master", masterUrl = master, hlsPeakBandwidth = evidence, receivedAt = receivedAt)

    @Test fun existingNativeDiscoveryPreservesExactVariantsAndDistinguishesPeakFromAverage() {
        val playlist = """
            #EXTM3U
            #EXT-X-STREAM-INF:CODECS="avc1.640028,mp4a.40.2",BANDWIDTH=4000000,AVERAGE-BANDWIDTH=2000000,RESOLUTION=1920x1080
            $variant
            #EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=2000000,RESOLUTION=1280x720
            $alternate
        """.trimIndent()
        val rows = BrowserHlsDiscovery.variants(playlist, master, source)
        assertEquals(listOf(variant, alternate), rows.map { it.url })
        assertEquals(listOf(4_000_000L, null), rows.map { it.hlsPeakBandwidth?.bitsPerSecond })
        assertEquals(mapOf(variant to 4_000_000L), BrowserMediaPackagePolicy.capturedHlsPeaks(
            page, rows, rows.maxOf { it.receivedAt },
        ))
    }

    @Test fun malformedOrAmbiguousDeclarationsNeverBecomeTypedNumbers() {
        listOf(
            "BANDWIDTH=0", "BANDWIDTH=-1", "BANDWIDTH=+100", "BANDWIDTH=10.5", "BANDWIDTH=1e4",
            "BANDWIDTH= 100", "BANDWIDTH=４２", "BANDWIDTH=99999999999999999999999", "BANDWIDTH=100000000001",
            "BANDWIDTH=\"100\"", "BANDWIDTH=100,BANDWIDTH=200", "BANDWIDTH=100,BANDWIDTH=100",
            "NAME=\"fake,BANDWIDTH=200\"", "NAME=\"unclosed,BANDWIDTH=200",
            "UNFINISHED,BANDWIDTH=200", "BANDWIDTH=200,", "AVERAGE-BANDWIDTH=2500",
            "NAME=\"${"a".repeat(4096)}\",BANDWIDTH=200",
        ).forEach { assertNull(receipt(it).bitsPerSecond) }
        assertEquals(100_000_000_000L, receipt("BANDWIDTH=100000000000").bitsPerSecond)
    }

    @Test fun duplicateVariantWithConflictingRatesIsStillOneDownloadChoiceWithoutARate() {
        val playlist = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080
            $variant
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720
            $variant
        """.trimIndent()
        val row = BrowserHlsDiscovery.variants(playlist, master, source).single()
        assertEquals(variant, row.url)
        assertEquals("1080p", row.quality)
        assertNotNull(row.hlsPeakBandwidth)
        assertNull(row.hlsPeakBandwidth?.bitsPerSecond)
    }

    @Test fun evidenceOnlyFollowsItsExactPageVariantAndMasterAndExpiresIndependently() {
        val original = option(evidence = receipt("BANDWIDTH=3000"))
        val shelf = BrowserMediaShelf()
        shelf.record(original)
        shelf.record(option(receivedAt = 50_000L)) // Page replay of this same variant.
        assertEquals(mapOf(variant to 3000L), BrowserMediaPackagePolicy.capturedHlsPeaks(page, shelf.available(50_001L), 50_001L))
        assertTrue(shelf.available(60_101L).isNotEmpty())
        assertTrue(BrowserMediaPackagePolicy.capturedHlsPeaks(page, shelf.available(60_101L), 60_101L).isEmpty())
        assertTrue(BrowserMediaPackagePolicy.capturedHlsPeaks(page, listOf(original), 99L).isEmpty())
        listOf(original.copy(url = alternate), original.copy(page = "$page?other=1"),
            original.copy(masterUrl = "$master&other=1"), original.copy(format = "video"),
        ).forEach { assertTrue(BrowserMediaPackagePolicy.capturedHlsPeaks(it.page, listOf(it), 101L).isEmpty()) }
    }

    @Test fun nativeUnknownSupersedesOlderEvidenceAndConflictingCurrentReceiptsAreUnknown() {
        val original = option(evidence = receipt("BANDWIDTH=3000"))
        val newerUnknown = option(evidence = receipt("AVERAGE-BANDWIDTH=5000", observedAt = 200L), receivedAt = 200L)
        val shelf = BrowserMediaShelf().apply { record(original); record(newerUnknown) }
        assertTrue(BrowserMediaPackagePolicy.capturedHlsPeaks(page, shelf.available(201L), 201L).isEmpty())
        val conflicting = option(evidence = receipt("BANDWIDTH=4000"))
        val independent = option(url = alternate, evidence = receipt("BANDWIDTH=5000", alternate))
        assertEquals(mapOf(alternate to 5000L), BrowserMediaPackagePolicy.capturedHlsPeaks(
            page, listOf(original, conflicting, independent), 101L,
        ))
    }

    private fun filter(minimum: String = "", maximum: String = "") = BrowserPackageAdvancedFilters.parse(
        "", "", false, "", "", BrowserPackageAdvancedFilters.SizeUnit.MB,
        hlsPeakMin = minimum, hlsPeakMax = maximum,
    )

    @Test fun rangeUsesExactDecimalKilobitsAndExcludesUnknownAndOtherFormats() {
        val bounds = filter("1,001", "2.004")
        assertNull(bounds.error)
        assertTrue(bounds.active)
        assertEquals(1001L, bounds.minimumHlsPeak)
        assertEquals(2004L, bounds.maximumHlsPeak)
        val row = BrowserMediaPackagePolicy.Candidate(variant, page, "hls", hlsPeakBitsPerSecond = 1001L)
        assertTrue(bounds.accepts(row, null))
        assertTrue(bounds.accepts(row.copy(hlsPeakBitsPerSecond = 2004L), null))
        assertFalse(bounds.accepts(row.copy(hlsPeakBitsPerSecond = 1000L), null))
        assertFalse(bounds.accepts(row.copy(hlsPeakBitsPerSecond = 2005L), null))
        assertFalse(bounds.accepts(row.copy(hlsPeakBitsPerSecond = null, knownBytes = 1200L, durationSeconds = 1.0), null))
        assertFalse(bounds.accepts(row.copy(format = "dash"), null))
        assertFalse(bounds.accepts(row.copy(format = "video"), null))
        listOf("1,0001", "-1", "1e8", "100000000.001", "50 kb/s").forEach { assertNotNull(filter(it).error) }
        assertNotNull(filter("2", "1").error)
    }

    @Test fun sortsKnownRatesInEitherDirectionWithStableTiesAndUnknownLast() {
        fun row(key: String, rate: Long?) = BrowserMediaPackagePolicy.Candidate(
            "$variant&key=$key", page, "hls", hlsPeakBitsPerSecond = rate,
        )
        val unknown = row("unknown", null)
        val invalid = row("invalid", 0L)
        val low = row("low", 1200L)
        val high = row("high", 3000L)
        val tie = row("tie", 1200L)
        val input = listOf(unknown, low, high, invalid, tie)
        fun sorted(order: BrowserPackageAdvancedFilters.Order) = BrowserPackageAdvancedFilters.visible(input, filter(), order) {
            error("HLS peak ordering must not resolve a filename")
        }
        assertEquals(listOf(low, tie, high, unknown, invalid), sorted(BrowserPackageAdvancedFilters.Order.HLS_PEAK_LOW))
        assertEquals(listOf(high, low, tie, unknown, invalid), sorted(BrowserPackageAdvancedFilters.Order.HLS_PEAK_HIGH))
        assertEquals(input, sorted(BrowserPackageAdvancedFilters.Order.DETECTED))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class BrowserHlsPeakBandwidthMessageTest {
    @Test fun pageMessageCannotCreateNativePeakEvidence() {
        val page = "https://site.example.test/watch"
        val raw = JSONObject().put("url", "https://media.example.test/video.m3u8").put("page", page).put("frame", "frame")
            .put("quality", "720p").put("format", "hls").put("origin", "master")
            .put("masterUrl", "https://media.example.test/master.m3u8")
            .put("peakBandwidth", 1_500_000L).put("hlsPeakBandwidth", 1_500_000L)
            .put("estimatedBytes", 50_000_000L)
        val option = checkNotNull(BrowserMediaOption.parse(raw))
        assertNull(option.hlsPeakBandwidth)
        assertTrue(BrowserMediaPackagePolicy.capturedHlsPeaks(page, listOf(option), option.receivedAt).isEmpty())
    }
}
