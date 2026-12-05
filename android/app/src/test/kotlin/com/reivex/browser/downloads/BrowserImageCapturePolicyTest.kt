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

    @Test fun selectsLargestDeclaredWidthOrDensityOnlyWithinEachImageSet() {
        val rows = org.json.JSONArray()
        fun image(token: String, current: String, variants: List<Pair<String, String>>) {
            rows.put(JSONObject().put("url", current).put("responsive", false).put("imageToken", token))
            variants.forEach { (url, descriptor) ->
                val kind = if (descriptor.endsWith("w")) "w" else "x"
                rows.put(JSONObject().put("url", url).put("responsive", true)
                    .put("imageToken", token).put("variantGroup", "$token:set")
                    .put("descriptorType", kind)
                    .put("descriptorValue", descriptor.dropLast(1).toDouble()))
            }
        }
        image("img:0", "https://cdn.example.test/a.jpg",
            listOf("https://cdn.example.test/a-small.jpg" to "640w",
                "https://cdn.example.test/a-large.jpg" to "1600w"))
        image("img:1", "https://cdn.example.test/b.jpg",
            listOf("https://cdn.example.test/b-1x.jpg" to "1x",
                "https://cdn.example.test/b-2x.jpg" to "2x"))
        val payload = JSONObject().put("page", page).put("images", rows)
        val parsed = BrowserImageCapture.parseResult(JSONObject.quote(payload.toString()), page)!!
        assertEquals(
            listOf("https://cdn.example.test/a-large.jpg", "https://cdn.example.test/b-2x.jpg"),
            BrowserImageCapture.bestDeclaredPerImage(parsed.candidates).map { it.url },
        )
    }

    @Test fun deduplicatesRepeatedUrlsFallsBackForInvalidDescriptorsAndCapsShortcutAtTwenty() {
        val rows = org.json.JSONArray()
        rows.put(JSONObject().put("url", "https://cdn.example.test/repeated.jpg")
            .put("responsive", false).put("imageToken", "img:0"))
        rows.put(JSONObject().put("url", "https://cdn.example.test/repeated.jpg")
            .put("responsive", true).put("imageToken", "img:0").put("variantGroup", "img:0:set")
            .put("descriptorType", "w").put("descriptorValue", 1800))
        rows.put(JSONObject().put("url", "https://cdn.example.test/invalid.jpg")
            .put("responsive", true).put("imageToken", "img:1").put("variantGroup", "img:1:set")
            .put("descriptorType", "w").put("descriptorValue", -1))
        rows.put(JSONObject().put("url", "https://cdn.example.test/loaded.jpg")
            .put("responsive", false).put("imageToken", "img:1"))
        for (index in 2..24) {
            rows.put(JSONObject().put("url", "https://cdn.example.test/current-$index.jpg")
                .put("responsive", false).put("imageToken", "img:$index"))
            rows.put(JSONObject().put("url", "https://cdn.example.test/candidate-$index.jpg")
                .put("responsive", true).put("imageToken", "img:$index")
                .put("variantGroup", "img:$index:set").put("descriptorType", "x")
                .put("descriptorValue", 2))
        }
        val payload = JSONObject().put("page", page).put("images", rows)
        val parsed = BrowserImageCapture.parseResult(JSONObject.quote(payload.toString()), page)!!
        assertEquals(1, parsed.candidates.count { it.url == "https://cdn.example.test/repeated.jpg" })
        val selected = BrowserImageCapture.bestDeclaredPerImage(parsed.candidates)
        assertEquals(20, selected.size)
        assertEquals("https://cdn.example.test/loaded.jpg", selected[1].url)
        assertEquals("https://cdn.example.test/candidate-2.jpg", selected[2].url)
    }

    @Test fun refusesToCompareWidthAndDensityDescriptorsInOneSet() {
        val rows = org.json.JSONArray()
            .put(JSONObject().put("url", "https://cdn.example.test/current.jpg")
                .put("responsive", false).put("imageToken", "img:0"))
            .put(JSONObject().put("url", "https://cdn.example.test/width.jpg")
                .put("responsive", true).put("imageToken", "img:0").put("variantGroup", "img:0:set")
                .put("descriptorType", "w").put("descriptorValue", 2000))
            .put(JSONObject().put("url", "https://cdn.example.test/density.jpg")
                .put("responsive", true).put("imageToken", "img:0").put("variantGroup", "img:0:set")
                .put("descriptorType", "x").put("descriptorValue", 3))
        val payload = JSONObject().put("page", page).put("images", rows)
        val parsed = BrowserImageCapture.parseResult(JSONObject.quote(payload.toString()), page)!!
        assertEquals("https://cdn.example.test/current.jpg",
            BrowserImageCapture.bestDeclaredPerImage(parsed.candidates).single().url)
    }

    @Test fun rejectsStaleReviewAndPrivateOrDifferentProfile() {
        val request = BrowserReaderRequest("normal", page, 2)
        org.junit.Assert.assertTrue(BrowserImageCapture.canReview(request, "normal", page, 2, true, false, true))
        org.junit.Assert.assertFalse(BrowserImageCapture.canReview(request, "normal", page, 3, true, false, true))
        org.junit.Assert.assertFalse(BrowserImageCapture.canReview(request, "normal", page, 2, true, true, true))
        org.junit.Assert.assertFalse(BrowserImageCapture.canReview(request, "normal", page, 2, true, false, false))
    }
}
