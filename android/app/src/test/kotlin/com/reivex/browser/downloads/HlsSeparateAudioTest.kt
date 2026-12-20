package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Item 6: a selector variant with separate audio must keep its master so
 * the engine muxes video+audio at the chosen quality, never a silent file. */
class HlsSeparateAudioTest {
    private val page = "https://page.example/episode"
    private val masterUrl = "https://cdn.example/show/master.m3u8?token=<redacted>"

    private fun option(url: String, quality: String) = BrowserMediaOption(
        url, page, "player", quality, "hls", "master",
        mimeHint = "application/vnd.apple.mpegurl", receivedAt = 100L,
    )

    @Test fun selectorKeepsMasterAndForcesChosenVariant() {
        val master = option(masterUrl, "Qualidade não informada").copy(origin = "source")
        val separate = option("https://cdn.example/show/720/video.m3u8", "720p")
            .copy(separateAudio = true, masterUrl = masterUrl)
        val muxed = option("https://cdn.example/show/360/video.m3u8", "360p")
            .copy(masterUrl = masterUrl)
        val choices = BrowserMediaResults.combine(emptyList(), listOf(master, separate, muxed))
        assertEquals(listOf("720p", "360p"), choices.map { it.quality })
        val chosen = choices.first { it.quality == "720p" }
        assertEquals(masterUrl, chosen.masterUrl)
        assertEquals(masterUrl, chosen.downloadUrl)
        assertEquals(separate.url, chosen.preferredVariantUrl)
        assertFalse(chosen.separateAudioUnresolved)
        // A muxed variant keeps the exact URL/quality the user picked.
        val direct = choices.first { it.quality == "360p" }
        assertEquals(muxed.url, direct.downloadUrl)
        assertNull(direct.preferredVariantUrl)
    }

    @Test fun confirmedPlayerCandidateKeepsMasterFromDiscovery() {
        val separate = option("https://cdn.example/show/720/video.m3u8", "720p")
            .copy(separateAudio = true, masterUrl = masterUrl)
        val confirmed = PlayerMediaCandidate(
            separate.url, page, "player", 1200.0, 1280, 720, 640.0, 360.0, "hls", 100L,
        )
        val choice = BrowserMediaResults.combine(listOf(confirmed), listOf(separate)).single()
        assertTrue(choice.separateAudio)
        assertEquals(masterUrl, choice.downloadUrl)
        assertEquals(separate.url, choice.preferredVariantUrl)
    }

    @Test fun separateAudioWithoutMasterIsUnresolvedNotSilent() {
        val orphan = option("https://cdn.example/show/720/video.m3u8", "720p")
            .copy(separateAudio = true)
        val choice = BrowserMediaResults.combine(emptyList(), listOf(orphan)).single()
        assertTrue(choice.separateAudioUnresolved)
        assertEquals(orphan.url, choice.downloadUrl)
        assertNull(choice.preferredVariantUrl)
    }

    @Test fun shelfMergeDoesNotDropMaster() {
        val shelf = BrowserMediaShelf()
        val bare = option("https://cdn.example/show/720/video.m3u8", "720p")
        shelf.record(bare)
        shelf.record(bare.copy(separateAudio = true, masterUrl = masterUrl, receivedAt = 101L))
        val kept = shelf.available(102L).single()
        assertTrue(kept.separateAudio)
        assertEquals(masterUrl, kept.masterUrl)
        assertEquals(masterUrl, kept.downloadUrl)
    }

    private val masterText = """
        #EXTM3U
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="Português",DEFAULT=YES,URI="audio/pt.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080,AUDIO="audio"
        1080/video.m3u8?token=<redacted>
        #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720,AUDIO="audio"
        720/video.m3u8?token=<redacted>
    """.trimIndent()

    @Test fun forcedVariantIsChosenWithItsSeparateAudioTrack() {
        val chosen = HlsAssemblyPlan.chooseVariant(
            masterText, masterUrl, "https://cdn.example/show/720/video.m3u8?token=<redacted>",
        )
        assertEquals(2_000_000L, chosen.bandwidth)
        assertEquals("audio", chosen.audioGroup)
        val tracks = HlsAssemblyPlan.externalTracks(masterText, masterUrl, chosen)
        assertEquals(listOf(StreamTrackType.AUDIO), tracks.map { it.type })
        assertEquals("https://cdn.example/show/audio/pt.m3u8", tracks.single().url)
        assertFalse(HlsAssemblyPlan.hasInBandAudio(masterText, chosen))
    }

    @Test fun rotatedSignedVariantMatchesUniquePath() {
        val chosen = HlsAssemblyPlan.chooseVariant(
            masterText, masterUrl, "https://cdn.example/show/720/video.m3u8?token=<redacted>",
        )
        assertEquals(2_000_000L, chosen.bandwidth)
    }

    @Test fun missingOrAmbiguousForcedVariantFailsInsteadOfSubstituting() {
        listOf(
            "https://cdn.example/show/480/video.m3u8",
            "https://other.example/show/720/video.m3u8",
        ).forEach { wanted ->
            try {
                HlsAssemblyPlan.chooseVariant(masterText, masterUrl, wanted)
                fail("Substituted another variant for $wanted")
            } catch (_: IllegalStateException) {
            }
        }
        val ambiguous = masterText + "\n#EXT-X-STREAM-INF:BANDWIDTH=1000000,AUDIO=\"audio\"\n" +
            "720/video.m3u8?token=<redacted>\n"
        try {
            HlsAssemblyPlan.chooseVariant(
                ambiguous, masterUrl, "https://cdn.example/show/720/video.m3u8?token=<redacted>",
            )
            fail("Ambiguous rotated variant accepted")
        } catch (_: IllegalStateException) {
        }
    }

    @Test fun noForcedVariantKeepsHighestBandwidthSelection() {
        assertEquals(5_000_000L, HlsAssemblyPlan.chooseVariant(masterText, masterUrl).bandwidth)
        assertEquals(
            5_000_000L,
            HlsAssemblyPlan.chooseVariant(masterText, masterUrl, null).bandwidth,
        )
    }

    @Test fun inBandAudioNeedsNoExternalTrack() {
        val text = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="Muxed",DEFAULT=YES
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,AUDIO="audio"
            720/video.m3u8
        """.trimIndent()
        val chosen = HlsAssemblyPlan.chooseVariant(text, masterUrl, "https://cdn.example/show/720/video.m3u8")
        assertTrue(HlsAssemblyPlan.externalTracks(text, masterUrl, chosen).isEmpty())
        assertTrue(HlsAssemblyPlan.hasInBandAudio(text, chosen))
    }
}
