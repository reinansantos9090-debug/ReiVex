package com.reivex.browser.downloads

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    private fun css(url: String) = JSONObject().put("url", url).put("source", "css-background")

    @Test fun cssBackgroundUsesOnlyTheUrlAndRequiresManualReview() {
        val url = "https://cdn.example.test/hero.WEBP?sig=a%2Bb"
        val rows = org.json.JSONArray()
            .put(css(url).put("width", 1600).put("height", 900).put("mime", "image/webp")
                .put("preview", "a".repeat(20)).put("label", "Not known").put("responsive", true)
                .put("imageToken", "img:0").put("variantGroup", "img:0:set")
                .put("descriptorType", "w").put("descriptorValue", 1600))
            .put(JSONObject().put("url", "https://cdn.example.test/current.jpg").put("imageToken", "img:0"))
        val payload = JSONObject().put("page", page).put("images", rows)

        val parsed = BrowserImageCapture.parseResult(JSONObject.quote(payload.toString()), page)!!
        val backdrop = parsed.candidates.first()
        assertEquals(url, backdrop.url)
        assertTrue(backdrop.cssBackground)
        assertFalse(backdrop.responsiveVariant)
        assertEquals("", backdrop.label)
        assertNull(backdrop.width)
        assertNull(backdrop.height)
        assertNull(backdrop.mimeType)
        assertNull(backdrop.thumbnail)
        assertNull(backdrop.variantGroup)
        assertNull(backdrop.descriptorType)
        assertNull(backdrop.descriptorValue)
        assertEquals(listOf("https://cdn.example.test/current.jpg"),
            BrowserImageCapture.bestDeclaredPerImage(parsed.candidates).map { it.url })
        assertEquals(emptyList<BrowserImageCapture.Candidate>(), BrowserImageCapture.bestDeclaredPerImage(listOf(backdrop)))
    }

    @Test fun cssBackgroundRejectsNonRasterSchemesCredentialsFragmentsAndOversizeUrls() {
        val valid = "http://cdn.example.test/visible.jpeg?query=exact"
        val rows = org.json.JSONArray()
            .put(css("https://cdn.example.test/extless?type=.png"))
            .put(css("https://cdn.example.test/vector.svg"))
            .put(css("https://user:pass@cdn.example.test/private.png"))
            .put(css("https://cdn.example.test/fragment.png#section"))
            .put(css("blob:https://cdn.example.test/synthetic.png"))
            .put(css("file:///example.png"))
            .put(css("https://cdn.example.test/a.png?long=" + "1".repeat(4096)))
            .put(css(valid))
        val payload = JSONObject().put("page", page).put("images", rows)

        val parsed = BrowserImageCapture.parseResult(JSONObject.quote(payload.toString()), page)!!
        assertEquals(listOf(valid), parsed.candidates.map { it.url })
    }

    @Test fun cssBackgroundCapAndExactUrlDedupKeepRealImgEvidence() {
        val url = "https://cdn.example.test/same.jpg?sig=1"
        val otherSignature = "https://cdn.example.test/same.jpg?sig=2"
        val rows = org.json.JSONArray().put(css(url))
            .put(JSONObject().put("url", url).put("width", 1200).put("height", 800))
            .put(css(url))
            .put(css(otherSignature))
        repeat(40) { rows.put(css("https://cdn.example.test/css-$it.gif")) }
        rows.put(JSONObject().put("url", "https://cdn.example.test/also-img.jpg"))
        val payload = JSONObject().put("page", page).put("images", rows)

        val parsed = BrowserImageCapture.parseResult(JSONObject.quote(payload.toString()), page)!!
        assertEquals(1, parsed.candidates.count { it.url == url })
        val img = parsed.candidates.single { it.url == url }
        assertFalse(img.cssBackground)
        assertEquals(1200, img.width)
        assertEquals(800, img.height)
        assertTrue(parsed.candidates.single { it.url == otherSignature }.cssBackground)
        assertEquals(24, parsed.candidates.count { it.cssBackground })
        assertEquals(2, parsed.candidates.count { !it.cssBackground })
    }

    private fun candidate(width: Int?, height: Int?) = BrowserImageCapture.Candidate(
        "https://cdn.example.test/image.png", "", false, null, width, height,
    )

    @Test fun dimensionRangesAreInclusiveOnBothAxesAndKeepOriginalListOrder() {
        val range = BrowserImageCapture.parseDimensionFilter(
            "1000", " 1920 ", "600", "1080", BrowserImageCapture.Aspect.ANY,
        ).filter!!
        val input = listOf(candidate(1920, 1080), candidate(999, 600), candidate(1000, 600),
            candidate(1921, 600), candidate(1000, 599), candidate(1200, 1081))
        assertEquals(listOf(input[0], input[2]), input.filter(range::accepts))
        assertTrue(BrowserImageCapture.DimensionFilter.LARGE.accepts(input[0]))
        assertTrue(BrowserImageCapture.DimensionFilter.LARGE.accepts(input[2]))
        assertFalse(BrowserImageCapture.DimensionFilter.LARGE.accepts(input[4]))
    }

    @Test fun aspectPresetsUseExactIntegerRatiosAndCanCombineWithPixelBounds() {
        fun aspect(value: BrowserImageCapture.Aspect) =
            BrowserImageCapture.parseDimensionFilter("", "", "", "", value).filter!!
        val wide = BrowserImageCapture.parseDimensionFilter(
            "1000", "", "", "1080", BrowserImageCapture.Aspect.WIDE,
        ).filter!!
        assertTrue(wide.accepts(candidate(1920, 1080)))
        assertFalse(wide.accepts(candidate(1919, 1080)))
        assertFalse(wide.accepts(candidate(960, 540)))
        assertFalse(wide.accepts(candidate(3840, 2160)))
        assertTrue(aspect(BrowserImageCapture.Aspect.STANDARD).accepts(candidate(1600, 1200)))
        assertTrue(aspect(BrowserImageCapture.Aspect.TALL).accepts(candidate(1080, 1920)))
        assertTrue(aspect(BrowserImageCapture.Aspect.LANDSCAPE).accepts(candidate(500, 400)))
        assertTrue(aspect(BrowserImageCapture.Aspect.PORTRAIT).accepts(candidate(400, 500)))
        assertTrue(aspect(BrowserImageCapture.Aspect.SQUARE).accepts(candidate(400, 400)))
        assertFalse(aspect(BrowserImageCapture.Aspect.LANDSCAPE).accepts(candidate(400, 400)))
        assertFalse(aspect(BrowserImageCapture.Aspect.PORTRAIT).accepts(candidate(400, 400)))
    }

    @Test fun dimensionFilteringExcludesUnknownOrUntrustedMeasurementsOnlyWhenActive() {
        val uncertain = listOf(
            candidate(null, null),
            candidate(1200, null),
            candidate(1200, 800).copy(cssBackground = true),
            candidate(1200, 800).copy(responsiveVariant = true, descriptorType = "w", descriptorValue = 1200.0),
            candidate(1200, 0),
            candidate(1200, 100_001),
        )
        assertTrue(uncertain.all(BrowserImageCapture.DimensionFilter.ALL::accepts))
        val widthOnly = BrowserImageCapture.parseDimensionFilter(
            "1000", "", "", "", BrowserImageCapture.Aspect.ANY,
        ).filter!!
        val square = BrowserImageCapture.parseDimensionFilter(
            "", "", "", "", BrowserImageCapture.Aspect.SQUARE,
        ).filter!!
        assertFalse(uncertain.any(widthOnly::accepts))
        assertFalse(uncertain.any(square::accepts))
        assertTrue(widthOnly.accepts(candidate(1200, 1200)))
        assertTrue(square.accepts(candidate(1200, 1200)))
    }

    @Test fun rejectsInvalidRangeInputsAndIgnoresNonIntegralAndOverflowingSnapshotMeasurements() {
        val any = BrowserImageCapture.Aspect.ANY
        for (invalid in listOf("Infinity", "-Infinity", "NaN", "1e3", "10,5", "0", "-1", "100001",
            "4294967297")) {
            val parsed = BrowserImageCapture.parseDimensionFilter(invalid, "", "", "", any)
            assertNull(invalid, parsed.filter)
            assertNotNull(invalid, parsed.error)
        }
        assertNull(BrowserImageCapture.parseDimensionFilter("901", "900", "", "", any).filter)
        assertNull(BrowserImageCapture.parseDimensionFilter("", "", "11", "10", any).filter)
        assertNotNull(BrowserImageCapture.parseDimensionFilter("1", "100000", "1", "100000", any).filter)

        val rows = org.json.JSONArray()
            .put(JSONObject().put("url", "https://cdn.example.test/fractional.jpg")
                .put("width", 1200.5).put("height", 800))
            .put(JSONObject().put("url", "https://cdn.example.test/overflow.jpg")
                .put("width", 4_294_967_297L).put("height", 800))
            .put(JSONObject().put("url", "https://cdn.example.test/non-number.jpg")
                .put("width", "Infinity").put("height", "800"))
        val payload = JSONObject().put("page", page).put("images", rows)
        val parsed = BrowserImageCapture.parseResult(JSONObject.quote(payload.toString()), page)!!
        assertEquals(3, parsed.candidates.size)
        assertTrue(parsed.candidates.all { it.width == null })
        assertNull(parsed.candidates.last().height)
        assertFalse(parsed.candidates.any(BrowserImageCapture.DimensionFilter.LARGE::accepts))
    }

    @Test fun decorativeHintsAreOptionalAndAContradictoryUseKeepsTheExactUrlVisible() {
        fun img(file: String) = JSONObject().put("url", "https://example.test/$file")
        val rows = org.json.JSONArray()
            .put(img("explicit.png").put("declaredDecorative", true))
            .put(img("claimed.png").put("declaredDecorative", "true"))
            .put(img("named.png").put("declaredDecorative", true).put("label", "Mapa"))
            .put(img("unknown.png"))
            .put(img("shared.png?a=1").put("declaredDecorative", true))
            .put(img("shared.png?a=1").put("responsive", true))
            .put(img("shared.png?a=2").put("declaredDecorative", true))
            .put(css("https://example.test/css.png").put("declaredDecorative", true))
            .put(img("css-dup.png").put("declaredDecorative", true))
            .put(css("https://example.test/css-dup.png"))
            .put(css("https://example.test/css-first.png"))
            .put(img("css-first.png").put("declaredDecorative", true))
        val payload = JSONObject().put("page", page).put("images", rows)
        val items = BrowserImageCapture.parseResult(JSONObject.quote(payload.toString()), page)!!.candidates

        assertTrue(items.all { BrowserImageCapture.visibleWithDecorationsFilter(it, hideDecorative = false) })
        assertEquals(setOf("https://example.test/explicit.png", "https://example.test/shared.png?a=2"),
            items.filterNot { BrowserImageCapture.visibleWithDecorationsFilter(it, hideDecorative = true) }.map { it.url }.toSet())
        assertFalse(items.single { it.url.endsWith("css-first.png") }.cssBackground)
        assertFalse(items.single { it.url.endsWith("css-dup.png") }.cssBackground)
        assertTrue(items.single { it.url.endsWith("/css.png") }.cssBackground)
    }

    @Test fun largestShortcutKeepsExplicitlySelectedHiddenItemsAndDoesNotAddOtherDecorations() {
        fun item(file: String, token: String, width: Double, decorative: Boolean) =
            candidate(null, null).copy(
                url = "https://example.test/$file", responsiveVariant = true,
                imageToken = token, variantGroup = "$token:set",
                descriptorType = "w", descriptorValue = width, declaredDecorative = decorative,
            )
        val chosenDecoration = item("ornament-1.png", "ornament", 640.0, true)
        val largerDecoration = item("ornament-2.png", "ornament", 1200.0, true)
        val low = item("main-1.png", "main", 600.0, false)
        val high = item("main-2.png", "main", 1600.0, false)
        val input = listOf(chosenDecoration, largerDecoration, low, high)
        val preselected = setOf(chosenDecoration.url)
        assertEquals(setOf(chosenDecoration.url, high.url), BrowserImageCapture.bestDeclaredSelection(
            input, preselected, hideDecorative = true, limit = 2,
        ))
        assertEquals(setOf(chosenDecoration.url), BrowserImageCapture.bestDeclaredSelection(
            input, preselected, hideDecorative = true, limit = 1,
        ))
        assertEquals(setOf(high.url), BrowserImageCapture.bestDeclaredSelection(input, emptySet(), hideDecorative = true))
        assertEquals(setOf(largerDecoration.url, high.url), BrowserImageCapture.bestDeclaredSelection(
            input, preselected, hideDecorative = false,
        ))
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
        assertTrue(BrowserImageCapture.canReview(request, "normal", page, 2, true, false, true))
        assertFalse(BrowserImageCapture.canReview(request, "normal", page, 3, true, false, true))
        assertFalse(BrowserImageCapture.canReview(request, "normal", page, 2, true, true, true))
        assertFalse(BrowserImageCapture.canReview(request, "normal", page, 2, true, false, false))
    }
}
