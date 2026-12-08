package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class GeneratedBlobRetirementTest {
    private class Registration(val view: Int, val sink: String)

    @Test fun revokeNeverCallsTheProviderInlineAndCleanupTargetsOnlyTheRetiredSink() {
        val posted = ArrayDeque<() -> Unit>()
        val cleaned = ArrayList<String>()
        val retirement = GeneratedBlobRetirement<Registration>({ posted.addLast(it) }) { cleaned += it.sink }
        val first = Registration(1, "sink1")
        val replacement = Registration(1, "sink2")
        retirement.retire(first)
        retirement.retire(first)
        assertEquals(emptyList<String>(), cleaned)
        assertEquals(1, posted.size)
        val cleanup = posted.removeFirst()
        cleanup()
        cleanup()
        assertEquals(listOf("sink1"), cleaned)
        retirement.retire(replacement)
        posted.removeFirst()()
        assertEquals(listOf("sink1", "sink2"), cleaned)
    }

    @Test fun destroyingAViewDropsItsQueuedCallsWithoutDroppingAnotherView() {
        val posted = ArrayDeque<() -> Unit>()
        val cleaned = ArrayList<String>()
        val retirement = GeneratedBlobRetirement<Registration>({ posted.addLast(it) }) { cleaned += it.sink }
        retirement.retire(Registration(1, "destroyed"))
        retirement.retire(Registration(2, "still live"))
        retirement.forget { it.view == 1 }
        assertEquals(1, retirement.size)
        while (posted.isNotEmpty()) posted.removeFirst()()
        assertEquals(listOf("still live"), cleaned)
        assertEquals(0, retirement.size)
    }
}
