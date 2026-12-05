package com.reivex.browser.downloads.translation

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
class BrowserTranslationPolicyTest {
    private val token = "0123456789abcdef0123456789abcdef"
    private val request = BrowserTranslationRequest(
        tabId = "tab-a",
        profileId = "profile-a",
        pageUrl = "https://example.org/article",
        pageEpoch = 4,
    )

    @Test fun acceptsOnlyCredentialFreeHttpDocuments() {
        assertTrue(BrowserTranslationPolicy.isEligibleUrl("http://example.org/"))
        assertTrue(BrowserTranslationPolicy.isEligibleUrl("https://example.org/"))
        listOf(
            "", "about:blank", "file:///tmp/page", "javascript:alert(1)",
            "https://user@example.org/", "https:///missing-host",
        ).forEach { assertFalse(it, BrowserTranslationPolicy.isEligibleUrl(it)) }
    }

    @Test fun rejectsCallbacksForChangedTabProfileNavigationOrMode() {
        fun current(
            tab: String = "tab-a",
            profile: String = "profile-a",
            url: String = request.pageUrl,
            epoch: Int = 4,
            active: Boolean = true,
            private: Boolean = false,
            loading: Boolean = false,
        ) = BrowserTranslationPolicy.isCurrent(
            request, tab, profile, url, epoch, active, private, loading,
        )

        assertTrue(current())
        assertFalse(current(tab = "tab-b"))
        assertFalse(current(profile = "profile-b"))
        assertFalse(current(url = "https://example.org/next"))
        assertFalse(current(epoch = 5))
        assertFalse(current(active = false))
        assertFalse(current(private = true))
        assertFalse(current(loading = true))
    }

    @Test fun decodesBoundedUniqueNodesAndRequiresMatchingNonce() {
        val nodes = JSONArray()
            .put(JSONObject().put("id", "n0").put("text", "Page title"))
            .put(JSONObject().put("id", "n0").put("text", "duplicate"))
            .put(JSONObject().put("id", "bad").put("text", "ignored"))
            .put(JSONObject().put("id", "n1").put("text", "<b>plain text</b>"))
        val payload = JSONObject()
            .put("token", token)
            .put("nodes", nodes)
            .toString()
        val raw = JSONArray().put(payload).toString().removeSurrounding("[", "]")

        val snapshot = BrowserTranslationPolicy.decodeSnapshot(raw, token)

        assertNotNull(snapshot)
        assertEquals(listOf("n0", "n1"), snapshot!!.nodes.map { it.id })
        assertEquals("<b>plain text</b>", snapshot.nodes[1].text)
        assertNull(BrowserTranslationPolicy.decodeSnapshot(raw, "f".repeat(32)))
    }

    @Test fun rejectsMalformedAndOversizedPayloadData() {
        assertNull(BrowserTranslationPolicy.decodeSnapshot(null, token))
        assertNull(BrowserTranslationPolicy.decodeSnapshot("not-json", token))
        assertNull(BrowserTranslationPolicy.decodeSnapshot("null", token))

        val oversizedNode = JSONObject()
            .put("id", "n0")
            .put("text", "x".repeat(BrowserTranslationPolicy.MAX_NODE_CHARS + 1))
        val payload = JSONObject()
            .put("token", token)
            .put("nodes", JSONArray().put(oversizedNode))
            .toString()
        val raw = JSONArray().put(payload).toString().removeSurrounding("[", "]")
        assertNull(BrowserTranslationPolicy.decodeSnapshot(raw, token))
    }

    @Test fun capsDecodedNodeCountAndTotalCharacters() {
        val nodes = JSONArray()
        repeat(BrowserTranslationPolicy.MAX_NODES + 30) { index ->
            nodes.put(JSONObject()
                .put("id", "n$index")
                .put("text", "x".repeat(BrowserTranslationPolicy.MAX_NODE_CHARS)))
        }
        val payload = JSONObject().put("token", token).put("nodes", nodes).toString()
        val raw = JSONArray().put(payload).toString().removeSurrounding("[", "]")

        val snapshot = BrowserTranslationPolicy.decodeSnapshot(raw, token)

        assertNotNull(snapshot)
        assertTrue(snapshot!!.nodes.size <= BrowserTranslationPolicy.MAX_NODES)
        assertTrue(snapshot.nodes.sumOf { it.text.length } <=
            BrowserTranslationPolicy.MAX_TOTAL_CHARS)
    }

    @Test fun scriptsUseTextNodesAndClearTheNonceScopedUndoState() {
        val extract = BrowserTranslationScripts.extract(token)!!

        assertTrue(extract.contains("document.createTreeWalker"))
        assertTrue(extract.contains("NodeFilter.SHOW_TEXT"))
        assertTrue(extract.contains("input,select,textarea"))
        assertTrue(extract.contains("[contenteditable]"))
        assertTrue(extract.contains("record.node.nodeValue = translated"))
        assertTrue(extract.contains("record.node.nodeValue = record.original"))
        assertTrue(extract.contains("delete window[key]"))
        assertFalse(extract.contains("innerHTML"))
        assertFalse(extract.contains("eval("))
        assertFalse(extract.contains("fetch("))
        assertNull(BrowserTranslationScripts.extract("bad"))

        val hostileText = "</script><img src=x onerror=alert(1)>"
        val apply = BrowserTranslationPolicy.applyScript(token, mapOf("n0" to hostileText))!!
        assertTrue(apply.contains(JSONObject.quote(hostileText)))
        assertNotNull(BrowserTranslationPolicy.undoScript(token))
        assertNull(BrowserTranslationPolicy.undoScript("bad"))
    }
}
