package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserMediaOptionTest {
    private fun source(url: String, quality: String, format: String = "video") =
        BrowserMediaOption(url,"https://player.example/episode","frame-1",quality,format,"source",receivedAt=100L)

    @Test fun displayedSourceAndTimeFollowOneRecentObservationWithoutChangingResponseLifetime() {
        val response = source("https://cdn.example/720.mp4", "720p").copy(
            origin = "response-media", mimeHint = "video/mp4", receivedAt = 100L,
        )
        val hint = response.copy(origin = "visible-video", receivedAt = 400L)
        val shelf = BrowserMediaShelf()
        shelf.record(response)
        shelf.record(hint)
        val retained = shelf.available(400L).single()
        assertEquals(100L, retained.receivedAt)
        assertTrue(retained.fromObservedResponse)
        val choice = BrowserMediaResults.combine(emptyList(), listOf(retained)).single()
        assertTrue(choice.confirmedResponse)
        assertEquals(BrowserCaptureSourceEvidence.Source.PAGE_OR_PLAYER_HINT, choice.captureEvidence?.source)
        assertEquals(400L, choice.captureEvidence?.receivedAt)
        assertTrue(shelf.available(600_101L).isEmpty())
    }

    @Test fun aSameUrlObservationFromAnotherPageDoesNotDonateItsSourceOrTime() {
        val a = source("https://cdn.example/720.mp4", "720p").copy(
            origin = "response-media", mimeHint = "video/mp4", receivedAt = 950L,
        )
        val b = a.copy(page = "https://player.example/next", origin = "source", receivedAt = 800L)
        val choice = BrowserMediaResults.combine(emptyList(), listOf(a, b)).single()
        assertEquals(b.page, choice.page)
        assertEquals(BrowserCaptureSourceEvidence.Source.PAGE_OR_PLAYER_HINT, choice.captureEvidence?.source)
        assertEquals(800L, choice.captureEvidence?.receivedAt)
        val shelf = BrowserMediaShelf()
        shelf.record(a.copy(receivedAt = 100L))
        shelf.record(b)
        assertEquals(a.page, shelf.available(900L).single().page)
        assertEquals(100L, shelf.available(900L).single().presentationEvidence().receivedAt)
    }

    @Test fun expandedPlaylistVariantDoesNotInheritMasterObservationTime() {
        val master = source("https://cdn.example/master.m3u8", "", "hls").copy(
            reportedMime = "application/vnd.apple.mpegurl",
            captureEvidence = BrowserCaptureSourceEvidence.fromCapture("attachment", 300L),
        )
        val variant = BrowserHlsDiscovery.variants(
            "#EXTM3U\n#EXT-X-STREAM-INF:RESOLUTION=1280x720\nvariant.m3u8",
            master.url, master,
        ).single()
        assertEquals(BrowserCaptureSourceEvidence.Source.PLAYLIST_VARIANT, variant.presentationEvidence().source)
        assertNull(variant.presentationEvidence().receivedAt)
        assertNull(variant.reportedMime)
    }

    @Test fun verifiedInlineDocumentsKeepTheirResponseEvidenceAndExactUrl() {
        val file=source("https://cdn.example/export?id=42&sig=a%2Bb", "", "file")
            .copy(origin="response-file", mimeHint="application/pdf", estimatedBytes=128_000L)
        assertTrue(BrowserMediaOption.eligible(file))
        assertTrue(BrowserMediaOption.eligible(file.copy(mimeHint="application/zip")))
        assertFalse(BrowserMediaOption.eligible(file.copy(mimeHint="application/octet-stream")))
        assertFalse(BrowserMediaOption.eligible(file.copy(format="video")))
        val shelf=BrowserMediaShelf()
        shelf.record(file)
        val found=BrowserMediaResults.combine(emptyList(),shelf.available(120_000L)).single()
        assertTrue(found.confirmedResponse)
        assertEquals(file.url,found.url)
    }

    @Test fun declaredExtensionlessDocumentLinksRemainUnverifiedAndNarrowlyEligible() {
        for (mime in listOf("application/pdf", "application/epub+zip")) {
            val link = source("https://player.example/get?id=doc", "", "file").copy(
                origin = "download-link", mimeHint = mime,
            )
            assertTrue(BrowserMediaOption.eligible(link))
            assertFalse(link.fromObservedResponse)
        }
        val generic = source("https://player.example/get?id=doc", "", "file").copy(
            origin = "response-file", mimeHint = "application/octet-stream",
        )
        assertFalse("generic response MIME does not satisfy the response-file allowlist", BrowserMediaOption.eligible(generic))
    }

    @Test fun observedEpubMimePassesTheExistingResponseFilePipeline() {
        val epub = source("https://cdn.example/export?id=epub", "", "file").copy(
            origin = "response-file", mimeHint = "application/epub+zip", estimatedBytes = 42_000L,
        )
        assertTrue(BrowserMediaOption.eligible(epub))
        assertTrue(epub.fromObservedResponse)
        assertFalse(BrowserMediaOption.eligible(epub.copy(mimeHint = "application/octet-stream")))
        assertFalse(BrowserMediaOption.eligible(epub.copy(format = "video")))
        assertFalse(BrowserMediaOption.eligible(epub.copy(url = "https://user:secret@cdn.example/export?id=epub")))
    }

    @Test fun listsEveryIndependentQualityInsteadOfOnlyThePlayingRendition() {
        val low=source("https://cdn.example/episode-360p.mp4","360p")
        val high=source("https://cdn.example/episode-720p.mp4","720p")
        val playing=PlayerMediaCandidate(
            url=low.url,page=low.page,frame="frame-1",duration=1450.0,
            width=640,height=360,renderedWidth=640.0,renderedHeight=360.0,
            source="video",receivedAt=100L,
        )
        val results=BrowserMediaResults.combine(listOf(playing),listOf(low,high))
        assertEquals(2,results.size)
        assertEquals(listOf("720p","360p"),results.map { it.quality })
        assertTrue(results.last().capture!=null)
        assertTrue(results.first().capture==null)
    }

    @Test fun prefersDirectMp4OverTsAndHlsAtTheSameResolution() {
        val mp4=source("https://cdn.example/720.mp4","720p")
        val ts=source("https://cdn.example/720.ts","720p")
        val hls=source("https://cdn.example/720.m3u8","720p","hls")
        val results=BrowserMediaResults.combine(emptyList(),listOf(hls,ts,mp4))
        assertEquals(listOf(mp4.url,ts.url,hls.url),results.map { it.url })
    }

    @Test fun excludesUnrelatedOrDangerousLinks() {
        assertFalse(BrowserMediaOption.eligible(source("https://ads.example/ads/clip-720p.mp4","720p")))
        assertFalse(BrowserMediaOption.eligible(source("javascript:alert(1)","720p")))
        assertFalse(BrowserMediaOption.eligible(source("https://cdn.example/page.html","1080p")))
        assertFalse(BrowserMediaOption.eligible(source("https://user:pass@cdn.example/episode.mp4","480p")))
        assertTrue(BrowserMediaOption.eligible(source("https://cdn.example/stream.m3u8","1080p","hls")))
        assertTrue(BrowserMediaOption.eligible(source("https://cdn.example/manifest.mpd","1080p","dash")))
        assertTrue(BrowserMediaOption.eligible(
            source("https://cdn.example/media?id=42","720p").copy(mimeHint="video/mp4"),
        ))
        assertTrue(BrowserMediaOption.eligible(
            source("https://cdn.example/variant?token=abc","720p","hls")
                .copy(origin="master",mimeHint="application/vnd.apple.mpegurl"),
        ))
    }

    @Test fun preservesWhetherAQualityRequiresUnsupportedSeparateAudio() {
        val only=source("https://cdn.example/1080.m3u8","1080p","hls").copy(
            origin="master",separateAudio=true,
        )
        val found=BrowserMediaResults.combine(emptyList(),listOf(only))
        assertEquals(1,found.size)
        assertTrue(found.first().separateAudio)
    }
    @Test fun aDirectLowerResolutionFileRanksAboveHigherResolutionManifest() {
        val direct=source("https://cdn.example/episode-480p.mp4","480p")
        val manifest=source("https://player.example/master.m3u8","1080p","hls")
        val list=BrowserMediaResults.combine(emptyList(),listOf(manifest,direct))
        assertEquals(listOf(direct.url,manifest.url),list.map{it.url})
    }

    @Test fun anUnverifiedPlayerPageNeverOutranksDirectMedia() {
        val direct=source("https://cdn.example/show/episode.mp4","720p")
        val fakePage=PlayerMediaCandidate("https://player.example/watch/episode-1",
            "https://player.example/watch/episode-1","f1",1200.0,
            1920,1080,640.0,360.0,"video",100L)
        val list=BrowserMediaResults.combine(listOf(fakePage),listOf(direct))
        assertEquals(direct.url,list.first().url)
    }

    @Test fun knownQualityWinsOverUnknownDuplicateInEitherOrder() {
        val known=source("https://cdn.example/episode.mp4","720p")
        val unknown=known.copy(quality="Qualidade não informada")
        for(options in listOf(listOf(known,unknown),listOf(unknown,known))) {
            val results=BrowserMediaResults.combine(emptyList(),options)
            assertEquals(1,results.size)
            assertEquals("720p",results.single().quality)
        }
    }
    @Test fun expandedMasterIsNotAnUnknownThirdResolution() {
        val master=source("https://cdn.example/master.m3u8","Qualidade não informada","hls")
        val high=source("https://cdn.example/1080.m3u8","1080p","hls")
            .copy(masterUrl=master.url,estimatedBytes=500_000_000L)
        val medium=source("https://cdn.example/720.m3u8","720p","hls")
            .copy(masterUrl=master.url)
        val results=BrowserMediaResults.combine(emptyList(),listOf(master,high,medium))
        assertEquals(listOf("1080p","720p"),results.map {it.quality})
        assertEquals(500_000_000L,results.first().estimatedBytes)
        // An unrelated standalone playlist must remain selectable.
        assertEquals(1,BrowserMediaResults.combine(emptyList(),listOf(master)).size)
    }
    @Test fun offersConfirmedExtensionlessFilesAndAudioWithoutInventingQuality() {
        val signed = source("https://cdn.example/get?token=a%2Bb", "", "file")
            .copy(origin="attachment", mimeHint="application/zip", disposition="attachment; filename=pack.zip")
        val audio = source("https://cdn.example/listen?track=42", "", "audio")
            .copy(origin="response-media", mimeHint="audio/mpeg")
        val userLink = source("https://player.example/get/9", "", "file").copy(origin="download-link")
        val options = BrowserMediaResults.combine(emptyList(), listOf(signed, audio, userLink))
        assertEquals(3, options.size)
        assertEquals("attachment; filename=pack.zip", options.single { it.url == signed.url }.disposition)
        assertEquals("audio/mpeg", options.single { it.url == audio.url }.mimeHint)
        assertEquals("Qualidade não informada", options.single { it.url == audio.url }.quality)
        assertFalse(BrowserMediaOption.eligible(signed.copy(disposition="inline")))
        assertFalse(BrowserMediaOption.eligible(audio.copy(mimeHint="image/png")))
    }

    @Test fun rangeClassifiedMediaRequiresAUsableMediaTypeAndRemainsResponseEvidence() {
        val ranged = source("https://cdn.example/get?id=42&sig=a%2Bb", "", "video")
            .copy(origin = "range-media", mimeHint = "video/mp4", estimatedBytes = 1_048_576L)
        assertTrue(BrowserMediaOption.eligible(ranged))
        assertTrue(ranged.fromObservedResponse)
        assertFalse(BrowserMediaOption.eligible(ranged.copy(mimeHint = "application/octet-stream")))
        assertFalse(BrowserMediaOption.eligible(ranged.copy(format = "file")))
    }
    @Test fun acceptsTypedPlayerAudioWithoutALiteralFileExtension() {
        val track = source("https://cdn.example/player/track?sig=a%2Bb", "", "audio")
            .copy(origin="source-audio", mimeHint="audio/mpeg")
        val result = BrowserMediaResults.combine(emptyList(), listOf(track)).single()
        assertEquals(track.url, result.url)
        assertEquals("audio", result.format)
        assertEquals("audio/mpeg", result.mimeHint)
        assertFalse(result.confirmedResponse)
        assertFalse(BrowserMediaOption.eligible(track.copy(mimeHint="")))
        assertFalse(BrowserMediaOption.eligible(track.copy(format="video")))
    }


    @Test fun observedFileStaysAvailableAfterSpeculativeSourcesExpire() {
        val file = source("https://cdn.example/get?sig=x", "", "file").copy(
            origin = "attachment", disposition = "attachment; filename=test.zip", mimeHint = "application/zip",
        )
        val guessed = source("https://cdn.example/test-720p.mp4", "720p")
        val shelf = BrowserMediaShelf()
        shelf.record(file)
        shelf.record(guessed)
        assertEquals(listOf(file.url), shelf.available(now = 120_000L).map { it.url })
        shelf.clear()
        assertTrue(shelf.available(now = 120_000L).isEmpty())
    }

    @Test fun incomingObservedFileReplacesAnOlderSpeculativeCandidateAtCapacity() {
        val disposable = source("https://cdn.example/test-720p.mp4", "720p")
        val first = source("https://cdn.example/first.mp3", "", "audio")
            .copy(origin = "response-media", mimeHint = "audio/mpeg")
        val next = first.copy(url = "https://cdn.example/next.mp3", receivedAt = 200L)
        val shelf = BrowserMediaShelf(capacity = 2)
        shelf.record(first)
        shelf.record(disposable)
        shelf.record(next)
        assertEquals(listOf(first.url, next.url), shelf.available(now = 300L).map { it.url })
        shelf.record(disposable.copy(receivedAt = 250L))
        assertEquals(listOf(first.url, next.url), shelf.available(now = 300L).map { it.url })
    }

    @Test fun weakLinkDoesNotOverrideObservedMimeOrRefreshItsLifetime() {
        val attachment = source("https://cdn.example/listen?sig=a%2Bb", "", "audio").copy(
            origin = "response-media", mimeHint = "audio/mpeg", estimatedBytes = 4256,
        )
        val laterLink = attachment.copy(format = "file", origin = "download-link", mimeHint = "",
            estimatedBytes = null, receivedAt = 500_000L)
        val shelf = BrowserMediaShelf()
        shelf.record(attachment)
        shelf.record(laterLink)
        val found = shelf.available(now = 530_000L).single()
        assertEquals("audio", found.format)
        assertEquals("audio/mpeg", found.mimeHint)
        assertEquals(4256L, found.estimatedBytes)
        assertTrue(shelf.available(now = 700_000L).isEmpty())
    }

    @Test fun twoMastersWithThreeQualitiesGroupIntoOneRowPerQuality() {
        fun variant(host: String, master: String, quality: String) =
            source("https://$host/$quality/index.m3u8", quality, "hls")
                .copy(origin = "master", masterUrl = master, mimeHint = "application/vnd.apple.mpegurl")
        val masterA = "https://cdn-a.example/master.m3u8"
        val masterB = "https://cdn-b.example/master.m3u8"
        val options = listOf("1080p", "720p", "480p").flatMap { quality ->
            listOf(variant("cdn-a.example", masterA, quality), variant("cdn-b.example", masterB, quality))
        }
        val results = BrowserMediaResults.combine(emptyList(), options)
        assertEquals(listOf("1080p", "720p", "480p"), results.map { it.quality })
        assertTrue(results.all { it.sourceCount == 2 && it.alternates.size == 1 })
        assertEquals(
            options.map { it.url }.toSet(),
            results.flatMap { listOf(it.url) + it.alternates.map { alternate -> alternate.url } }.toSet(),
        )
        assertTrue(results.all { it.masterUrl.isNotBlank() })
    }

    @Test fun confirmedPlayerSourceRepresentsItsQualityGroup() {
        val variant = source("https://cdn-b.example/1080/index.m3u8", "1080p", "hls")
            .copy(origin = "master", masterUrl = "https://cdn-b.example/master.m3u8",
                mimeHint = "application/vnd.apple.mpegurl")
        val playing = PlayerMediaCandidate(
            url = "https://cdn-a.example/1080/index.m3u8", page = variant.page, frame = "frame-1",
            duration = 1450.0, width = 1920, height = 1080,
            renderedWidth = 640.0, renderedHeight = 360.0, source = "hls", receivedAt = 100L,
        )
        val result = BrowserMediaResults.combine(listOf(playing), listOf(variant)).single()
        assertEquals(playing.url, result.url)
        assertEquals(listOf(variant.url), result.alternates.map { it.url })
    }

    @Test fun directVideoDuplicatesNeedTheSameStemAndUnknownQualityNeverGroups() {
        val first = source("https://cdn-a.example/ep01-720p.mp4", "720p")
        val mirror = source("https://cdn-b.example/ep01-720p.mp4?token=rotated", "720p")
        val nextEpisode = source("https://cdn-a.example/ep02-720p.mp4", "720p")
        val results = BrowserMediaResults.combine(emptyList(), listOf(first, mirror, nextEpisode))
        assertEquals(2, results.size)
        assertEquals(2, results.single { it.url == first.url || it.alternates.any { alt -> alt.url == first.url } }.sourceCount)
        assertEquals(1, results.single { it.url == nextEpisode.url }.sourceCount)

        val unknownA = source("https://cdn-a.example/stream.m3u8", "Qualidade não informada", "hls")
        val unknownB = source("https://cdn-b.example/stream.m3u8", "Qualidade não informada", "hls")
        assertEquals(2, BrowserMediaResults.combine(emptyList(), listOf(unknownA, unknownB)).size)

        val muxed = source("https://cdn-a.example/1080/index.m3u8", "1080p", "hls")
            .copy(origin = "master", masterUrl = "https://cdn-a.example/master.m3u8")
        val separate = muxed.copy(
            url = "https://cdn-b.example/1080/index.m3u8", separateAudio = true,
            masterUrl = "https://cdn-b.example/master.m3u8",
        )
        assertEquals(2, BrowserMediaResults.combine(emptyList(), listOf(muxed, separate)).size)
    }

    @Test fun packageMimeEvidenceIsNotInferredFromAnExtensionOrMimeHint() {
        val url = "https://media.example/video.mp4"
        val page = "https://example.org/watch"
        val found = BrowserMediaOption(url, page, "frame", "", "video", "visible-video", mimeHint = "video/mp4")
        assertNull(BrowserMediaResults.combine(emptyList(), listOf(found)).single().reportedMime)
        val observed = found.copy(origin = "response-media", reportedMime = "video/webm", mimeHint = "video/webm")
        assertEquals("video/webm",
            BrowserMediaResults.combine(emptyList(), listOf(observed, found)).single().reportedMime)
    }
}
