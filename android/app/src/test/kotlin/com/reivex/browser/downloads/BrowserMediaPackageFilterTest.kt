package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserMediaPackageFilterTest {
    private val media = listOf(
        candidate("capitulo-1.mp4", "video"),
        candidate("capitulo-2.m3u8", "hls"),
        candidate("narracao.mp3", "audio"),
        candidate("manual.pdf?secret=private-demo", "file"),
    )

    @Test fun filterIncludesAdaptiveVideoAndSearchDoesNotMatchQuerySecrets() {
        assertEquals(media.take(2), BrowserMediaPackagePolicy.visible(
            media, BrowserMediaPackagePolicy.Filter.VIDEO, " Capitulo ",
        ))
        assertEquals(emptyList<BrowserMediaPackagePolicy.Candidate>(), BrowserMediaPackagePolicy.visible(
            media, BrowserMediaPackagePolicy.Filter.ALL, "private-demo",
        ))
    }

    @Test fun packageFiltersKeepImagesAppsDocumentsAndArchivesSeparate() {
        val images = candidate("cover.jpg", "image")
        val app = candidate("release.apk", "app")
        val document = candidate("guide.pdf", "document")
        val archive = candidate("backup.zip", "archive")
        val all = listOf(images, app, document, archive)
        assertEquals(listOf(images), BrowserMediaPackagePolicy.visible(all,
            BrowserMediaPackagePolicy.Filter.IMAGE, ""))
        assertEquals(listOf(app), BrowserMediaPackagePolicy.visible(all,
            BrowserMediaPackagePolicy.Filter.APP, ""))
        assertEquals(listOf(document), BrowserMediaPackagePolicy.visible(all,
            BrowserMediaPackagePolicy.Filter.DOCUMENT, ""))
        assertEquals(listOf(archive), BrowserMediaPackagePolicy.visible(all,
            BrowserMediaPackagePolicy.Filter.ARCHIVE, ""))
    }

    @Test fun invertPreservesHiddenSelectionsAndDoesNotPullUnloadedLinks() {
        val selected = setOf(media[0].url, media[2].url)
        assertEquals(setOf(media[1].url, media[2].url),
            BrowserMediaPackagePolicy.invertVisible(selected, media.take(2)))
    }

    @Test fun largestFirstIsStableAndKeepsUnknownSizesLast() {
        val unknown = media[0]
        val small = media[1].copy(knownBytes = 10)
        val big = media[2].copy(knownBytes = Long.MAX_VALUE)
        val sameSize = media[3].copy(knownBytes = Long.MAX_VALUE)
        val original = listOf(unknown, small, big, sameSize)

        assertEquals(
            listOf(big, sameSize, small, unknown),
            BrowserMediaPackagePolicy.visible(
                original, BrowserMediaPackagePolicy.Filter.ALL, "",
                sortOrder = BrowserMediaPackagePolicy.SortOrder.SIZE_DESCENDING,
                displayName = { error("Sorting by size must not resolve names") },
            ),
        )
        assertEquals(original, BrowserMediaPackagePolicy.visible(original, BrowserMediaPackagePolicy.Filter.ALL, ""))
    }

    @Test fun nameOrderUsesResolvedDisplayNamesNotTheUrl() {
        assertEquals(
            listOf(media[3], media[2], media[0], media[1]),
            BrowserMediaPackagePolicy.visible(
                media, BrowserMediaPackagePolicy.Filter.ALL, "",
                sortOrder = BrowserMediaPackagePolicy.SortOrder.NAME,
                displayName = { item ->
                    when (item) {
                        media[0] -> "z-final.mp4"
                        media[2] -> "Beta.mp3"
                        media[3] -> "alpha.pdf"
                        else -> null
                    }
                },
            ),
        )
    }

    @Test fun sizeFilterComposesWithFormatAndQueryAndKeepsHiddenItemsSelected() {
        val knownVideo = media[0].copy(knownBytes = 20)
        val unknownVideo = media[1]
        val knownAudio = media[2].copy(knownBytes = 30)
        val unknownDocument = media[3]
        val candidates = listOf(knownVideo, unknownVideo, knownAudio, unknownDocument)
        val selected = setOf(knownVideo.url, knownAudio.url)

        val visible = BrowserMediaPackagePolicy.visible(
            candidates, BrowserMediaPackagePolicy.Filter.VIDEO, "capitulo",
            sizeFilter = BrowserMediaPackagePolicy.SizeFilter.UNKNOWN,
        )
        assertEquals(listOf(unknownVideo), visible)
        assertEquals(
            listOf(knownVideo),
            BrowserMediaPackagePolicy.visible(
                candidates, BrowserMediaPackagePolicy.Filter.VIDEO, "capitulo",
                sizeFilter = BrowserMediaPackagePolicy.SizeFilter.KNOWN,
            ),
        )
        val inverted = BrowserMediaPackagePolicy.invertVisible(selected, visible)
        assertEquals(setOf(knownVideo.url, knownAudio.url, unknownVideo.url), inverted)
        assertEquals(
            listOf(knownVideo, unknownVideo, knownAudio),
            BrowserMediaPackagePolicy.selected(BrowserMediaPackagePolicy.Review(knownVideo.page, candidates, 0), inverted),
        )
    }

    private fun candidate(path: String, format: String) = BrowserMediaPackagePolicy.Candidate(
        "https://example.invalid/$path", "https://example.invalid", format,
    )
}
