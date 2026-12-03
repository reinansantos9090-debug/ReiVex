package com.reivex.browser.github

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [35])
class ReiVexGithubDashboardMetricsTest {
    private val public = JSONObject()
        .put("full_name", "Owner/Project").put("private", false).put("visibility", "public")
        .put("open_issues_count", 99)
    private fun search(count: Int, incomplete: Boolean = false) =
        JSONObject().put("total_count", count).put("incomplete_results", incomplete)

    @Test fun requestsNothingBeforeRefreshThenUsesThreeCallsWithSeparateCounts() = runBlocking {
        val requests = mutableListOf<HttpUrl>()
        val source = GithubPublicCountsSource(fetchPublicJson = { url ->
            requests += url
            when (requests.size) {
                1 -> public
                2 -> search(2)
                else -> search(7)
            }
        }, now = { 123L })

        assertTrue(requests.isEmpty())
        val snapshot = source.fetch(GithubRepo("owner", "project"))
        assertEquals(3, requests.size)
        assertTrue(requests.all(GithubUrls::isApi))
        assertEquals(listOf("repos", "owner", "project"), requests[0].pathSegments)
        assertEquals("repo:Owner/Project is:open is:pr", requests[1].queryParameter("q"))
        assertEquals("repo:Owner/Project is:open is:issue", requests[2].queryParameter("q"))
        assertEquals(listOf("1", "1"), requests.drop(1).map { it.queryParameter("per_page") })
        assertEquals(GithubPublicCounts(GithubRepo("Owner", "Project"), 2, 7, 123L), snapshot)
    }

    @Test fun refusesNonPublicAndMismatchedRepositoriesBeforeSearching() = runBlocking {
        for (metadata in listOf(
            JSONObject(public.toString()).put("visibility", "internal"),
            JSONObject(public.toString()).put("private", true),
            JSONObject(public.toString()).put("full_name", "Other/Project"),
        )) {
            var requests = 0
            val source = GithubPublicCountsSource(fetchPublicJson = { requests++; metadata })
            val failure = runCatching { source.fetch(GithubRepo("owner", "project")) }.exceptionOrNull()
            assertTrue(failure is GithubFailure)
            assertEquals(1, requests)
        }
    }

    @Test fun incompleteSecondCountDoesNotPublishPartialSnapshot() = runBlocking {
        var requests = 0
        val source = GithubPublicCountsSource(fetchPublicJson = {
            when (++requests) {
                1 -> public
                2 -> search(8)
                else -> search(7, incomplete = true)
            }
        })
        assertTrue(runCatching { source.fetch(GithubRepo("owner", "project")) }.exceptionOrNull() is GithubFailure)
        assertEquals(3, requests)
    }

    @Test fun offlineSnapshotRoundTripsWithItsSourceAndTimestamp() {
        val snapshot = GithubPublicCounts(GithubRepo("owner", "project"), 0, 9, 2000L)
        assertEquals(snapshot, GithubPublicCounts.decode(snapshot.encode()))
        assertNull(GithubPublicCounts.decode(snapshot.copy(checkedAtMillis = 0).encode()))
        assertNull(GithubPublicCounts.decode(snapshot.copy(openIssues = -1).encode()))
        assertNull(GithubPublicCounts.decode(snapshot.copy(repository = GithubRepo("owner", "..")).encode()))
        assertNull(GithubPublicCounts.decode("{corrupt"))
    }
}
