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
        assertTrue(PrivateBrowserHttpPolicy.shouldReportMainFrameError(
            true, 404, "http://example.test/missing"
        ))
        assertFalse(PrivateBrowserHttpPolicy.shouldReportMainFrameError(true, 404, "file:///test"))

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
    @Test fun approvalIsForExactHttpOriginAndDoesNotReplayFormsOrInterceptVideoResources() {
        val policy = PrivateBrowserHttpPolicy
        val url = "http://EXAMPLE.test:80/watch"
        assertEquals("http://example.test", policy.cleartextOrigin(url))
        assertTrue(policy.needsConfirmation(url, null, true, "GET"))
        assertFalse(policy.needsConfirmation(url, "http://example.test", true, "GET"))
        assertTrue(policy.needsConfirmation(url, "http://example.test:8080", true, "GET"))
        assertTrue(policy.needsConfirmation("http://other.test", "http://example.test", true, "GET"))
        assertFalse(policy.needsConfirmation("https://example.test", null, true, "GET"))
        assertFalse(policy.needsConfirmation(url, null, true, "POST"))
        assertFalse(policy.needsConfirmation("http://example.test/video.mp4", null, false, "GET"))
        assertEquals("https://EXAMPLE.test/watch?q=a%2Fb#start",
            policy.preferredHttps("$url?q=a%2Fb#start"))
        assertNull(policy.preferredHttps("http://user:secret@example.test"))
    }

    @Test fun committedHttpVideoPageCanBeVisibleWithoutEverShowingAsSecure() {
        val url = "http://example.test/video.mp4"
        val started = PrivateBrowserNavigationState().mainFrameStarted()
        assertFalse(started.hasVisibleDocument)
        val loaded = started.pageCommitted(url)
        assertTrue(loaded.currentNavigationCommitted)
        assertTrue(loaded.showsHttpFor(home = false))
        assertFalse(loaded.showsHttpFor(home = true))
        assertFalse(loaded.showsHttpsFor(url, home = false))
        val upgraded = loaded.mainFrameStarted().pageCommitted("https://example.test/video.mp4")
        assertFalse(upgraded.showsHttpFor(home = false))
        assertTrue(upgraded.showsHttpsFor("https://example.test/video.mp4", home = false))
    }
}
