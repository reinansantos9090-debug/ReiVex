package com.reivex.browser.downloads

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.Collections
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadLinkCheckTest {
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
            requests += listOf(exchange.requestMethod, exchange.requestHeaders.getFirst("Range"),
                exchange.requestHeaders.getFirst("Cookie"), exchange.requestHeaders.getFirst("Authorization"),
                exchange.requestHeaders.getFirst("Referer"), exchange.requestHeaders.getFirst("Accept-Encoding"))
            if (exchange.requestMethod == "HEAD") {
                exchange.responseHeaders.set("Set-Cookie", "session=fixture")
                exchange.responseHeaders.set("Content-Length", "100")
                exchange.sendResponseHeaders(200, -1)
            } else {
                exchange.responseHeaders.set("Content-Range", "bytes 1-1/100")
                exchange.sendResponseHeaders(206, 1L)
                try { exchange.responseBody.write(42) } catch (_: IOException) { /* client only needs headers */ }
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
            exchange.responseHeaders.set("Accept-Ranges", "bytes")
            if (exchange.requestMethod == "HEAD") {
                exchange.responseHeaders.set("Content-Length", "4")
                exchange.sendResponseHeaders(200, -1)
            } else {
                exchange.sendResponseHeaders(200, 4L)
                try { exchange.responseBody.write(byteArrayOf(1, 2, 3, 4)) } catch (_: IOException) { }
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
                calls += exchange.requestURI.path
                exchange.responseHeaders.set("Location", "/unexpected")
                exchange.responseHeaders.set("Retry-After", "0")
                exchange.sendResponseHeaders(status, -1)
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

    private suspend fun fixture(reply: (HttpExchange) -> Unit, test: suspend (String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            try { reply(exchange) } finally { exchange.close() }
        }
        server.start()
        try {
            test("http://127.0.0.1:${server.address.port}/file")
        } finally { server.stop(0) }
    }
}
