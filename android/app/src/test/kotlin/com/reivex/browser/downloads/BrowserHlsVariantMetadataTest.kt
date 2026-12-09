package com.reivex.browser.downloads

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class BrowserHlsVariantMetadataTest {
    private val page = "https://site.example.test/watch"
    private val master = "https://media.example.test/master.m3u8?token=proof"
    private val variant = "https://media.example.test/720.m3u8?token=x%2FY&part=1"
    private val alternate = "https://media.example.test/720.m3u8?part=1&token=x%2fY"
    private val source = BrowserMediaOption(master, page, "frame", "720p", "hls", "source")

    private fun parsed(attributes: String) =
        BrowserHlsPresentationAttributes.parseVariantLine("#EXT-X-STREAM-INF:$attributes")

    private fun variant(attributes: String, url: String = variant, now: Long = 100L,
        frame: String = source.frame, masterUrl: String = master): BrowserMediaOption =
        source.copy(url = url, frame = frame, origin = "master", masterUrl = masterUrl, receivedAt = now,
            hlsVariantMetadata = BrowserHlsVariantMetadata.fromNativeMaster(
                parsed(attributes), page, frame, url, masterUrl, now,
            ))

    @Test fun nativeMasterDiscoveryKeepsExactSignedVariantsAndIndependentHints() {
        val text = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1280x720,FRAME-RATE=59.940,CODECS="avc1.640028,mp4a.40.2"
            $variant
            #EXT-X-STREAM-INF:RESOLUTION=1280x720,BANDWIDTH=2000000,CODECS="av01.0.08M.08,ec-3,mp4a.40.2"
            $alternate
        """.trimIndent()
        val rows = BrowserHlsDiscovery.variants(text, master, source)
        assertEquals(listOf(variant, alternate), rows.map { it.url })
        val hints = BrowserHlsVariantMetadata.captured(page, rows, rows.maxOf { it.receivedAt })
        assertEquals(59_940, hints[variant]?.maximumFrameRateMilliFps)
        assertEquals(listOf("avc1.640028", "mp4a.40.2"), hints[variant]?.codecIds)
        assertNull(hints[alternate]?.maximumFrameRateMilliFps)
        assertEquals(listOf("av01.0.08M.08", "ec-3", "mp4a.40.2"), hints[alternate]?.codecIds)
        assertEquals(listOf(1_000_000L, 2_000_000L), rows.map { it.hlsPeakBandwidth?.bitsPerSecond })
    }

    @Test fun rateIsExactDecimalNotEstimateAndInvalidRateDoesNotDiscardValidCodecs() {
        val valid = mapOf("23.976" to 23_976, "30" to 30_000, "60.5" to 60_500, "0.001" to 1, "1000.000" to 1_000_000)
        for ((raw, expected) in valid)
            assertEquals(expected, BrowserHlsPresentationAttributes.maximumFrameRateMilliFps(parsed("FRAME-RATE=$raw")))
        for (invalid in listOf("0", "0.000", "+30", "-30", ".5", "30.", "2.0000", "1e3", "\"30\"", "３０", "1000.001")) {
            val attrs = parsed("FRAME-RATE=$invalid,CODECS=\"avc1\"")
            assertNull(invalid, BrowserHlsPresentationAttributes.maximumFrameRateMilliFps(attrs))
            assertEquals(listOf("avc1"), BrowserHlsPresentationAttributes.codecIds(attrs))
        }
    }

    @Test fun codecsRequiresAnUnencodedBoundedListAndKeepsUnknownSafeIdentifiers() {
        assertEquals(listOf("ec-3", "invented1.3", "opus", "vp09.00.10.08"),
            BrowserHlsPresentationAttributes.codecIds(parsed("CODECS=\"opus, vp09.00.10.08,ec-3,opus,invented1.3\"")))
        for (invalid in listOf("mp4a.40.2", "\"\"", "\"avc1.\"", "\"avc1,,mp4a\"", "\"avc1, \"",
            "\"<img>\"", "\"avc1.%3C\"", "\"v/../file\"", "\"a\\b\"", "\"x\u202E\"", "\"a\tstring\"", "\"雪\"", "\"astral.😀\"",
            "\"a${"x".repeat(64)}\"", "\"${(0..16).joinToString(",") { "id$it" }}\"")) {
            val attrs = parsed("CODECS=$invalid,FRAME-RATE=24")
            assertTrue(invalid, BrowserHlsPresentationAttributes.codecIds(attrs).isEmpty())
            assertEquals(24_000, BrowserHlsPresentationAttributes.maximumFrameRateMilliFps(attrs))
        }
    }

    @Test fun malformedMasterCannotSmuggleDeclarationsThroughOtherAttributes() {
        for (raw in listOf("FRAME-RATE=24,FRAME-RATE=30", "CODECS=\"avc1\",CODECS=\"avc1\"",
            "NOTE=\"${"a".repeat(4096)}\",FRAME-RATE=30", "NOTE=\"unclosed,CODECS=\"avc1\"",
            "FRAME-RATE=25,", "BANDWIDTH=10,RESOLUTION=1x1,BADATTR",
            (0..64).joinToString(",") { "EXT$it=1" })) assertNull(parsed(raw))
        val safeQuotedName = parsed("NAME=\"a,FRAME-RATE=25,CODECS=avc1\",BANDWIDTH=20")
        assertNull(BrowserHlsPresentationAttributes.maximumFrameRateMilliFps(safeQuotedName))
        assertTrue(BrowserHlsPresentationAttributes.codecIds(safeQuotedName).isEmpty())
    }

    @Test fun evidenceDoesNotFollowOtherPageFrameMasterAliasOrFormatAndIgnoresFutureReceipt() {
        val original = variant("FRAME-RATE=25,CODECS=\"avc1\"")
        assertNotNull(BrowserHlsVariantMetadata.captured(page, listOf(original), 100).get(variant))
        listOf(original.copy(url = alternate), original.copy(page = "$page?other=1"),
            original.copy(masterUrl = "$master&other=1"), original.copy(frame = "other"),
            original.copy(format = "dash")).forEach {
            assertTrue(BrowserHlsVariantMetadata.captured(it.page, listOf(it), 101).isEmpty())
        }
        assertTrue(BrowserHlsVariantMetadata.captured(page, listOf(original), 99).isEmpty())
    }

    @Test fun repeatDomHintsNeverRefreshReceiptAndOptionalMissingDataWinsInNewNativeReceipt() {
        val original = variant("FRAME-RATE=30,CODECS=\"hvc1\"")
        val shelf = BrowserMediaShelf().apply {
            record(original)
            record(original.copy(origin = "quality-link", hlsVariantMetadata = null, receivedAt = 50_000L))
        }
        assertEquals(30_000, BrowserHlsVariantMetadata.captured(page, shelf.available(50_000), 50_000)[variant]
            ?.maximumFrameRateMilliFps)
        assertFalse(shelf.available(60_101).isEmpty())
        assertTrue(BrowserHlsVariantMetadata.captured(page, shelf.available(60_101), 60_101).isEmpty())
        val replacement = variant("BANDWIDTH=20000", now = 50_002)
        shelf.record(replacement)
        assertTrue(BrowserHlsVariantMetadata.captured(page, shelf.available(50_003), 50_003).isEmpty())
    }

    @Test fun newFrameOrSignedAliasInTheShelfCannotAcquireOrProlongTheOriginalReceipt() {
        val original = variant("FRAME-RATE=59.940,CODECS=\"hvc1\"")
        val shelf = BrowserMediaShelf().apply {
            record(original)
            // A different frame's refreshed DOM reports are otherwise valid media options.
            record(original.copy(frame = "other", origin = "quality-link", hlsVariantMetadata = null, receivedAt = 59_999L))
            record(original.copy(url = alternate, origin = "quality-link", hlsVariantMetadata = null, receivedAt = 60_000L))
        }
        assertEquals(setOf(variant), BrowserHlsVariantMetadata.captured(page, shelf.available(60_000), 60_000).keys)
        assertTrue(shelf.available(60_101).size >= 2)
        assertTrue(BrowserHlsVariantMetadata.captured(page, shelf.available(60_101), 60_101).isEmpty())
    }

    @Test fun exactUrlConflictsAreFieldSpecificAndMissingDeclarationsCannotBeInvented() {
        val one = variant("FRAME-RATE=30,CODECS=\"avc1,mp4a.40.2\"")
        val another = variant("FRAME-RATE=60,CODECS=\"mp4a.40.2,avc1\"", frame = "other")
        val distinct = variant("FRAME-RATE=29.970", url = alternate)
        val consensus = BrowserHlsVariantMetadata.captured(page, listOf(one, another, distinct), 101)
        assertNull(consensus[variant]?.maximumFrameRateMilliFps)
        assertEquals(listOf("avc1", "mp4a.40.2"), consensus[variant]?.codecIds)
        assertEquals(29_970, consensus[alternate]?.maximumFrameRateMilliFps)
        val duplicate = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1280x720,FRAME-RATE=30,CODECS="avc1"
            $variant
            #EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1280x720,FRAME-RATE=30
            $variant
        """.trimIndent()
        val row = BrowserHlsDiscovery.variants(duplicate, master, source).single()
        assertEquals(1_000_000L, row.hlsPeakBandwidth?.bitsPerSecond)
        val resolved = BrowserHlsVariantMetadata.captured(page, listOf(row), row.receivedAt).getValue(variant)
        assertEquals(30_000, resolved.maximumFrameRateMilliFps)
        assertTrue(resolved.codecIds.isEmpty())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], manifest = Config.NONE)
class BrowserHlsVariantMetadataMessageTest {
    @Test fun pageMessageCannotCreateNativeTechnicalHints() {
        val page = "https://site.example.test/watch"
        val raw = JSONObject().put("url", "https://site.example.test/720.m3u8").put("page", page).put("frame", "frame")
            .put("quality", "720p 2160p 60fps").put("format", "hls").put("origin", "master")
            .put("masterUrl", "https://site.example.test/master.m3u8").put("maximumFrameRateMilliFps", 60_000)
            .put("codecIds", "avc1.640028").put("hlsVariantMetadata", JSONObject().put("FRAME-RATE", 60))
        val option = checkNotNull(BrowserMediaOption.parse(raw))
        assertNull(option.hlsVariantMetadata)
        assertTrue(BrowserHlsVariantMetadata.captured(page, listOf(option), option.receivedAt).isEmpty())
    }
}
