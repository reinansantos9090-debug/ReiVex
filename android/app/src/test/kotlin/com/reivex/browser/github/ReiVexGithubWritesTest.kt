package com.reivex.browser.github

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Real Android org.json is needed for payload construction, not the mockable SDK stubs.
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [35])
class ReiVexGithubWritesTest {
    @Test fun testsDispatchPreflightRejectsNestedAndCommentedTriggers() {
        assertTrue(GithubWriteFields.isManualWorkflow("name: build\non:\n  push:\n  workflow_dispatch:\n    inputs:\n      test:\n"))
        assertTrue(GithubWriteFields.isManualWorkflow("on: [push, workflow_dispatch] # comment\njobs:"))
        assertTrue(GithubWriteFields.isManualWorkflow("on:\n  - workflow_dispatch # comment"))
        assertFalse(GithubWriteFields.isManualWorkflow("on:\n  push:\n    tags:\n      - workflow_dispatch\n"))
        assertFalse(GithubWriteFields.isManualWorkflow("on:\n  push:\n  # workflow_dispatch:\n"))
        assertFalse(GithubWriteFields.isManualWorkflow("jobs:\n  on:\n    workflow_dispatch:"))
    }

    @Test fun writesRequireExplicitRefAndValidInputs() {
        val form = listOf("ref" to false, "inputs" to true)
        assertNull(GithubWriteFields.payload(JSONObject(), form, mapOf("inputs" to "{}")))
        assertNull(GithubWriteFields.payload(JSONObject(), form, mapOf("ref" to "a..b")))
        assertNull(GithubWriteFields.payload(JSONObject(), form, mapOf("ref" to "main", "inputs" to "{\"a\":[]}")))
        assertNull(GithubWriteFields.inputs("""{"a":true} extra"""))
        val good = GithubWriteFields.payload(JSONObject(), form, mapOf("ref" to "test", "inputs" to "{\"enabled\":true}"))
        assertEquals("test", good?.optString("ref"))
        assertTrue(good?.optJSONObject("inputs")?.optBoolean("enabled") == true)
    }

    @Test fun reviewerPayloadMustNameUsersOrTeams() {
        val form = listOf("reviewers" to true, "team_reviewers" to true)
        assertNull(GithubWriteFields.payload(JSONObject(), form, emptyMap()))
        assertNull(GithubWriteFields.payload(JSONObject(), form, mapOf("reviewers" to "test@example.com")))
        val actual = GithubWriteFields.payload(JSONObject(), form, mapOf("team_reviewers" to "mobile, android"))
        assertEquals("android", actual?.optJSONArray("team_reviewers")?.optString(1))
    }

    @Test fun previewsRemoveBearerAndDoNotForwardItToSignedHost() = runBlocking {
        val requests = mutableListOf<Request>()
        val bearer = "ghu_testsecret0000000000000"
        val mocked = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val reply = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture")
            if (request.url.host == "api.github.com") {
                reply.code(302).header("Location", "https://results-receiver.actions.githubusercontent.com/job?a=signed")
                    .body("".toResponseBody())
            } else {
                reply.code(200).body(("success\npassword=hide-me\n$bearer\n" + "x".repeat(60_000)).toResponseBody())
            }
            reply.build()
        }
        val preview = GithubApi(mocked).jobLog(GithubRepo("me", "repo"), 9, bearer)
        assertEquals(2, requests.size)
        assertEquals("Bearer $bearer", requests.first().header("Authorization"))
        assertNull(requests.last().header("Authorization"))
        assertNull(requests.last().header("X-GitHub-Api-Version"))
        assertTrue(preview.truncated)
        assertTrue(preview.text.contains("success"))
        assertFalse(preview.text.contains(bearer))
        assertFalse(preview.text.contains("hide-me"))
    }

    @Test fun logsRejectNonOfficialRedirectDestination() = runBlocking {
        val requests = mutableListOf<Request>()
        val mocked = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture")
                .code(302).header("Location", "https://results-receiver.actions.githubusercontent.com.example.org/job")
                .body("".toResponseBody()).build()
        }
        val error = runCatching { GithubApi(mocked).jobLog(GithubRepo("me", "repo"), 9, "fake-secret") }.exceptionOrNull()
        assertTrue(error is GithubFailure)
        assertEquals(1, requests.size)
        assertNull(GithubUrls.signedJobLog("https://custom.blob.core.windows.net/job?x=signed"))
        assertNull(GithubUrls.signedJobLog("https://user@results-receiver.actions.githubusercontent.com/job"))
    }
}
