package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadFloatingActionsTest {
    @Test
    fun addRemainsVisibleAndOnlyBrowserChangesOrder() {
        val add = DownloadFloatingAction.ADD
        val browser = DownloadFloatingAction.BROWSER
        assertEquals(listOf(add), downloadFloatingActions(false, false))
        assertEquals(listOf(add), downloadFloatingActions(false, true))
        assertEquals(listOf(browser, add), downloadFloatingActions(true, false))
        assertEquals(listOf(add, browser), downloadFloatingActions(true, true))
    }
}
