package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserWorkspaceSearchSessionTest {
    private val session = BrowserWorkspaceSearchSession("profile-a")
    private val url = "https://example.test/revista/caf%C3%A9"
    private val tab = WorkspaceTabSearchInput("t", "Café", url)
    private val link = WorkspaceLinkSearchInput("Café", url)
    private val page = WorkspaceOfflineSearchInput("offline-id", "Café", url)
    private val sources = BrowserWorkspaceSearchSession.Sources("profile-a", listOf(link), listOf(link), listOf(page))

    @Test fun categoriesStayInOrderAndDeduplicateOnlyWithinEachSource() {
        val results = session.search("revista cafe", listOf(tab, tab), sources.copy(
            favorites = listOf(link, link), recents = listOf(link, link), offlinePages = listOf(page, page),
        ))

        assertEquals(BrowserWorkspaceSearchSource.entries, results.map { it.source })
        assertEquals(listOf(
            BrowserWorkspaceSearchTarget.ExistingTab("t"),
            BrowserWorkspaceSearchTarget.Favorite(url),
            BrowserWorkspaceSearchTarget.Recent(url),
            BrowserWorkspaceSearchTarget.OfflinePage("offline-id"),
        ), results.flatMap { section -> section.results.map { it.target } })
    }

    @Test fun searchAndSelectionRequireTheirOwnNormalProfile() {
        assertTrue(session.search("cafe", listOf(tab), sources.copy(profile = "profile-b")).isEmpty())
        assertTrue(session.isCurrent("profile-a", "profile-a", privateMode = false))
        assertFalse(session.isCurrent("profile-a", "profile-a", privateMode = true))
        assertFalse(session.isCurrent("profile-a", "profile-b", privateMode = false))
        assertFalse(session.isCurrent("profile-b", "profile-b", privateMode = false))
        assertFalse(session.isCurrent("profile-a", null, privateMode = false))
    }

    @Test fun boundedResultsStillShowEachCategory() {
        val manyTabs = List(700) { tab.copy(id = "tab-$it") }
        val results = session.search("cafe", manyTabs, sources)
        assertEquals(40, results.sumOf { it.results.size })
        assertEquals(listOf(37, 1, 1, 1), results.map { it.results.size })
        assertTrue(session.search("  ", manyTabs, sources).isEmpty())
        assertTrue(session.search("beyond scan limit", manyTabs.take(500) +
            tab.copy(id = "extra", title = "Beyond scan limit"), sources).isEmpty())
    }

    @Test fun nonWebDestinationsAreExcludedAndLegacyArchivesStayLocal() {
        val legacy = page.copy(site = "example.test")
        val nonWebLinks = listOf("tel:123", "intent://example.test", "file:///example.test",
            "https://login@example.test").map { WorkspaceLinkSearchInput("Café", it) }
        val results = session.search("cafe", listOf(tab.copy(url = "mailto:a@example.test")),
            sources.copy(favorites = nonWebLinks, recents = nonWebLinks, offlinePages = listOf(legacy)))

        assertEquals(BrowserWorkspaceSearchTarget.OfflinePage("offline-id"),
            results.single().results.single().target)
    }
}
