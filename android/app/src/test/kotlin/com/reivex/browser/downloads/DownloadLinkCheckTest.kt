package com.reivex.browser.downloads

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadLinkCheckTest {
    @Test fun optionalOkHttpClientUsesTheSameRangeAndOriginRules() = runBlocking {
        val calls = Collections.synchronizedList(mutableListOf<Request>())
        fixture({ r -> calls += r; Reply(206, mapOf("Content-Range" to "bytes 1-1/8"), "*") }) { target ->
            fixture({ r -> calls += r; Reply(302, mapOf("Location" to target)) }) { source ->
                val c = DownloadHttp.connect(source, mapOf("Authorization" to "test", "Cookie" to "a=b"),
                    1, "\"fixture\"", end = 1, useOkHttp = true)
                try {
                    assertEquals(206, c.responseCode)
                    assertEquals("bytes 1-1/8", c.getHeaderField("Content-Range"))
                    assertEquals('*'.code, c.inputStream.read())
                } finally { c.disconnect() }
            }
        }
        assertEquals(2, calls.size)
        assertEquals("test", calls[0].header("Authorization"))
        assertNull(calls[1].header("Authorization"))
        assertNull(calls[1].header("Cookie"))
        assertEquals("bytes=1-1", calls[1].header("Range"))
    }

    @Test fun validatesOnlyOneHttpUrlWithoutInlineCredentialsOrControls() {
        assertEquals("example.test", validateLinkCheckUrl("https://example.test/video?x=y").host)
        listOf("file:///a", "https://user:pass@example.test/video", "https://example.test/\nhttps://other.test/",
            "https://example.test:65536/a", "http://example.test:0/a").forEach { input ->
            val refused = runCatching { validateLinkCheckUrl(input) }.isFailure
            assertTrue("Malformed or unsupported links must not reach transport", refused)
        }
    }

    @Test fun realHeadAndOneByteFromANonzeroOffsetWithNoCredentials() = runBlocking {
        val requests = Collections.synchronizedList(mutableListOf<List<String?>>())
        fixture({ exchange ->
            requests += listOf(exchange.method, exchange.header("Range"),
                exchange.header("Cookie"), exchange.header("Authorization"),
                exchange.header("Referer"), exchange.header("Accept-Encoding"))
            if (exchange.method == "HEAD") {
                Reply(200, mapOf("Set-Cookie" to "session=fixture", "Content-Length" to "100"))
            } else {
                Reply(206, mapOf("Content-Range" to "bytes 1-1/100"), "*")
            }
        }) { url ->
            val result = checkDownloadLink(validateLinkCheckUrl(url))
            assertEquals(200, result.headStatus)
            assertEquals(206, result.rangeStatus)
            assertEquals(100L, result.sizeBytes)
            assertEquals(LinkCheckRange.VERIFIED, result.range)
        }
        assertEquals(listOf(listOf("HEAD", null, null, null, null, "identity"),
            listOf("GET", "bytes=1-1", null, null, null, "identity")), requests.toList())
    }

    @Test fun aRangeHintDoesNotMakeAnIgnoredGetResumable() = runBlocking {
        fixture({ exchange ->
            val rangeHint = mapOf("Accept-Ranges" to "bytes")
            if (exchange.method == "HEAD") {
                Reply(200, rangeHint + ("Content-Length" to "4"))
            } else {
                Reply(200, rangeHint, "1234")
            }
        }) { url ->
            val result = checkDownloadLink(validateLinkCheckUrl(url))
            assertEquals(LinkCheckRange.IGNORED, result.range)
            assertEquals(4L, result.sizeBytes)
        }
    }

    @Test fun stopsAfterRedirectAuthOrServiceReplyEvenWithRetryAfterZero() = runBlocking {
        for (status in listOf(302, 401, 403, 429, 503)) {
            val calls = Collections.synchronizedList(mutableListOf<String>())
            fixture({ exchange ->
                calls += exchange.path
                Reply(status, mapOf("Location" to "/unexpected", "Retry-After" to "0"))
            }) { url ->
                val result = checkDownloadLink(validateLinkCheckUrl(url))
                assertEquals(status, result.headStatus)
                assertEquals(LinkCheckRange.NOT_TESTED, result.range)
                assertNull(result.rangeStatus)
            }
            assertEquals(listOf("/file"), calls.toList())
        }
    }

    @Test fun headNotSupportedFallsBackToOneRangeAndDetectsOneByteResource() = runBlocking {
        var count = 0
        val url = validateLinkCheckUrl("https://example.test")
        val result = checkDownloadLink(url) { seen, range ->
            assertEquals(url, seen)
            count++
            if (range == null) LinkCheckHeaders(405)
            else LinkCheckHeaders(416, contentRange = "bytes */1")
        }
        assertEquals(2, count)
        assertEquals(LinkCheckRange.NOT_APPLICABLE, result.range)
        assertEquals(1L, result.sizeBytes)
    }

    @Test fun cannotCertifyMismatchedOffsetLengthEncodingOrRepresentations() = runBlocking {
        val url = validateLinkCheckUrl("https://example.test")
        for (bad in listOf(
            LinkCheckHeaders(206, contentLength = "1", contentRange = "bytes 0-0/100"),
            LinkCheckHeaders(206, contentLength = "2", contentRange = "bytes 1-1/100"),
            LinkCheckHeaders(206, contentRange = "bytes 1-1/100", contentEncoding = "gzip"),
            LinkCheckHeaders(206, contentRange = "bytes 1-1/100", contentType = "multipart/byteranges; boundary=x"),
            LinkCheckHeaders(206, contentRange = "bytes 1-1/101"),
        )) {
            val result = checkDownloadLink(url) { _, range ->
                if (range == null) LinkCheckHeaders(200, contentLength = "100") else bad
            }
            assertEquals(LinkCheckRange.UNVERIFIED, result.range)
        }
    }

    @Test fun rangeTimeoutKeepsUsefulHeadResultWithoutLeakingRawError() = runBlocking {
        val url = validateLinkCheckUrl("https://example.test")
        val result = checkDownloadLink(url) { _, range ->
            if (range == null) LinkCheckHeaders(200, contentLength = "25")
            else throw SocketTimeoutException("raw exception text should stay private")
        }
        assertEquals(25L, result.sizeBytes)
        assertEquals(LinkCheckFailure.TIMEOUT, result.rangeFailure)
        assertEquals(LinkCheckRange.UNVERIFIED, result.range)
    }

    private data class Request(val method: String, val path: String, val headers: Map<String, String>) {
        fun header(name: String): String? = headers[name.lowercase()]
    }

    private data class Reply(val status: Int, val headers: Map<String, String>, val body: String = "")

    // Android's Kotlin unit-test compiler does not expose the optional jdk.httpserver
    // module. Keep real loopback HTTP coverage on the same JDK APIs Android supports.
    private suspend fun fixture(reply: (Request) -> Reply, test: suspend (String) -> Unit) {
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5_000
            val worker = Executors.newSingleThreadExecutor()
            val serving = worker.submit {
                while (!server.isClosed) {
                    val socket = try {
                        server.accept()
                    } catch (error: IOException) {
                        if (server.isClosed) break else throw error
                    }
                    socket.use { connection ->
                        connection.soTimeout = 3_000
                        val input = connection.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val start = checkNotNull(input.readLine()).split(" ", limit = 3)
                        val headers = buildMap {
                            while (true) {
                                val line = input.readLine() ?: break
                                if (line.isEmpty()) break
                                val separator = line.indexOf(':')
                                check(separator > 0)
                                put(line.substring(0, separator).lowercase(), line.substring(separator + 1).trim())
                            }
                        }
                        val response = reply(Request(start[0], start[1], headers))
                        val wire = buildString {
                            append("HTTP/1.1 ${response.status} Fixture\r\nConnection: close\r\n")
                            if ("Content-Length" !in response.headers) {
                                append("Content-Length: ${response.body.length}\r\n")
                            }
                            for ((name, value) in response.headers) append("$name: $value\r\n")
                            append("\r\n")
                            append(response.body)
                        }
                        connection.getOutputStream().write(wire.toByteArray(Charsets.US_ASCII))
                    }
                }
            }
            try {
                test("http://127.0.0.1:${server.localPort}/file")
                server.close()
                serving.get(5, TimeUnit.SECONDS)
            } finally {
                server.close()
                worker.shutdownNow()
            }
        }
    }
}
