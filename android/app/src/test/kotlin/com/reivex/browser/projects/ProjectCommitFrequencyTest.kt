package com.reivex.browser.projects

import com.reivex.browser.github.GithubApi
import com.reivex.browser.github.GithubRepo
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class ProjectCommitFrequencyTest {
    @Test fun makesOneAnonymousRequestAndMarksAdditionalPagesAsPartial() = runBlocking {
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests++
            assertEquals("api.github.com", request.url.host)
            assertEquals("/repos/owner/repo/commits", request.url.encodedPath)
            assertEquals("100", request.url.queryParameter("per_page"))
            assertEquals("2026-11-27T00:00:00Z", request.url.queryParameter("since"))
            assertEquals("2026-12-03T12:00:00Z", request.url.queryParameter("until"))
            assertNull(request.url.queryParameter("sha"))
            assertNull(request.header("Authorization"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("Link", "<${request.url.newBuilder().addQueryParameter("page", "2").build()}>; rel=\"next\"")
                .body("""[
                    {"sha":"${"a".repeat(40)}","commit":{"committer":{"date":"2026-12-03T01:01:00Z"}}},
                    {"sha":"${"b".repeat(40)}","commit":{"committer":{"date":"2026-11-27T00:00:00Z"}}}
                ]""".toResponseBody()).build()
        }
        val result = ProjectCommitFrequencySource(GithubApi(client), now = { 1796299200000L })
            .read(GithubRepo("owner", "repo"), ProjectCommitPeriod.WEEK)
        assertEquals(1, requests)
        assertTrue(result.partial)
        assertEquals(listOf(1, 0, 0, 0, 0, 0, 1), result.days.map { it.count })
    }

    @Test fun boundsThirtyCalendarDaysAndDoesNotTreatMalformedRowsAsComplete() {
        val window = ProjectCommitWindow.create(ProjectCommitPeriod.MONTH, 1796299200000L)
        assertEquals("2026-11-04T00:00:00Z", window.since)
        val first = "a".repeat(40)
        val rows = org.json.JSONArray("""[
             {"sha":"$first","commit":{"committer":{"date":"2026-11-04T00:00:00Z"}}},
             {"sha":"$first","commit":{"committer":{"date":"2026-11-04T00:00:00Z"}}},
             {"sha":"${"b".repeat(40)}","commit":{"committer":{"date":"2026-11-31T00:00:00Z"}}},
             {"sha":"${"c".repeat(40)}","commit":{"committer":{"date":"2026-12-03T13:00:00Z"}}}
        ]""")
        val summary = window.aggregate(List(rows.length(), rows::getJSONObject), nextPage = false)
        assertEquals(30, summary.days.size)
        assertEquals(1, summary.days.sumOf { it.count })
        assertTrue(summary.partial)
        assertFalse(window.aggregate(emptyList(), nextPage = false).partial)
    }
}
