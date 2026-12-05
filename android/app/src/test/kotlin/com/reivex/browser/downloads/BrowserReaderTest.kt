package com.reivex.browser.downloads

import org.json.JSONArray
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
class BrowserReaderTest {
    private fun evaluatedPayload(blocks: List<Pair<String, Boolean>>, title: String = "Sample article"): String {
        val source = JSONArray()
        blocks.forEach { (text, heading) ->
            source.put(JSONObject().put("text", text).put("heading", heading))
        }
        val payload = JSONObject().put("title", title).put("blocks", source).toString()
        return JSONArray().put(payload).toString().removeSurrounding("[", "]")
    }

    @Test fun decodesBoundedPlainTextAndPreservesHeadingHierarchy() {
        val document = BrowserReaderExtractor.decode(evaluatedPayload(
            listOf("A clear heading" to true, ("Readable article paragraph. ").repeat(20) to false),
        ))

        assertNotNull(document)
        assertEquals("Sample article", document!!.title)
        assertTrue(document.blocks.first().heading)
        assertFalse(document.blocks.last().heading)
        assertTrue(document.characterCount >= BrowserReaderPolicy.MIN_CHARACTERS)
        assertTrue(document.characterCount <= BrowserReaderPolicy.MAX_CHARACTERS)
    }

    @Test fun rejectsEmptyMalformedAndTooShortExtraction() {
        assertNull(BrowserReaderExtractor.decode(null))
        assertNull(BrowserReaderExtractor.decode("null"))
        assertNull(BrowserReaderExtractor.decode("not-json"))
        assertNull(BrowserReaderExtractor.decode(evaluatedPayload(listOf("A short paragraph" to false))))
        assertNull(BrowserReaderExtractor.decode(evaluatedPayload(emptyList())))
    }

    @Test fun decoderCapsBlockCountAndTotalText() {
        val document = BrowserReaderExtractor.decode(evaluatedPayload(
            List(130) { ("Long paragraph ").repeat(140) to false },
        ))

        assertNotNull(document)
        assertTrue(document!!.blocks.size <= BrowserReaderPolicy.MAX_BLOCKS)
        assertTrue(document.characterCount <= BrowserReaderPolicy.MAX_CHARACTERS)
        assertTrue(document.blocks.all { it.text.length <= BrowserReaderPolicy.MAX_BLOCK_CHARACTERS })
    }

    @Test fun extractionScriptPrefersSemanticContentAndSkipsHiddenAndControlRegions() {
        val script = BrowserReaderExtractor.script

        assertTrue(script.contains("article,[role=\"main\"],main"))
        assertTrue(script.contains("nav,footer,aside,form,button"))
        assertTrue(script.contains("[role=\"button\"]"))
        assertTrue(script.contains("[aria-hidden=\"true\"]"))
        assertFalse(script.contains("fetch("))
        assertFalse(script.contains("XMLHttpRequest"))
    }

    @Test fun readerGuardRejectsStalePageTabNavigationAndPrivateCallbacks() {
        val request = BrowserReaderRequest("tab-a", "https://example.com/article", 4)
        fun current(
            tabId: String = "tab-a",
            url: String = request.pageUrl,
            epoch: Int = 4,
            active: Boolean = true,
            private: Boolean = false,
        ) = BrowserReaderPolicy.isCurrent(request, tabId, url, epoch, active, private)

        assertTrue(current())
        assertFalse(current(url = "https://example.com/other"))
        assertFalse(current(epoch = 5))
        assertFalse(current(tabId = "tab-b"))
        assertFalse(current(active = false))
        assertFalse(current(private = true))
    }

    @Test fun readerAcceptsOnlyCredentialFreeHttpDocuments() {
        assertTrue(BrowserReaderPolicy.isHttpDocument("http://example.com/article"))
        assertTrue(BrowserReaderPolicy.isHttpDocument("https://example.com/article"))
        listOf("", "about:blank", "file:///tmp/page", "javascript:alert(1)",
            "https://user@example.com/article", "https:///missing-host").forEach {
            assertFalse(it, BrowserReaderPolicy.isHttpDocument(it))
        }
    }
}
