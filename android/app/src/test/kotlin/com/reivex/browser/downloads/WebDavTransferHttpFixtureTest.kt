package com.reivex.browser.downloads

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/**
 * Exercises the actual queue transport used for WebDAV (OkHttp, no redirects),
 * not a mock connection. Loopback HTTP is fixture-only: production admission
 * still requires a reviewed HTTPS URL in the WebDAV browser and DownloadStore.
 */
class WebDavTransferHttpFixtureTest {
    private data class Seen(val line: String, val headers: Map<String, String>) {
        fun header(name: String) = headers[name.lowercase(Locale.ROOT)].orEmpty()
    }

    private class Fixture(private val responses: List<String>) : AutoCloseable {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).also {
            it.soTimeout = 4_000
        }
        val url = "http://127.0.0.1:${socket.localPort}/dav/report.bin"
        val requests = CopyOnWriteArrayList<Seen>()
        private val failure = AtomicReference<Throwable?>()
        private val worker = thread(isDaemon = true, name = "webdav-transfer-fixture") {
            try {
                responses.forEach { response ->
                    socket.accept().use { client ->
                        client.soTimeout = 4_000
                        requests += readRequest(client)
                        client.getOutputStream().apply {
                            write(response.replace("{same-origin}", url).toByteArray(Charsets.ISO_8859_1))
                            flush()
                        }
                    }
                }
                // A fallback or automatic retry would be an additional request.
                socket.soTimeout = 200
                try {
                    socket.accept().use { requests += readRequest(it) }
                    failure.set(AssertionError("unexpected extra WebDAV request"))
                } catch (_: SocketTimeoutException) {
                    // Expected: the script describes all authorized requests.
                }
            } catch (error: Throwable) {
                if (!socket.isClosed) failure.set(error)
            }
        }
        fun finish() {
            worker.join(5_000)
            assertFalse("WebDAV fixture did not finish", worker.isAlive)
            failure.get()?.let { throw AssertionError("WebDAV fixture failed", it) }
            assertEquals(responses.size, requests.size)
        }
        override fun close() {
            socket.close()
            worker.join(1_000)
        }
        private fun readRequest(client: Socket): Seen {
            val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val line = reader.readLine().orEmpty()
            val headers = linkedMapOf<String, String>()
            while (true) {
                val row = reader.readLine() ?: break
                if (row.isEmpty()) break
                headers[row.substringBefore(':').lowercase(Locale.ROOT)] = row.substringAfter(':').trim()
            }
            return Seen(line, headers)
        }
    }

    private fun reply(status: Int, body: String = "", vararg headers: Pair<String, String>): String =
        "HTTP/1.1 $status Fixture\r\n" + headers.joinToString("") { "${it.first}: ${it.second}\r\n" } +
            "Content-Length: ${body.toByteArray(Charsets.ISO_8859_1).size}\r\nConnection: close\r\n\r\n$body"

    private suspend fun transfer(url: String, offset: Long, validator: String?, end: Long? = null,
        cap: DownloadHostConnections? = null, redirect: ((String) -> Unit)? = null,
        cookies: DownloadCookieProvider = { null }, preferRange: Boolean = false,
    ) = DownloadHttp.connectTransfer(
        url, mapOf("Authorization" to "Basic Zml4dHVyZTp0ZXN0"), offset, validator, end,
        useOkHttp = true, followRedirects = false, redirectCookieProvider = cookies,
        hostConnections = cap, onRedirectHost = redirect, stillActive = { true },
        preferInitialRange = preferRange, retryHtmlWithSelfReferer = true,
    )

    @Test fun authenticatedPartialResponseResumesOnlyWithMatchingEntityAndAssemblesExactBytes() = runBlocking {
        Fixture(listOf(
            reply(206, "ABC", "Content-Range" to "bytes 0-2/6", "ETag" to "\"v1\""),
            reply(206, "DEF", "Content-Range" to "bytes 3-5/6", "ETag" to "\"v1\""),
        )).use { server ->
            val output = ByteArrayOutputStream()
            val cap = DownloadHostConnections(1)
            var validator: String? = null
            transfer(server.url, 0, null, end = 2, cap = cap).use { response ->
                validator = response.connection.getHeaderField("ETag")
                output.write(response.connection.inputStream.use { it.readBytes() })
            }
            assertEquals(0, cap.activeHosts)
            transfer(server.url, output.size().toLong(), validator, cap = cap).use { response ->
                val connection = response.connection
                val range = requireNotNull(DownloadHttp.range(connection.getHeaderField("Content-Range")))
                assertEquals(3L, range.start)
                assertTrue(confirmedDownloadResume(3, connection.responseCode, validator,
                    connection.getHeaderField("ETag"), 6, range.total))
                output.write(connection.inputStream.use { it.readBytes() })
            }
            server.finish()
            assertEquals("ABCDEF", output.toString(Charsets.ISO_8859_1.name()))
            assertEquals(listOf("bytes=0-2", "bytes=3-"), server.requests.map { it.header("Range") })
            assertEquals("\"v1\"", server.requests.last().header("If-Range"))
            assertEquals(0, cap.activeHosts)
            assertTrue(server.requests.all { it.header("Authorization") == "Basic Zml4dHVyZTp0ZXN0" })
            assertTrue(server.requests.all { it.header("Cookie").isEmpty() })
        }
    }

    @Test fun changedMissingOrResizedEntityCannotBeAppendedToTheSavedPrefix() = runBlocking {
        listOf(
            reply(206, "XYZ", "Content-Range" to "bytes 3-5/6", "ETag" to "\"v2\""),
            reply(206, "XYZ", "Content-Range" to "bytes 3-5/6"),
            reply(206, "XYZ", "Content-Range" to "bytes 3-5/7", "ETag" to "\"v1\""),
            reply(200, "UVWXYZ", "ETag" to "\"v2\""),
        ).forEach { script ->
            Fixture(listOf(script)).use { server ->
                val output = ByteArrayOutputStream().also { it.write("ABC".toByteArray()) }
                transfer(server.url, 3, "\"v1\"").use { response ->
                    val connection = response.connection
                    val range = DownloadHttp.range(connection.getHeaderField("Content-Range"))
                    val mayAppend = confirmedDownloadResume(3, connection.responseCode, "\"v1\"",
                        connection.getHeaderField("ETag"), 6, range?.total ?: connection.contentLengthLong)
                    assertFalse("unconfirmed bytes must not contaminate the prefix", mayAppend)
                    if (mayAppend) output.write(connection.inputStream.use { it.readBytes() })
                }
                server.finish()
                assertEquals("ABC", output.toString(Charsets.ISO_8859_1.name()))
                assertEquals("bytes=3-", server.requests.single().header("Range"))
                assertEquals("\"v1\"", server.requests.single().header("If-Range"))
            }
        }
    }

    @Test fun authenticationDenialDoesNotReplayCredentialsOrConsultAnyBrowserCookieJar() = runBlocking {
        listOf(401, 403).forEach { status ->
            Fixture(listOf(reply(status, "", "WWW-Authenticate" to "Basic realm=fixture"))).use { server ->
                var cookieLookups = 0
                val cap = DownloadHostConnections(1)
                transfer(server.url, 0, null, cap = cap,
                    cookies = { cookieLookups++; "unrelated=browser" }, preferRange = true).use { response ->
                    assertEquals(status, response.connection.responseCode)
                }
                server.finish()
                assertEquals(0, cookieLookups)
                assertEquals(0, cap.activeHosts)
                assertEquals("", server.requests.single().header("Cookie"))
                assertEquals("bytes=0-", server.requests.single().header("Range"))
            }
        }
    }

    @Test fun restrictedRedirectsNeverReachTheirTargetsAndAlwaysReleaseHostAdmission() = runBlocking {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { sink ->
            sink.soTimeout = 200
            val otherOrigin = "http://127.0.0.1:${sink.localPort}/unreviewed"
            listOf("{same-origin}" to 302, otherOrigin to 307).forEach { (target, status) ->
                Fixture(listOf(reply(status, "", "Location" to target))).use { server ->
                    var redirects = 0
                    var cookieLookups = 0
                    val cap = DownloadHostConnections(1)
                    val error = runCatching {
                        transfer(server.url, 3, "\"v1\"", cap = cap,
                            redirect = { redirects++ }, cookies = { cookieLookups++; "unrelated=browser" }).close()
                    }.exceptionOrNull()
                    assertTrue(error.toString(), error is RestrictedDownloadRedirect)
                    server.finish()
                    assertEquals(0, redirects)
                    assertEquals(0, cookieLookups)
                    assertEquals(0, cap.activeHosts)
                }
            }
            try {
                sink.accept().use { fail("unreviewed origin received a connection") }
            } catch (_: SocketTimeoutException) {
                // No connection means no Authorization, cookies or bytes reached this origin.
            }
        }
    }
}
