package com.reivex.browser.downloads

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class BrowserImageCapturePolicyTest {
    private val page = "https://example.test/gallery"

    @Test fun acceptsOnlyHttpImageUrlsAndKeepsUnknownMetadataUnknown() {
        val payload = JSONObject()
            .put("page", page)
            .put("images", org.json.JSONArray()
                .put(JSONObject().put("url", "https://cdn.example.test/photo?sig=a%2Fb")
                    .put("responsive", false).put("width", 640).put("height", 480))
                .put(JSONObject().put("url", "data:image/png;base64,abc").put("responsive", true))
                .put(JSONObject().put("url", "javascript:alert(1)").put("responsive", true))
                .put(JSONObject().put("url", "https://cdn.example.test/other.webp")
                    .put("responsive", true).put("width", 900).put("height", 600)
                    .put("mime", "text/html")))
        val encoded = JSONObject.quote(payload.toString())

        val result = BrowserImageCapture.parseResult(encoded, page)

        assertNotNull(result)
        assertEquals(2, result!!.candidates.size)
        assertEquals("https://cdn.example.test/photo?sig=a%2Fb", result.candidates[0].url)
        assertEquals(640, result.candidates[0].width)
        assertNull(result.candidates[0].mimeType)
        assertEquals(null, result.candidates[1].width)
        assertNull(result.candidates[1].mimeType)
    }

    @Test fun rejectsSnapshotFromChangedPage() {
        val payload = JSONObject()
            .put("page", "https://example.test/other")
            .put("images", org.json.JSONArray())
        assertNull(BrowserImageCapture.parseResult(JSONObject.quote(payload.toString()), page))
    }

    @Test fun capsUntrustedCandidateListsAndRejectsCredentials() {
        val rows = org.json.JSONArray()
        repeat(BrowserImageCapture.MAX_VARIANTS + 1) { index ->
            rows.put(JSONObject().put("url", "https://cdn.example.test/$index.jpg").put("responsive", true))
        }
        rows.put(JSONObject().put("url", "https://user:pass@cdn.example.test/private.jpg"))
        val payload = JSONObject().put("page", page).put("images", rows)
        assertNull(BrowserImageCapture.parseResult(JSONObject.quote(payload.toString()), page))
    }
    @Test fun rejectsStaleReviewAndPrivateOrDifferentProfile() {
        val request = BrowserReaderRequest("normal", page, 2)
        org.junit.Assert.assertTrue(BrowserImageCapture.canReview(request, "normal", page, 2, true, false, true))
        org.junit.Assert.assertFalse(BrowserImageCapture.canReview(request, "normal", page, 3, true, false, true))
        org.junit.Assert.assertFalse(BrowserImageCapture.canReview(request, "normal", page, 2, true, true, true))
        org.junit.Assert.assertFalse(BrowserImageCapture.canReview(request, "normal", page, 2, true, false, false))
    }
}
