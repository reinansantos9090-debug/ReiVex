package com.reivex.browser.integration

import com.reivex.browser.downloads.DownloadHttp
import java.net.URI
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class ProfileDownloadWireTest {
    private data class Seen(val path: String, val cookie: String?, val auth: String?)
    private fun record(request: TransferRequest, seen: LinkedBlockingQueue<Seen>) {
        seen.add(Seen(request.path, request.header("Cookie"), request.header("Authorization")))
    }

    @Test fun profileSourceAppliesItsCookiesAfterEveryRedirectButNeverLeaksAuthorization() {
        val source = TransferLoopbackFixture()
        val other = TransferLoopbackFixture()
        val seen = LinkedBlockingQueue<Seen>()
        val requested = mutableListOf<String>()
        try {
            source.start { r ->
                record(r, seen)
                TransferReply("302 Found", mapOf("Location" to if (r.path == "/start") "/same" else other.origin + "/other"))
            }
            other.start { r -> record(r, seen); TransferReply(body = byteArrayOf(1, 2)) }
            val headers = mapOf("Cookie" to "session=must-not-be-sent", "Authorization" to "Bearer fixture-work")
            val workSession: (String) -> String? = { url ->
                val path = URI(url).path
                requested += path
                "session=work-" + path.removePrefix("/")
            }
            // This closure represents only the explicitly attached profile.
            val c = DownloadHttp.connect(source.origin + "/start", headers, offset = 0L, validator = null,
                redirectCookieProvider = workSession, browserProfileBound = true)
            try {
                assertEquals(200, c.responseCode)
                assertArrayEquals(byteArrayOf(1, 2), c.inputStream.use { it.readBytes() })
            } finally { c.disconnect() }
            assertEquals(listOf("/start", "/same", "/other"), requested)
            assertEquals(Seen("/start", "session=work-start", "Bearer fixture-work"), seen.poll(1, TimeUnit.SECONDS))
            assertEquals(Seen("/same", "session=work-same", "Bearer fixture-work"), seen.poll(1, TimeUnit.SECONDS))
            assertEquals(Seen("/other", "session=work-other", null), seen.poll(1, TimeUnit.SECONDS))
        } finally {
            source.close()
            other.close()
        }
    }

    @Test fun absentProfileCookieNeverReplaysAnotherProfilesHeaderAndLegacyIsUnchanged() {
        val server = TransferLoopbackFixture()
        val seen = LinkedBlockingQueue<Seen>()
        try {
            server.start { r -> record(r, seen); TransferReply(body = byteArrayOf(1, 2)) }
            val url = server.origin + "/file"
            val explicit = mapOf("Cookie" to "session=explicit")
            fun take(bound: Boolean, provider: (String) -> String?) {
                val c = DownloadHttp.connect(url, explicit, offset = 0L, validator = null,
                    redirectCookieProvider = provider, browserProfileBound = bound)
                try { assertEquals(200, c.responseCode); c.inputStream.close() } finally { c.disconnect() }
            }
            take(true) { null }
            assertEquals(Seen("/file", null, null), seen.poll(1, TimeUnit.SECONDS))
            take(false) { "session=legacy-global-value-must-not-overwrite" }
            assertEquals("session=explicit", seen.poll(1, TimeUnit.SECONDS)?.cookie)
        } finally {
            server.close()
        }
    }
}
