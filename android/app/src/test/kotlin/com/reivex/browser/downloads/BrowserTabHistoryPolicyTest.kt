package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserTabHistoryPolicyTest {
    private val items = listOf(
        BrowserTabHistoryItem(0, "https://a.example/start?token=x", "Start\u0000 page"),
        BrowserTabHistoryItem(1, "https://b.example/path?q=secret", "Middle"),
        BrowserTabHistoryItem(2, "http://a.example/final#fragment", "Current"),
    )

    @Test fun backAndForwardListAreBoundedAndShowOnlyTitleAndOrigin() {
        val back = BrowserTabHistoryPolicy.entries(items, 2, BrowserTabHistoryDirection.BACK)
        assertEquals(listOf("Middle", "Start page"), back.map { it.title })
        assertEquals("https://b.example", back.first().origin)
        val forward = BrowserTabHistoryPolicy.entries(items, 0, BrowserTabHistoryDirection.FORWARD)
        assertEquals("http://a.example", forward.last().origin)
        assertEquals(0, BrowserTabHistoryPolicy.entries(items, 0, BrowserTabHistoryDirection.BACK).size)
    }

    @Test fun onlyUnchangedTargetAndCurrentIndexCanResolve() {
        val entry = BrowserTabHistoryPolicy.entries(items, 2, BrowserTabHistoryDirection.BACK).first()
        assertEquals(-1, BrowserTabHistoryPolicy.resolve(entry, items, 2))
        assertNull(BrowserTabHistoryPolicy.resolve(entry, items, 1))
        assertNull(BrowserTabHistoryPolicy.resolve(entry, items.mapIndexed { i, item ->
            if (i == entry.index) item.copy(url = "https://changed.example/") else item
        }, 2))
        assertNull(BrowserTabHistoryPolicy.resolve(entry, items.mapIndexed { i, item ->
            if (i == entry.index) item.copy(title = "Changed") else item
        }, 2))
    }

    @Test fun httpsPriorityOmitsHttpAndUrlStyleTitlesNeverExposeQueries() {
        val eligible = BrowserTabHistoryPolicy.entries(items, 0, BrowserTabHistoryDirection.FORWARD, httpsOnly = true)
        assertEquals(listOf("https://b.example"), eligible.map { it.origin })
        val rawTitle = items.toMutableList().apply { this[1] = this[1].copy(title = this[1].url) }
        val row = BrowserTabHistoryPolicy.entries(rawTitle, 2, BrowserTabHistoryDirection.BACK).first()
        assertEquals("https://b.example", row.title)
    }

    @Test fun historyRowsAreCappedAndRejectTargetsFromWrongDirection() {
        val many = (0..80).map { index ->
            BrowserTabHistoryItem(index, "https://site.example/$index?private=value", "Title $index")
        }
        val back = BrowserTabHistoryPolicy.entries(many, 80, BrowserTabHistoryDirection.BACK)
        assertEquals(BrowserTabHistoryPolicy.MAX_ENTRIES_PER_DIRECTION, back.size)
        assertEquals(79, back.first().index)
        assertNull(BrowserTabHistoryPolicy.resolve(back.first(), many, 10))
    }
}
