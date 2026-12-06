package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserWorkspaceSearchTest {
    @Test fun sameUrlFromDifferentSourcesHasDistinctTypedActions() {
        val url = "https://example.com/article"
        val results = BrowserWorkspaceSearch.search(
            query = "example article",
            tabs = listOf(WorkspaceTabSearchInput("tab-7", "Article", url)),
            favorites = listOf(WorkspaceLinkSearchInput("Article", url)),
            recents = listOf(WorkspaceLinkSearchInput("Article", url)),
            offlinePages = listOf(WorkspaceOfflineSearchInput("offline-9", "Article", "example.com")),
            privateMode = false,
        )

        assertEquals(4, results.size)
        assertEquals(
            listOf(
                BrowserWorkspaceSearchTarget.ExistingTab("tab-7"),
                BrowserWorkspaceSearchTarget.Favorite(url),
                BrowserWorkspaceSearchTarget.Recent(url),
                BrowserWorkspaceSearchTarget.OfflinePage("offline-9"),
            ),
            results.map(BrowserWorkspaceSearchResult::target),
        )
        assertEquals(4, results.map { it.target.stableKey }.distinct().size)
        assertTrue(results.last().target is BrowserWorkspaceSearchTarget.OfflinePage)
    }

    @Test fun matchesAccentedTitleHostAndDecodedPathButNotQueryOrFragment() {
        val url = "https://example.com/caf%C3%A9/Guadalajara?secret=onlysecret#private-fragment"
        val tabs = listOf(WorkspaceTabSearchInput("t", "Café Guide", url))
        val foundByTitleAndPath = BrowserWorkspaceSearch.search(
            "cafe guadalajara", tabs, emptyList(), emptyList(), emptyList(), privateMode = false,
        )
        val foundByHost = BrowserWorkspaceSearch.search(
            "example.com", tabs, emptyList(), emptyList(), emptyList(), privateMode = false,
        )
        val leakedQueryMatch = BrowserWorkspaceSearch.search(
            "onlysecret", tabs, emptyList(), emptyList(), emptyList(), privateMode = false,
        )

        assertEquals(1, foundByTitleAndPath.size)
        assertEquals(1, foundByHost.size)
        assertEquals("example.com /café/Guadalajara", foundByTitleAndPath.single().address)
        assertFalse(foundByTitleAndPath.single().address.contains("secret"))
        assertTrue(leakedQueryMatch.isEmpty())
    }

    @Test fun requiresNonblankQueryAndReturnsNothingForPrivateMode() {
        val tabs = listOf(WorkspaceTabSearchInput("t", "Example", "https://example.com"))

        assertTrue(BrowserWorkspaceSearch.search(" \t ", tabs, emptyList(), emptyList(), emptyList(), false).isEmpty())
        assertTrue(BrowserWorkspaceSearch.search("example", tabs, emptyList(), emptyList(), emptyList(), true).isEmpty())
    }

    @Test fun resultCountAndSourceInputWorkAreBoundedAndOrderingIsStable() {
        val tabs = List(BrowserWorkspaceSearch.MAX_SOURCE_ITEMS + 1) { index ->
            WorkspaceTabSearchInput("tab-$index", "Matching page $index", "https://example.com/page/$index")
        }
        val favorites = List(100) { index -> WorkspaceLinkSearchInput("Matching favorite $index", "https://example.com/fav/$index") }
        val one = BrowserWorkspaceSearch.search("matching", tabs, favorites, emptyList(), emptyList(), false)
        val two = BrowserWorkspaceSearch.search("matching", tabs, favorites, emptyList(), emptyList(), false)

        assertEquals(BrowserWorkspaceSearch.MAX_RESULTS, one.size)
        assertEquals(one, two)
        assertEquals(20, one.count { it.source == BrowserWorkspaceSearchSource.TAB })
        assertEquals(20, one.count { it.source == BrowserWorkspaceSearchSource.FAVORITE })
    }

    @Test fun scansOnlyTheBoundedPrefixOfEachSource() {
        val tabs = List(BrowserWorkspaceSearch.MAX_SOURCE_ITEMS) { index ->
            WorkspaceTabSearchInput("tab-$index", "Unrelated $index", "https://example.com/other/$index")
        } + WorkspaceTabSearchInput("last", "Needle", "https://example.com/needle")

        assertTrue(BrowserWorkspaceSearch.search("needle", tabs, emptyList(), emptyList(), emptyList(), false).isEmpty())
    }

    @Test fun queryMustMatchEveryTermAcrossTitleAndHostOrPath() {
        val tabs = listOf(
            WorkspaceTabSearchInput("one", "Portal home", "https://example.com/news"),
            WorkspaceTabSearchInput("two", "Portal home", "https://other.test/about"),
        )
        val results = BrowserWorkspaceSearch.search(
            "portal example news", tabs, emptyList(), emptyList(), emptyList(), privateMode = false,
        )

        assertEquals(listOf(BrowserWorkspaceSearchTarget.ExistingTab("one")), results.map { it.target })
    }
}
