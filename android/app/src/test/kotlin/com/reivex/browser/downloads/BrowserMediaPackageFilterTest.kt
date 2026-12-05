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

    @Test fun invertPreservesHiddenSelectionsAndDoesNotPullUnloadedLinks() {
        val selected = setOf(media[0].url, media[2].url)
        assertEquals(setOf(media[1].url, media[2].url),
            BrowserMediaPackagePolicy.invertVisible(selected, media.take(2)))
    }

    private fun candidate(path: String, format: String) = BrowserMediaPackagePolicy.Candidate(
        "https://example.invalid/$path", "https://example.invalid", format,
    )
}
