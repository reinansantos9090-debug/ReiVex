package com.reivex.browser.downloads

import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression for metadata fallbacks that must retain the browser's authenticated session. */
class DownloadHlsFallbackAuthenticationTest {
    @Test fun fallbackProbeRetainsCookieProviderAfterAnUnusableVodPlaylist() {
        ServerSocket(0).use { server ->
            server.soTimeout = 8_000
            val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
            val failure = AtomicReference<Throwable?>()
            val worker = thread(name = "hls-fallback-auth-fixture") {
                try {
                    repeat(2) { index ->
                        server.accept().use { socket ->
                            socket.soTimeout = 8_000
                            val reader = socket.getInputStream().bufferedReader()
                            val request = buildString {
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                    append(line).append('\n')
                                }
                            }
                            requests += request
                            val body = if (index == 0) "#EXTM3U\n#EXT-X-ENDLIST\n" else "x"
                            val bodyBytes = body.toByteArray(Charsets.UTF_8)
                            val response = if (index == 0) {
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: application/vnd.apple.mpegurl\r\n" +
                                    "Content-Length: ${bodyBytes.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                            } else {
                                "HTTP/1.1 206 Partial Content\r\n" +
                                    "Content-Type: video/mp4\r\n" +
                                    "Content-Range: bytes 0-0/8192\r\n" +
                                    "Content-Length: 1\r\n" +
                                    "Connection: close\r\n\r\n"
                            }
                            socket.getOutputStream().apply {
                                write(response.toByteArray(Charsets.ISO_8859_1))
                                write(bodyBytes)
                                flush()
                            }
                        }
                    }
                } catch (error: Throwable) {
                    failure.set(error)
                }
            }

            val url = "http://127.0.0.1:${server.localPort}/playlist.m3u8"
            val result = runBlocking {
                DownloadSizeProbe.inspect(
                    url, emptyMap(), hlsHint = true,
                    cookieProvider = { "session=valid" }, browserProfileBound = true,
                )
            }
            worker.join(8_000)
            assertTrue("Fixture server did not finish", !worker.isAlive)
            failure.get()?.let { throw AssertionError("Fixture server failed", it) }
            assertEquals(2, requests.size)
            assertTrue(requests.all { request ->
                request.lineSequence().any { it.equals("Cookie: session=valid", ignoreCase = true) }
            })
            assertEquals(8192L, result.bytes)
            assertTrue(result.exact)
        }
    }
}
