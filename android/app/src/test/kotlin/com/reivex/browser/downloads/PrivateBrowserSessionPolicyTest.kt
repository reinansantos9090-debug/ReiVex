package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

internal class PrivateBrowserSessionPolicyTest {
    @Test fun eachNewNavigationRestartsTheWatchdogUntilItCommits() {
        val first = PrivateBrowserNavigationState()
            .mainFrameStarted()
            .pageCommitted("https://example.test/one")

        assertFalse(first.shouldRunWatchdog(loading = true))

        val second = first.mainFrameStarted()
        assertTrue(second.hasVisibleDocument)
        assertTrue(second.shouldRunWatchdog(loading = true))
        assertFalse(second.currentNavigationCommitted)

        val committed = second.pageCommitted("https://example.test/two")
        assertFalse(committed.shouldRunWatchdog(loading = true))
    }

    @Test fun httpsHttpErrorMayCommitWithoutBypassingTls() {
        assertTrue(PrivateBrowserHttpPolicy.shouldReportMainFrameError(
            true, 404, "https://example.test/missing"
        ))
        assertFalse(PrivateBrowserHttpPolicy.shouldReportMainFrameError(
            false, 404, "https://example.test/image.png"
        ))
        assertFalse(PrivateBrowserHttpPolicy.shouldReportMainFrameError(
            true, 404, "http://example.test/missing"
        ))

        val errorPage = PrivateBrowserNavigationState()
            .mainFrameStarted()
            .pageCommitted("https://example.test/missing")
        assertTrue(errorPage.hasVisibleDocument)
    }

    @Test fun theOldAddressIsNotMarkedAsCommittedDuringReloadOrAfterFailure() {
        val url = "https://example.test"
        val loaded = PrivateBrowserNavigationState().pageCommitted(url)
        assertTrue(loaded.showsHttpsFor(url, home = false))
        assertFalse(loaded.showsHttpsFor(url, home = true))
        assertFalse(loaded.mainFrameStarted().showsHttpsFor(url, home = false))
        assertFalse(loaded.mainFrameFailed().showsHttpsFor(url, home = false))
        assertFalse(loaded.showsHttpsFor("https://other.example", home = false))
    }
}
