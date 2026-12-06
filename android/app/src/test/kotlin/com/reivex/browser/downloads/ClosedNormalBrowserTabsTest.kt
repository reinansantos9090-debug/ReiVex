package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClosedNormalBrowserTabsTest {
    @Test fun reopeningAnEntryKeepsItsExplicitTabDisplayOverride() {
        val history = ClosedNormalBrowserTabs()
        history.record("https://example.com/a", null, false, desktop = true, desktopOverride = true)
        val entry = history.snapshot(privateSession = false).single()
        assertTrue(history.reopen(entry.id, privateSession = false) { state ->
            assertEquals(true, state.desktopOverride)
            true
        })
        assertFalse(history.hasEntries)
    }

    @Test fun chooserSnapshotIsNewestFirstAndCappedAtFive() {
        val closed = ClosedNormalBrowserTabs()
        (1..7).forEach { closed.record("https://example.com/$it", null, false, it % 2 == 0) }

        val entries = closed.snapshot(privateSession = false)

        assertEquals(5, entries.size)
        assertEquals((7 downTo 3).map { "https://example.com/$it" }, entries.map { it.state.address })
        assertEquals(listOf(false, true, false, true, false), entries.map { it.state.desktop })
        assertEquals(5, entries.map { it.id }.distinct().size)
    }

    @Test fun selectedEntryIsConsumedOnlyAfterItsOpenCallbackSucceeds() {
        val closed = ClosedNormalBrowserTabs()
        closed.record("https://example.com/older", null, false, false)
        closed.record("https://example.com/newer", null, false, true)
        val older = closed.snapshot(false).last()
        var attempted: BrowserNormalTabState? = null

        assertFalse(closed.reopen(older.id, false) { attempted = it; false })
        assertEquals("https://example.com/older", attempted?.address)
        assertEquals(listOf("https://example.com/newer", "https://example.com/older"),
            closed.snapshot(false).map { it.state.address })

        assertTrue(closed.reopen(older.id, false) { attempted = it; true })
        assertEquals(listOf("https://example.com/newer"), closed.snapshot(false).map { it.state.address })
        assertFalse(closed.reopen(older.id, false) { true })
    }

    @Test fun duplicateAddressesRemainIndividuallySelectableByEntryId() {
        val closed = ClosedNormalBrowserTabs()
        val address = "https://example.com/same"
        closed.record(address, null, false, false)
        closed.record(address, null, false, false)
        val entries = closed.snapshot(false)

        assertEquals(2, entries.map { it.id }.distinct().size)
        assertTrue(closed.reopen(entries.last().id, false) { true })
        assertEquals(listOf(entries.first().id), closed.snapshot(false).map { it.id })
    }

    @Test fun privateSessionCannotSeeOrConsumeNormalClosedTabs() {
        val closed = ClosedNormalBrowserTabs()
        closed.record("https://example.com/docs", null, false, true)
        var opened = false

        assertTrue(closed.snapshot(privateSession = true).isEmpty())
        assertFalse(closed.reopen(closed.snapshot(false).single().id, true) { opened = true; true })
        closed.reopen(privateSession = true) { opened = true; true }
        assertFalse(opened)
        assertTrue(closed.hasEntries)
    }

    @Test fun activityOwnedListStartsEmptyAfterProfileSwitchRecreation() {
        val firstProfileActivity = ClosedNormalBrowserTabs()
        firstProfileActivity.record("https://example.com/profile-one", null, false, false)

        // DownloadBrowserActivity.selectBrowserProfile calls recreate(); its Activity property is new.
        val secondProfileActivity = ClosedNormalBrowserTabs()

        assertEquals(listOf("https://example.com/profile-one"),
            firstProfileActivity.snapshot(false).map { it.state.address })
        assertTrue(secondProfileActivity.snapshot(false).isEmpty())
    }

    @Test fun existingQuickReopenStillConsumesOnlyAfterSuccessfulOpen() {
        val closed = ClosedNormalBrowserTabs()
        closed.record("https://example.com/one", null, false, false)
        closed.record("https://example.com/two", null, false, true)
        val opened = mutableListOf<BrowserNormalTabState>()

        closed.reopen(false) { opened += it; false }
        assertEquals("https://example.com/two", closed.snapshot(false).first().state.address)
        closed.reopen(false) { opened += it; true }
        assertEquals("https://example.com/two", opened.last().address)
        assertEquals("https://example.com/one", closed.snapshot(false).single().state.address)
    }

    @Test fun rejectedSensitiveRoutesAndHeaderBearingTabsNeverEnterChooser() {
        val closed = ClosedNormalBrowserTabs()
        closed.record("https://example.com/private?token=secret", null, false, false)
        closed.record("https://example.com/session", null, true, false)
        closed.record("https://example.com/public", null, false, false)

        assertEquals(listOf("https://example.com/public"), closed.snapshot(false).map { it.state.address })
    }
}
