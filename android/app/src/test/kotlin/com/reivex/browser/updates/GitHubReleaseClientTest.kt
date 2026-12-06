package com.reivex.browser.updates

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [28])
class GitHubReleaseClientTest {
    private fun response(chain: Interceptor.Chain, code: Int, body: String) = Response.Builder()
        .protocol(Protocol.HTTP_1_1).code(code).message("Test response")
        .request(chain.request()).body(body.toResponseBody("application/json".toMediaType())).build()

    @Test fun scansBeyondPrereleasesAndNeverFollowsLinksOrSendsCredentials() = runBlocking {
        val requests = mutableListOf<String>()
        val client = GitHubReleaseClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.url.toString()
            assertNull(request.header("Authorization"))
            assertEquals("api.github.com", request.url.host)
            assertEquals("https", request.url.scheme)
            assertEquals("/repos/my-org/my-repo/releases", request.url.encodedPath)
            val page = request.url.queryParameter("page")
            response(chain, 200, if (page == "1") {
                (1..20).joinToString(",", "[", "]") {
                    """{"id":$it,"tag_name":"1.1.0-rc.$it","prerelease":true}"""
                }
            } else {
                """[{"id":21,"tag_name":"1.0.0","html_url":"http://untrusted.invalid","assets":[{"name":"a.apk","size":100}]},{"id":22,"tag_name":"1.9.0","draft":true}]"""
            })
        }.build())
        val releases = client.list(ReleaseSource("test", "Repo", "my-org/my-repo"))
        assertEquals(2, requests.size)
        assertEquals(listOf("1.0.0"), releases.map { it.tag })
        assertEquals(listOf(ReleaseAsset("a.apk", 100)), releases.single().assets)
    }

    @Test fun mapsHttpErrorsWithoutTreatingPrivateRepositoryAsPublic() = runBlocking {
        val failing = GitHubReleaseClient(OkHttpClient.Builder().addInterceptor {
            response(it, 404, "{}")
        }.build())
        val error = runCatching { failing.list(ReleaseSource("test", "Repo", "my-org/my-repo")) }.exceptionOrNull()
        val result = GitHubReleaseClient.failure(error as Exception)
        assertFalse(result.retryable)
        assertTrue(result.messageForUser.contains("não público"))
    }
}
