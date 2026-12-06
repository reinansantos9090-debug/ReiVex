package com.reivex.browser.downloads

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BrowserHlsSizeTest {
    @Test fun estimatesRedirectedMasterUsingOnlyTwoPlaylists() = runBlocking {
        val source = "https://example.test/start/master.m3u8?token=demo"
        val calls = mutableListOf<String>()
        val result = BrowserHlsSize.inspect(source, fetch = { url, sizeOnly ->
            assertFalse(sizeOnly)
            calls += url
            when (calls.size) {
                1 -> BrowserHlsSize.Reply(200, "https://cdn.example.test/path/master.m3u8",
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2400000,AVERAGE-BANDWIDTH=1600000\n720.m3u8?token=child\n")
                2 -> BrowserHlsSize.Reply(200, url,
                    "#EXTM3U\n#EXTINF:10,\na.ts\n#EXTINF:15,\nb.ts\n#EXT-X-ENDLIST\n")
                else -> error("Unexpected request")
            }
        })
        assertEquals(listOf(source, "https://cdn.example.test/path/720.m3u8?token=child"), calls)
        assertEquals(5_000_000L, result.size.bytes)
        assertFalse(result.size.exact)
    }

    @Test fun distinguishesRejectedPlaylistAndCancelsStalledMetadata() = runBlocking {
        val source = "https://example.test/master.m3u8"
        val denied = BrowserHlsSize.inspect(source, fetch = { url, _ -> BrowserHlsSize.Reply(403, url) })
        assertEquals("signed-http-403", denied.size.source)
        var cancelled = false
        val stalled = BrowserHlsSize.inspect(source, budgetMs = 100, fetch = { _, _ ->
            try { awaitCancellation() } finally { cancelled = true }
        })
        assertTrue(cancelled)
        assertEquals("hls-preview-timeout", stalled.size.source)
        assertNull(stalled.issue)
    }

    @Test fun mediaPlaylistSamplesHeadersButNotStreamingOrInvalidContent() = runBlocking {
        val source = "https://example.test/path/index.m3u8"
        val finished = "#EXTM3U\n#EXTINF:5,\na.ts\n#EXTINF:5,\nb.ts\n#EXT-X-ENDLIST\n"
        val result = BrowserHlsSize.inspect(source, fetch = { url, sizeOnly ->
            if (url == source) {
                assertFalse(sizeOnly)
                BrowserHlsSize.Reply(200, url, finished)
            } else {
                assertTrue(sizeOnly)
                BrowserHlsSize.Reply(206, url, length = 500_000)
            }
        })
        assertEquals(1_000_000L, result.size.bytes)
        assertFalse(result.size.exact)
        val live = BrowserHlsSize.inspect(source, fetch = { url, sizeOnly ->
            assertFalse(sizeOnly)
            BrowserHlsSize.Reply(200, url, finished.substringBefore("#EXT-X-ENDLIST"))
        })
        assertEquals("hls-preview-live", live.size.source)
    }
    private fun media(keyLine: String) = """
        #EXTM3U
        #EXT-X-TARGETDURATION:8
        $keyLine
        #EXTINF:8,
        a.ts
        #EXTINF:8,
        b.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    @Test fun declaredDrmAndUnsupportedEncryptionStopAtTheExistingPlaylistRequest() = runBlocking {
        val url = "https://example.test/finite.m3u8"
        val cases = listOf(
            "#EXT-X-KEY:METHOD=SAMPLE-AES,KEYFORMAT=\"com.apple.streamingkeydelivery\",URI=\"fixture,string\"" to
                BrowserHlsReviewIssue.DECLARED_DRM,
            "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"fixture\"" to BrowserHlsReviewIssue.UNSUPPORTED_ENCRYPTION,
            "#EXT-X-KEY:METHOD=AES-128,KEYFORMAT=\"com.apple.streamingkeydelivery.invalid\",URI=\"fixture\"" to
                BrowserHlsReviewIssue.UNSUPPORTED_ENCRYPTION,
        )
        for ((tag, expectedIssue) in cases) {
            val requests = mutableListOf<Pair<String, Boolean>>()
            val preview = BrowserHlsSize.inspect(url) { target, sizeOnly ->
                requests += target to sizeOnly
                BrowserHlsSize.Reply(200, target, media(tag))
            }
            assertEquals(listOf(url to false), requests)
            assertEquals(expectedIssue, preview.issue)
            assertTrue(checkNotNull(preview.issue).preventsStart)
            assertNull(preview.size.bytes)
        }
    }

    @Test fun supportedEncryptionStillUsesExistingSizeEstimate() = runBlocking {
        val url = "https://example.test/finite.m3u8"
        val requests = mutableListOf<Pair<String, Boolean>>()
        val preview = BrowserHlsSize.inspect(url) { target, sizeOnly ->
            requests += target to sizeOnly
            if (!sizeOnly) BrowserHlsSize.Reply(
                200, target, media("#EXT-X-KEY:METHOD=AES-128,KEYFORMAT=\"identity\",URI=\"fixture\""),
            ) else BrowserHlsSize.Reply(206, target, length = 500_000)
        }
        assertNull(preview.issue)
        assertEquals(1_000_000L, preview.size.bytes)
        assertEquals(1, requests.count { !it.second })
        assertEquals(2, requests.count { it.second })
        assertTrue(requests.filter { it.second }.all { it.first.endsWith(".ts") })
    }

    @Test fun malformedDeclarationDoesNotBecomeDrmOrBlockTheReview() = runBlocking {
        val url = "https://example.test/finite.m3u8"
        val badTags = listOf(
            "#EXT-X-KEY:METHOD=NONE,KEYFORMAT=\"com.widevine\"",
            "#EXT-X-KEY:METHOD=SAMPLE-AES,KEYFORMAT=\"com.widevine\"",
            "#EXT-X-KEY:METHOD=SAMPLE-AES,KEYFORMAT=\"com.widevine\",KEYFORMAT=\"identity\",URI=\"fixture\"",
            "#EXT-X-KEY:METHOD=SAMPLE-AES,KEYFORMAT=\"com.widevine,URI=\"fixture\"",
            "#EXT-X-KEY:KEYFORMAT=\"com.widevine\",URI=\"fixture\"",
        )
        for (tag in badTags) {
            val preview = BrowserHlsSize.inspect(url) { target, sizeOnly ->
                assertFalse(sizeOnly)
                BrowserHlsSize.Reply(200, target, media(tag))
            }
            assertEquals(BrowserHlsReviewIssue.INVALID_KEY_DECLARATION, preview.issue)
            assertFalse(checkNotNull(preview.issue).preventsStart)
        }
    }

    @Test fun unrelatedHttpBodiesRedirectsMastersCommentsAndLiveAreNotProofForOriginalLink() = runBlocking {
        val url = "https://example.test/finite.m3u8?token=one"
        val alias = "https://example.test/finite.m3u8?token=two"
        val tag = "#EXT-X-KEY:METHOD=SAMPLE-AES,KEYFORMAT=\"com.widevine\",URI=\"fixture\""
        val text = media(tag)
        for (status in listOf(206, 401, 403, 404, 500)) {
            val result = BrowserHlsSize.inspect(url) { target, sizeOnly ->
                assertFalse(sizeOnly)
                BrowserHlsSize.Reply(status, target, text)
            }
            assertNull(result.issue)
        }
        val redirect = BrowserHlsSize.inspect(url) { _, sizeOnly ->
            assertFalse(sizeOnly)
            BrowserHlsSize.Reply(200, alias, text)
        }
        assertNull(redirect.issue)
        val live = BrowserHlsSize.inspect(url) { target, sizeOnly ->
            assertFalse(sizeOnly)
            BrowserHlsSize.Reply(200, target, text.substringBefore("#EXT-X-ENDLIST"))
        }
        assertNull(live.issue)
        assertEquals("hls-preview-live", live.size.source)
        val requests = mutableListOf<String>()
        val master = BrowserHlsSize.inspect(url) { target, sizeOnly ->
            assertFalse(sizeOnly)
            requests += target
            BrowserHlsSize.Reply(
                200, target, if (target == url) "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\n$alias\n" else text,
            )
        }
        assertEquals(listOf(url, alias), requests)
        assertEquals(1_600_000L, master.size.bytes)
        assertNull(master.issue)
        assertNull(BrowserHlsReviewIssue.fromMediaPlaylist(media("# comment: $tag")))
        assertNull(BrowserHlsReviewIssue.fromMediaPlaylist(media(tag.replace("#EXT-X-KEY:", "#EXT-X-SESSION-KEY:"))))
        assertNull(BrowserHlsReviewIssue.fromMediaPlaylist(media("$tag\n#EXT-X-KEY:METHOD=NONE")))
        assertNull(BrowserHlsReviewIssue.fromMediaPlaylist(media("").trimEnd() + "\n" + tag))
    }

    @Test fun evidenceDoesNotSurviveAnotherAttemptOrItsTimeBudget() {
        val first = Any()
        val newReviewOfSameLink = Any()
        val evidence = BrowserHlsReviewEvidence(first, 120L, BrowserHlsReviewIssue.DECLARED_DRM)
        assertEquals(BrowserHlsReviewIssue.DECLARED_DRM, evidence.issueFor(first, 121L))
        assertNull(evidence.issueFor(newReviewOfSameLink, 121L))
        assertNull(evidence.issueFor(first, 119L))
        assertEquals(BrowserHlsReviewIssue.DECLARED_DRM,
            evidence.issueFor(first, 119L + BrowserHlsReviewEvidence.LIFETIME_MS))
        assertNull(evidence.issueFor(first, 120L + BrowserHlsReviewEvidence.LIFETIME_MS))
    }
}
