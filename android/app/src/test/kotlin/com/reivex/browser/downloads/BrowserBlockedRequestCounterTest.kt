package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserBlockedRequestCounterTest {
    @Test fun navigationResetsCountAndRejectsLateEventsFromPreviousLoad() {
        val counter = BrowserBlockedRequestCounter()
        counter.activate("tab-a")
        val firstLoad = counter.beginLoad("tab-a")!!
        assertTrue(counter.record(firstLoad, blocked = true))
        assertEquals(1, counter.count(firstLoad))

        val nextLoad = counter.beginLoad("tab-a")!!
        assertEquals(0, counter.count(nextLoad))
        assertFalse(counter.record(firstLoad, blocked = true))
        assertEquals(0, counter.count(nextLoad))
    }

    @Test fun tabSwitchRejectsLateEventsAndKeepsCountsIsolatedPerPage() {
        val counter = BrowserBlockedRequestCounter()
        counter.activate("tab-a")
        val a = counter.beginLoad("tab-a")!!
        assertTrue(counter.record(a, blocked = true))

        counter.activate("tab-b")
        assertEquals(0, counter.count(a))
        assertFalse(counter.record(a, blocked = true))
        val b = counter.beginLoad("tab-b")!!
        assertTrue(counter.record(b, blocked = true))
        assertEquals(1, counter.count(b))

        counter.activate("tab-a")
        assertEquals(1, counter.count(a))
        assertEquals(0, counter.count(b))
    }

    @Test fun privateActivationHasNoTokenOrCounterPath() {
        val counter = BrowserBlockedRequestCounter()
        counter.activate("private-tab", privateMode = true)
        assertNull(counter.beginLoad("private-tab"))
        assertNull(counter.beginLoad("private-tab", privateMode = true))
        assertFalse(counter.record(null, blocked = true))
        assertEquals(0, counter.count(null))

        counter.activate("normal-tab")
        val normal = counter.beginLoad("normal-tab")!!
        assertTrue(counter.record(normal, blocked = true))
        counter.activate(null)
        assertFalse(counter.record(normal, blocked = true))
        assertEquals(0, counter.count(normal))
    }

    @Test fun allowedDecisionsAreIgnoredAndCountSaturatesAtConfiguredLimit() {
        val counter = BrowserBlockedRequestCounter(countLimit = Int.MAX_VALUE)
        counter.activate("tab")
        val token = counter.beginLoad("tab")!!
        assertFalse(counter.record(token, blocked = false))
        assertEquals(0, counter.count(token))

        val capped = BrowserBlockedRequestCounter(countLimit = 2)
        capped.activate("tab")
        val cappedToken = capped.beginLoad("tab")!!
        assertTrue(capped.record(cappedToken, blocked = true))
        assertTrue(capped.record(cappedToken, blocked = true))
        assertEquals(2, capped.count(cappedToken))
        assertFalse(capped.record(cappedToken, blocked = true))
        assertEquals(2, capped.count(cappedToken))
    }

    @Test fun closedTabCallbacksAreDiscarded() {
        val counter = BrowserBlockedRequestCounter()
        counter.activate("tab")
        val token = counter.beginLoad("tab")!!
        counter.forgetTab("tab")
        assertEquals(0, counter.count(token))
        assertFalse(counter.record(token, blocked = true))
    }
}
