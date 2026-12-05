package com.reivex.browser.downloads

import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import android.app.Application
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class TransferHostPausePolicyTest {
    @Test fun usesExactNormalizedHostNotSubdomainsPortsOrPath() {
        val mixed = request("HTTPS://Example.Test.:8443/private/path?sign=hidden#fragment")
        assertEquals("example.test", TransferHostPausePolicy.host(mixed))
        assertEquals("local.example.test", TransferHostPausePolicy.host(request("http://local.example.test/file")))
        assertEquals("192.0.2.1", TransferHostPausePolicy.host(request("https://192.0.2.1/a")))
        assertEquals("xn--bcher-kva.test", TransferHostPausePolicy.host(request("https://XN--BCHER-KVA.test/a")))
        listOf("ftp://example.test/files", "sftp://example.test/a", "https://user:password@example.test/file",
            "https://*.test/file", "https://example.test\r\n/a", "https://[::1]/file", "https:///foo").forEach {
            assertNull(it, TransferHostPausePolicy.host(request(it)))
        }
    }

    @Test fun excludesSessionExplicitHeadersAndUnprovenOrMultipathRequests() {
        val address = "https://example.test/files"
        listOf(
            request(address).apply { remove("browserProfileBound") },
            request(address).put("browserProfileBound", true),
            request(address).put("browserProfileBound", "false"),
            request(address).put("workspaceId", "secondary"),
            request(address).apply { remove("headers") },
            request(address).put("headers", JSONObject().put("Cookie", "demo=value")),
            request(address).put(DOWNLOAD_WEBDAV_SCOPE, "dav"),
            request(address).put("metalinkSources", org.json.JSONArray()),
        ).forEach { assertNull(TransferHostPausePolicy.host(it)) }
    }

    @Test fun doesNotOpenOtherQueuesOrIneligibleRowsAndNeverUsesStaleDiagnostic() {
        val rows = listOf(
            row("ok", state = "DOWNLOADING"),
            row("waiting", state = "WAITING"),
            row("saving", state = "SAVING"),
            row("paused", state = "PAUSED"),
            row("other", queueId = "other"),
            row("hidden").mutated(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY, true),
            row("stream").mutated("hls", true),
            row("dav").mutated(DOWNLOAD_WEBDAV_SOURCE, true),
            row("capture").mutated("playerCapture", JSONObject()),
            row("no-key"),
        )
        val opened = mutableListOf<String>()
        val choices = TransferHostPausePolicy.choices(rows, "mine", openRequest = {
            opened += it.id
            if (it.id == "no-key") error("unable to unseal")
            request("https://new.example.test/${it.id}?signature=private")
        })
        assertEquals(listOf("ok", "waiting", "no-key"), opened)
        assertEquals("new.example.test", choices.single().host)
        assertEquals(listOf("ok", "waiting"), choices.single().targets.map { it.id })
        assertFalse(choices.toString().contains("private"))
        assertFalse(choices.toString().contains("old.example.test"))
    }

    @Test fun guardRequiresSameQueueIdGenerationSealedOriginAndPausableState() {
        val initial = row("first")
        val target = TransferHostPausePolicy.choices(listOf(initial), "mine", { request("https://test.example/a") })
            .single().targets.single()
        assertTrue(TransferHostPausePolicy.stillMatches(initial.json, "mine", target))
        assertTrue(TransferHostPausePolicy.stillMatches(initial.mutated("state", "VERIFYING").json, "mine", target))
        listOf(
            initial.mutated("state", "SAVING"),
            initial.mutated("id", "second"),
            initial.mutated("generation", 2),
            initial.mutated("secret", "rebound"),
            initial.mutated(DOWNLOAD_QUEUE_GROUP_ID, "another"),
            initial.mutated("adaptiveDash", true),
        ).forEach { assertFalse(TransferHostPausePolicy.stillMatches(it.json, "mine", target)) }
        assertFalse(TransferHostPausePolicy.stillMatches(initial.json, "another", target))
    }

    @Test fun reportsOnlyConfirmedPausesAndDoesNotRetryOrTouchOtherIds() {
        val targets = listOf("changed", "unavailable", "failed").map { TransferHostPauseTarget(it, 1L, "sealed") }
        val called = mutableListOf<String>()
        val result = performTransferHostPause("mine", targets + targets.first()) { queue, row ->
            assertEquals("mine", queue)
            called += row.id
            when (row.id) {
                "failed" -> error("Storage error")
                else -> row.id == "changed"
            }
        }
        assertEquals(listOf("changed", "unavailable", "failed"), called)
        assertEquals(TransferHostPauseResult(1, 1, 1), result)
        assertThrows(CancellationException::class.java) {
            performTransferHostPause("mine", targets) { _, _ -> throw CancellationException() }
        }
    }

    private fun request(url: String) = JSONObject().put("url", url)
        .put("browserProfileBound", false).put("workspaceId", DEFAULT_BROWSER_PROFILE_ID)
        .put("headers", JSONObject())

    private fun row(id: String, state: String = "QUEUED", queueId: String = "mine") = DownloadItem(
        JSONObject().put("id", id).put("state", state).put(DOWNLOAD_QUEUE_GROUP_ID, queueId)
            .put("sourceHost", "old.example.test").put("secret", "unique sealed $id").put("generation", 1),
    )

    private fun DownloadItem.mutated(key: String, value: Any) = DownloadItem(JSONObject(json.toString()).put(key, value))
}
