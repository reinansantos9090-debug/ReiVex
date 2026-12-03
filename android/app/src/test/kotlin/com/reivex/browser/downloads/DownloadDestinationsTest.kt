package com.reivex.browser.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadDestinationsTest {
    private val selected = "content://provider/tree/root%3ASelected"

    @Test fun restoreUsesExactPersistedReadWriteTree() {
        assertTrue(hasDownloadTreeGrant(selected, listOf(Triple(selected, true, true))))
        assertFalse(hasDownloadTreeGrant(selected, emptyList()))
        assertFalse(hasDownloadTreeGrant(selected, listOf(Triple(selected, true, false))))
        assertFalse(hasDownloadTreeGrant(selected, listOf(Triple(selected, false, true))))
        assertFalse(hasDownloadTreeGrant(selected, listOf(Triple("$selected%2Fchild", true, true))))
        assertFalse(hasDownloadTreeGrant(selected, listOf(Triple(selected.replace("provider", "other"), true, true))))
    }
}
