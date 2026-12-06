package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GeneratedBlobNavigationGateTest {
    private val page = "https://example.com/files"
    private val epoch = 5L

    @Test fun onlyConventionalHttpsSerializationIsAnticipated() {
        assertEquals("https://example.com/", GeneratedBlobDownloadPolicy.browserCommitUrl("HTTPS://Example.COM:443"))
        assertEquals("https://example.com:8443/?x=%2F", GeneratedBlobDownloadPolicy.browserCommitUrl("https://example.com:8443?x=%2F"))
        assertEquals("https://example.com/a/../b", GeneratedBlobDownloadPolicy.browserCommitUrl("https://example.com/a/../b"))
        for (raw in listOf("http://example.com", "https://example.com/#doc", "https://name@example.com", "https://example.com:000443")) {
            assertNull(GeneratedBlobDownloadPolicy.browserCommitUrl(raw))
        }
    }

    @Test fun signalsMayArriveInDifferentOrdersButBothAreNecessary() {
        for (pageStartsFirst in listOf(true, false)) {
            val gate = GeneratedBlobNavigationGate(page, epoch)
            val identity = Any()
            if (pageStartsFirst) assertTrue(gate.pageStarted(page, epoch))
            assertTrue(gate.navigationStarted(identity, page, true))
            assertNull(gate.committed(page, epoch))
            assertTrue(gate.navigationCompleted(identity, page, true))
            if (!pageStartsFirst) {
                assertNull(gate.committed(page, epoch))
                assertTrue(gate.pageStarted(page, epoch))
            }
            val commit = gate.committed(page, epoch)
            assertNotNull(commit)
            assertSame(commit, gate.committed(page, epoch))
            assertNull(gate.committed(page, epoch + 1))
            assertNull(gate.committed("$page#fragment", epoch))
        }
    }

    @Test fun unsolicitedNonCommitAndReplacementCannotBorrowPreparation() {
        val direct = Any()
        for ((identity, url, success) in listOf(Triple(Any(), page, true),
            Triple(direct, "$page/elsewhere", true), Triple(direct, page, false))) {
            val gate = GeneratedBlobNavigationGate(page, epoch)
            gate.navigationStarted(direct, page, true)
            gate.pageStarted(page, epoch)
            assertFalse(gate.navigationCompleted(identity, url, success))
            assertNull(gate.committed(page, epoch))
        }
        val unsolicited = GeneratedBlobNavigationGate(page, epoch)
        assertFalse(unsolicited.navigationStarted(direct, page, false))
        assertNull(unsolicited.committed(page, epoch))
    }

    @Test fun redirectAndSameUrlSecondNavigationRevokeExistingGrant() {
        val identity = Any()
        for (redirected in listOf(true, false)) {
            val gate = GeneratedBlobNavigationGate(page, epoch)
            gate.navigationStarted(identity, page, true)
            gate.pageStarted(page, epoch)
            gate.navigationCompleted(identity, page, true)
            assertNotNull(gate.committed(page, epoch))
            if (redirected) gate.revoke()
            else assertFalse(gate.navigationStarted(Any(), page, true))
            assertNull(gate.committed(page, epoch))
        }
    }

    @Test fun secondLegacyPageStartOrStaleEpochCannotKeepGrant() {
        val gate = GeneratedBlobNavigationGate(page, epoch)
        assertTrue(gate.pageStarted(page, epoch))
        assertFalse(gate.pageStarted(page, epoch + 1))
        assertFalse(gate.navigationStarted(Any(), page, true))
        assertNull(gate.committed(page, epoch))
    }
}
