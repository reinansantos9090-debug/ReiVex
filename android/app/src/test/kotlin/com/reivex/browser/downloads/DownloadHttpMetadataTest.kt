package com.reivex.browser.downloads

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Local-only HTTP server: deterministic metadata tests, no external CDN or live links. */
class DownloadHttpMetadataTest {
    private fun withServer(responses:List<(String)->String>, block:(String)->Unit) {
        ServerSocket(0).use {server ->
            server.soTimeout=8000
            val worker=thread(name="metadata-fixture") {
                for(reply in responses) {
                    server.accept().use {socket ->
                        socket.soTimeout=8000
                        val reader=socket.getInputStream().bufferedReader()
                        val request=reader.readLine().orEmpty()
                        val range=generateSequence { reader.readLine()?.takeIf(String::isNotEmpty) }
                            .toList().firstOrNull { it.startsWith("Range:", ignoreCase = true) }
                            ?.substringAfter(':')?.trim()
                        val response=reply(request + (range?.let { "|$it" } ?: ""))
                        socket.getOutputStream().write(response.toByteArray(Charsets.ISO_8859_1))
                        socket.getOutputStream().flush()
                    }
                }
            }
            try {block("http://127.0.0.1:"+server.localPort+"/files/4af0f294e36b91c271e83430.mp4")}
            finally {server.close();worker.join(8000)}
        }
    }

    @Test fun headRejectedThenRangeReturnsExactSizeAndFriendlyName() {
        withServer(listOf(
            { req ->
                assertTrue(req.startsWith("GET ") && req.endsWith("|bytes=0-"))
                "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            },
            { req ->
                assertTrue(req.startsWith("HEAD ") && '|' !in req)
                "HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            },
            { req ->
                assertTrue(req.startsWith("GET ") && req.endsWith("|bytes=0-0"))
                "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 0-0/146800640\r\n" +
                "Content-Length: 1\r\nContent-Type: video/mp4\r\n" +
                "Content-Disposition: attachment; filename*=UTF-8''Solo%20Leveling%20-%20Episodio%2001.mp4\r\n" +
                "Connection: close\r\n\r\nX"
            },
        )) {url ->
            val result=runBlocking {DownloadSizeProbe.inspect(url,emptyMap())}
            assertEquals(146800640L,result.bytes)
            assertTrue(result.exact)
            assertEquals("Solo Leveling - Episodio 01.mp4",result.directDispositionName)
        }
    }

    @Test fun rejectingHeadAndRangeFallsBackToPlainGetWithoutDownloadingBody() {
        withServer(listOf(
            { req ->
                assertTrue(req.startsWith("GET ") && req.endsWith("|bytes=0-"))
                "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            },
            { req ->
                assertTrue(req.startsWith("HEAD ") && '|' !in req)
                "HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            },
            { req ->
                assertTrue(req.startsWith("GET ") && req.endsWith("|bytes=0-0"))
                "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            },
            { req ->
                assertTrue(req.startsWith("GET ") && '|' !in req)
                "HTTP/1.1 200 OK\r\nContent-Length: 146800640\r\nContent-Type: video/mp4\r\n" +
                    "Content-Disposition: attachment; filename=\"Episodio 01.mp4\"\r\nConnection: close\r\n\r\n"
            },
        )) {url ->
            val result=runBlocking {DownloadSizeProbe.inspect(url,emptyMap())}
            assertEquals(146800640L,result.bytes)
            assertEquals("get",result.source)
            assertEquals("Episodio 01.mp4",result.directDispositionName)
        }
    }
    @Test fun initialHeaderDoesNotSurviveAuthenticationDenialAsFallbackName() {
        for (status in listOf("401 Unauthorized", "403 Forbidden")) {
            withServer(listOf(
                { req ->
                    assertTrue(req.startsWith("GET ") && req.endsWith("|bytes=0-"))
                    "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nContent-Type: application/pdf\r\n" +
                        "Content-Disposition: attachment; filename=Manual-final.pdf\r\nConnection: close\r\n\r\n0\r\n\r\n"
                },
                { req ->
                    assertTrue(req.startsWith("HEAD "))
                    "HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                },
                { req ->
                    assertTrue(req.startsWith("GET ") && req.endsWith("|bytes=0-0"))
                    "HTTP/1.1 404 Not Found\r\nX-File-Size: 10000\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                },
            )) { fixture ->
                val url=fixture.substringBefore("/files/") + "/opaque"
                val result=runBlocking { DownloadSizeProbe.inspect(url,emptyMap()) }
                assertEquals("access-denied",result.source)
                assertNull(result.bytes)
                assertNull(result.directDispositionName)
                assertNotEquals("Manual-final.pdf",result.name)
                assertNotEquals("Manual-final.pdf",suggestedDownloadReviewName(
                    "download.bin",result.name,result.directDispositionName,true,
                ))
            }
        }
    }
    @Test fun boundedGetCanIndependentlyRecoverMetadataWhenOnlyHeadIsDenied() {
        withServer(listOf(
            { "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nContent-Disposition: attachment; filename=wrong.pdf\r\nConnection: close\r\n\r\n0\r\n\r\n" },
            { "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n" },
            { req ->
                assertTrue(req.endsWith("|bytes=0-0"))
                "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 0-0/8192\r\nContent-Type: application/pdf\r\n" +
                    "Content-Length: 1\r\nContent-Disposition: attachment; filename=verified.pdf\r\nConnection: close\r\n\r\nx"
            },
        )) { fixture ->
            val result=runBlocking { DownloadSizeProbe.inspect(fixture.substringBefore("/files/") + "/opaque",emptyMap()) }
            assertEquals(8192L,result.bytes)
            assertEquals("verified.pdf",result.directDispositionName)
        }
    }

    @Test fun advancedMetadataIgnoresErrorResponseHints() {
        val missing: (String) -> String = {
            "HTTP/1.1 404 Not Found\r\nContent-Type: application/pdf\r\nX-File-Size: 5000\r\n" +
                "Content-Disposition: attachment; filename=error-report.pdf\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        }
        withServer(List(3) { missing }) { fixture ->
            assertNull(DownloadAdvancedHttp.inspect(fixture.substringBefore("/files/") + "/opaque", emptyMap()))
        }
    }
}
