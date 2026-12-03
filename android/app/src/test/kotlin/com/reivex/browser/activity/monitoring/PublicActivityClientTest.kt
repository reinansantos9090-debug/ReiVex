package com.reivex.browser.activity.monitoring

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [28])
class PublicActivityClientTest {
    @Test fun noSeedFloodAndBoundedNovelty() {
        assertNull(normalizedPublicRepo("https://github.com/owner/repo"))
        assertNull(normalizedPublicRepo("owner/.."))
        assertEquals("owner/repo", normalizedPublicRepo(" Owner/Repo "))
        val ids = listOf("9", "8", "7", "6")
        assertEquals(emptyList<String>(), ActivitySlice(ids, null).newIds())
        assertEquals(emptyList<String>(), ActivitySlice(ids, listOf("0")).newIds())
        assertEquals(listOf("9", "8"), ActivitySlice(ids, listOf("7", "6"), 2).newIds())
        assertTrue(ActivitySlice(ids, emptyList(), 1).newIds().isEmpty())
        assertTrue(ActivitySlice(ids, ids).newIds().isEmpty())
    }

    @Test fun requiresConfirmedPublicRepositoryAndReadsAuthoritativeIssueIds() = runBlocking {
        val requested = mutableListOf<okhttp3.Request>()
        val source = "owner/repo"
        val client = PublicActivityClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requested += request
            val body = if (request.url.encodedPath.endsWith("/issues")) {
                """[{"id":51,"title":"private test payload"},{"id":50,"pull_request":{}},{"id":49},{"id":-1}]"""
            } else {
                """{"id":7,"visibility":"public","private":false,"full_name":"Owner/Repo","default_branch":"main"}"""
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val repo = client.identify(source)
        assertEquals(PublicRepositorySnapshot(7, "main"), repo)
        assertEquals(listOf("51","49"), client.sample(source, repo, PublicActivityKind.ISSUES))
        assertEquals(2, requested.size)
        assertEquals(listOf("/repos/owner/repo", "/repos/owner/repo/issues"), requested.map { it.url.encodedPath })
        assertTrue(requested.all { it.header("Authorization") == null && it.url.host == "api.github.com" && it.url.scheme == "https" })
        assertEquals("created", requested.last().url.queryParameter("sort"))
        assertEquals("15", requested.last().url.queryParameter("per_page"))
    }

    @Test fun rejectsPrivateAndRepositoryMismatchEvenOnSuccessfulHttp() = runBlocking {
        for (fields in listOf(
            """{"visibility":"private","private":true,"full_name":"owner/repo"}""",
            """{"visibility":"public","private":false,"full_name":"other/repo"}""",
            """{"private":false,"full_name":"owner/repo"}""",
        )) {
            val client = PublicActivityClient(OkHttpClient.Builder().addInterceptor { chain ->
                val response = fields.dropLast(1) + ""","id":1,"default_branch":"main"}"""
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                    .body(response.toResponseBody("application/json".toMediaType())).build()
            }.build())
            assertTrue(runCatching { client.identify("owner/repo") }.exceptionOrNull() is PublicActivityUnavailable)
        }
    }
}
