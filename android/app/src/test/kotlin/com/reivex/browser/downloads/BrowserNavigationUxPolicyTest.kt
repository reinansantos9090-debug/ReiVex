package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserNavigationUxPolicyTest {
    @Test fun homeAcceptsOnlyExplicitValidatedHttps() {
        assertEquals("https://example.com/home", BrowserNavigationUxPolicy.homePage(" https://example.com/home "))
        listOf("example.com", "http://example.com", "https://user@example.com", "https://example.com/home?secret=x", "https://example.com/#secret", "hello world").forEach {
            assertNull(BrowserNavigationUxPolicy.homePage(it))
        }
    }

    @Test fun longPressRejectsAnythingOtherThanActualHttpUrls() {
        assertEquals("http://example.com/file", BrowserNavigationUxPolicy.linkTarget("http://example.com/file"))
        listOf("example.com", "javascript:alert(1)", "file:///docs/a", "intent://share", "https://user@example.com").forEach {
            assertNull(BrowserNavigationUxPolicy.linkTarget(it))
        }
    }

    @Test fun desktopModeUsesActualChromeVersionAndMobileCanBeRestored() {
        val mobile = "Mozilla/5.0 (Linux; Android 16; Device; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/141.0.0.0 Mobile Safari/537.36"
        assertFalse(BrowserNavigationUxPolicy.mobileUserAgent(mobile).contains("; wv"))
        val desktop = BrowserNavigationUxPolicy.desktopUserAgent(mobile)!!
        assertTrue(desktop.contains("Chrome/141.0.0.0"))
        assertFalse(desktop.contains("Mobile"))
        assertFalse(desktop.contains("Android"))
        assertNull(BrowserNavigationUxPolicy.desktopUserAgent("Unrecognized provider"))
    }
    @Test fun restoresDesktopChoicesWithoutReopeningSensitiveAddresses() {
        val restored = restoreNormalBrowserTabs(listOf("https://example.com/file?token=secret",
            "https://example.com/docs", "https://example.com/account#private"), "110")
        assertEquals(listOf("", "https://example.com/docs", ""), restored.map { it.address })
        assertEquals(listOf(true,true,false), restored.map { it.desktop })
        assertEquals("110", encodeDesktopFlags(restored))
        assertFalse(restoreNormalBrowserTabs(listOf("https://example.com"), null).single().desktop)
        assertFalse(restoreNormalBrowserTabs(listOf("https://example.com"), "11").single().desktop)
        assertFalse(restoreNormalBrowserTabs(listOf("https://example.com"), "x").single().desktop)
    }

    @Test fun triStateDesktopFlagsKeepProfileDefaultsAndLegacyExplicitTabChoices() {
        val inherited = restoreNormalBrowserTabs(listOf("https://example.com"), "d", profileDefaultDesktop = true).single()
        assertTrue(inherited.desktop)
        assertNull(inherited.desktopOverride)
        assertEquals("d", encodeDesktopFlags(listOf(inherited)))

        val legacyMobile = restoreNormalBrowserTabs(listOf("https://example.com"), "0", profileDefaultDesktop = true).single()
        assertFalse(legacyMobile.desktop)
        assertEquals(false, legacyMobile.desktopOverride)
        assertEquals("0", encodeDesktopFlags(listOf(legacyMobile)))
    }

    @Test fun onlySupportedPageTextScalesAreAccepted() {
        assertEquals(100, browserTextScale(null))
        assertEquals(100, browserTextScale("1000"))
        assertEquals(100, browserTextScale("invalid"))
        assertEquals(115, browserTextScale("115"))
        assertEquals(150, browserTextScale("150"))
    }

    @Test fun onlyCommittedNormalPagesCanBeReopened() {
        val home = "https://example.com"
        val rejected = listOf(
            null, "", "about:blank", "file:///private", "javascript:alert(1)",
            "https://user:secret@example.com/docs", "https://example.com:65536/docs",
            "https://example.com/docs?token=secret", "https://example.com/docs?q=ordinary",
            "https://example.com/docs#fragment", "https://EXAMPLE.com:443/",
            "https://example.com/docs;jsessionid=secret",
            "https://example.com/files/movie.MP4", "https://example.com/files/movie.m3u8",
            "https://example.com/files/archive%2Ezip", "https://example.com/files/app.apk",
            "https://example.com/files/file.torrent", "https://example.com/files/file.meta4",
        )
        rejected.forEach {
            assertNull(it, BrowserNavigationUxPolicy.closedNormalTabTarget(it, home, false, true))
        }
        assertNull(BrowserNavigationUxPolicy.closedNormalTabTarget("https://example.com/docs", home, true, true))
        assertEquals(
            BrowserNormalTabState("https://example.com/docs/index.html", true),
            BrowserNavigationUxPolicy.closedNormalTabTarget("https://example.com/docs/index.html", home, false, true),
        )
    }

    @Test fun reopenReturnsTheFiveMostRecentClosuresInOrderWithTheirMode() {
        val closed = ClosedNormalBrowserTabs()
        (1..6).forEach { index ->
            closed.record("https://example.com/$index", null, false, index % 2 == 0)
        }
        val reopened = mutableListOf<BrowserNormalTabState>()
        repeat(6) { closed.reopen(false) { reopened.add(it) } }

        assertEquals((6 downTo 2).map { BrowserNormalTabState("https://example.com/$it", it % 2 == 0) }, reopened)
        assertFalse(closed.hasEntries)
    }

    @Test fun twoTabsWithTheSameAddressKeepTheirOwnDisplayMode() {
        val closed = ClosedNormalBrowserTabs()
        val address = "https://example.com/docs"
        closed.record(address, null, false, true)
        closed.record(address, null, false, false)
        val reopened = mutableListOf<BrowserNormalTabState>()
        repeat(2) { closed.reopen(false) { reopened.add(it) } }

        assertEquals(listOf(BrowserNormalTabState(address, false), BrowserNormalTabState(address, true)), reopened)
    }

    @Test fun fullTabListAndFailedOpeningRetainTheLatestEntryUntilSuccess() {
        val closed = ClosedNormalBrowserTabs()
        val target = BrowserNormalTabState("https://example.com/desktop", true)
        closed.record(target.address, null, false, target.desktop)
        val open = MutableList(MAX_NORMAL_BROWSER_TABS) { BrowserNormalTabState("", false) }
        closed.reopen(false) { open.size < MAX_NORMAL_BROWSER_TABS && open.add(it) }
        assertTrue(closed.hasEntries)
        assertEquals(MAX_NORMAL_BROWSER_TABS, open.size)

        open.removeAt(open.lastIndex)
        closed.reopen(false) { false }
        assertTrue(closed.hasEntries)
        closed.reopen(false) { open.size < MAX_NORMAL_BROWSER_TABS && open.add(it) }
        assertEquals(target, open.last())
        assertEquals(MAX_NORMAL_BROWSER_TABS, open.size)
        assertFalse(closed.hasEntries)
    }

    @Test fun closingLastPageAllowsReopenAlongsideItsReplacementAndNewOwnerStartsEmpty() {
        val closed = ClosedNormalBrowserTabs()
        val lastPage = BrowserNormalTabState("https://example.com/docs", false)
        closed.record(lastPage.address, null, false, lastPage.desktop)
        val replacementHome = BrowserNormalTabState("", false)
        val open = mutableListOf(replacementHome)

        assertFalse(ClosedNormalBrowserTabs().hasEntries)
        assertTrue(closed.hasEntries)
        closed.reopen(false) { open.add(it) }
        assertEquals(listOf(replacementHome, lastPage), open)
    }

    @Test fun privateSessionCannotConsumeNormalRecovery() {
        val closed = ClosedNormalBrowserTabs()
        closed.record("https://example.com/docs", null, false, true)

        closed.reopen(true) { throw AssertionError("Private browsing must not open a normal tab") }

        assertTrue(closed.hasEntries)
    }
}
