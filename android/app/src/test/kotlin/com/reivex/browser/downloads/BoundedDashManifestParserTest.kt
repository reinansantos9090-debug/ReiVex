package com.reivex.browser.downloads

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@UnstableApi
@RunWith(RobolectricTestRunner::class)
class BoundedDashManifestParserTest {
    private val xml = """
        <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static"
             mediaPresentationDuration="PT6S" minBufferTime="PT1S">
          <Period duration="PT6S">
            <AdaptationSet mimeType="video/mp4">
              <SegmentTemplate timescale="1" media="segment-${'$'}Number${'$'}.m4s" initialization="init.mp4">
                <SegmentTimeline><S t="0" d="2" r="2"/></SegmentTimeline>
              </SegmentTemplate>
              <Representation id="video" bandwidth="200000"/>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()
    private val url = "https://cdn.example/manifest.mpd"

    @Test fun conciseVodAtTheConfiguredBudgetRemainsPlayable() {
        val manifest = BoundedDashManifestParser(3, 3).parse(Uri.parse(url), xml.byteInputStream())
        val index = checkNotNull(manifest.getPeriod(0).adaptationSets.single().representations.single().index)
        assertEquals(3L, index.getSegmentCount(6_000_000))
    }

    @Test fun reducesManifestWorkToTheConfiguredBudget() {
        for (parser in listOf(BoundedDashManifestParser(2, 3), BoundedDashManifestParser(3, 2))) {
            assertThrows(DownloadAdaptiveTransfer.Unsupported::class.java) {
                parser.parse(Uri.parse(url), xml.byteInputStream())
            }
        }
    }

    @Test fun sizeInspectorBudgetIncludesInitializationAndAllMediaEntries() {
        assertEquals(null, DownloadDashMetadata.parse(xml, url, segmentBudget = 3))
        assertEquals(4, DownloadDashMetadata.parse(xml, url, segmentBudget = 4)?.segments?.size)
    }
}
