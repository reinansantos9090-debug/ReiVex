package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** A local HTTP server validates real request headers and response fallback. */
class DownloadHttpNaviBehaviorTest {
    private inline fun <R> java.net.HttpURLConnection.withDisconnect(
        block:(java.net.HttpURLConnection)->R
    ):R=try {block(this)} finally {disconnect()}

    private data class Seen(val line:String,val headers:Map<String,String>) {
        fun get(name:String)=headers[name.lowercase()].orEmpty()
    }
    private fun serve(responses:List<String>,onRequest:()->Unit = {},client:(String,List<Seen>)->Unit) {
        ServerSocket(0,10,InetAddress.getByName("127.0.0.1")).use {server ->
            server.soTimeout=8_000
            val received=java.util.Collections.synchronizedList(mutableListOf<Seen>())
            val worker=thread(isDaemon=true) {
                for(response in responses) {
                    server.accept().use {socket ->
                        socket.soTimeout=8_000
                        val lines=socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val request=lines.readLine()
                        val map=linkedMapOf<String,String>()
                        while(true) {
                            val line=lines.readLine() ?: break
                            if(line.isEmpty())break
                            map[line.substringBefore(':').lowercase()]=line.substringAfter(':').trim()
                        }
                        received.add(Seen(request.orEmpty(),map))
                        onRequest()
                        socket.getOutputStream().apply {
                            write(response.toByteArray(Charsets.ISO_8859_1))
                            flush()
                        }
                    }
                }
            }
            try {
                client("http://127.0.0.1:"+server.localPort+"/media.mp4",received)
                worker.join(8_000)
                assertFalse("server did not finish accepting requests",worker.isAlive)
            } finally {
                if(worker.isAlive)worker.interrupt()
            }
        }
    }

    @Test fun transferRequestGaugeReleasesRedirectAndFallbackBeforeTheNextGet() {
        for (useOkHttp in listOf(false, true)) {
            val gauge = DownloadHttpRequestGauge()
            val counts = java.util.Collections.synchronizedList(mutableListOf<Int>())
            val cap = DownloadHostConnections(1)
            serve(
                listOf(
                    "HTTP/1.1 302 Found\r\nLocation: /final.mp4\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
                    "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
                    "HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\nDATA",
                ),
                onRequest = { counts.add(gauge.activeRequests) },
            ) { url, seen ->
                val response = runBlocking {
                    withTimeout(4000) {
                        DownloadHttp.connectTransfer(
                            url, emptyMap(), 0, null, preferInitialRange = true,
                            useOkHttp = useOkHttp, hostConnections = cap, requestGauge = gauge, stillActive = { true },
                        )
                    }
                }
                response.use {
                    assertEquals(1, gauge.activeRequests)
                    assertEquals("DATA", it.connection.inputStream.bufferedReader().use { body -> body.readText() })
                }
                response.close()
                assertEquals(0, gauge.activeRequests)
                assertEquals(0, cap.activeHosts)
                assertEquals(listOf("bytes=0-", "bytes=0-", ""), seen.map { it.get("Range") })
            }
            assertEquals(listOf(1, 1, 1), counts.toList())
        }
    }

    @Test fun failedRedirectAndRejectedHostWaitLeaveNoActiveRequests() {
        val gauge = DownloadHttpRequestGauge()
        val cap = DownloadHostConnections(1)
        serve(listOf("HTTP/1.1 302 Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")) { url, seen ->
            runBlocking {
                assertTrue(runCatching {
                    DownloadHttp.connectTransfer(url, emptyMap(), 0, null,
                        hostConnections = cap, requestGauge = gauge, stillActive = { true }).close()
                }.exceptionOrNull() is java.io.IOException)
                assertEquals(0, gauge.activeRequests)
                assertEquals(0, cap.activeHosts)
                cap.acquire("127.0.0.1") { true }.use {
                    assertTrue(runCatching {
                        withTimeout(250) {
                            DownloadHttp.connectTransfer(url, emptyMap(), 0, null,
                                hostConnections = cap, requestGauge = gauge, stillActive = { true }).close()
                        }
                    }.exceptionOrNull() is kotlinx.coroutines.TimeoutCancellationException)
                    assertEquals(0, gauge.activeRequests)
                }
            }
            assertEquals(1, seen.size)
        }
    }

    @Test fun metadataHeadAndGetProbeAreNotTransferRequests() {
        val counts = java.util.Collections.synchronizedList(mutableListOf<Int>())
        serve(List(2) { "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n" },
            onRequest = { counts.add(DownloadHttp.transferRequestGauge.activeRequests) },
        ) { url, seen ->
            DownloadHttp.connect(url, emptyMap(), 0, null, method = "HEAD").withDisconnect {
                assertEquals(200, it.responseCode)
            }
            DownloadHttp.connect(url, emptyMap(), 0, null, probeRange = "bytes=0-3").withDisconnect {
                assertEquals(200, it.responseCode)
            }
            assertEquals(listOf("HEAD", "GET"), seen.map { it.line.substringBefore(' ') })
        }
        assertEquals(listOf(0, 0), counts.toList())
    }

    @Test fun sameHostRedirectsReleaseOldPermitBeforeTakingTheNextOne() = serve(
        listOf(
            "HTTP/1.1 302 Found\r\nLocation: /final.mp4\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
            "HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\nDATA",
        ),
    ) { url, seen ->
        val cap = DownloadHostConnections(1)
        runBlocking {
            withTimeout(4000L) {
                DownloadHttp.connectTransfer(url, emptyMap(), 0, null, hostConnections = cap, stillActive = { true }).use {
                    assertEquals(1, cap.activeHosts)
                    assertEquals("DATA", it.connection.inputStream.bufferedReader().use { body -> body.readText() })
                }
                assertEquals(0, cap.activeHosts)
            }
        }
        assertEquals(listOf("GET /media.mp4 HTTP/1.1", "GET /final.mp4 HTTP/1.1"), seen.map { it.line })
    }

    @Test fun restrictedTransferDoesNotSendARedirectRequestEvenWithinTheSameOrigin() = serve(
        listOf("HTTP/1.1 302 Found\r\nLocation: /unreviewed.txt\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
    ) { url, seen ->
        val cap = DownloadHostConnections(1)
        var redirectTargets = 0
        val error = runBlocking {
            runCatching {
                DownloadHttp.connectTransfer(url, mapOf("Authorization" to "Basic ZGVtbzpkZW1v"),
                    2, "\"known\"", useOkHttp = true, redirectCookieProvider = { null },
                    onRedirectHost = { redirectTargets++ }, hostConnections = cap,
                    followRedirects = false, stillActive = { true }).close()
            }.exceptionOrNull()
        }
        assertTrue(error.toString(), error is RestrictedDownloadRedirect)
        assertEquals(0, redirectTargets)
        assertEquals(0, cap.activeHosts)
        assertEquals("Basic ZGVtbzpkZW1v", seen.single().get("Authorization"))
        assertEquals("bytes=2-", seen.single().get("Range"))
        assertEquals("\"known\"", seen.single().get("If-Range"))
        assertEquals("", seen.single().get("Cookie"))
    }

    @Test fun firstGetRequestsOpenEndedRangeAndAccepts206() = serve(
        listOf("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 0-3/4\r\nContent-Length: 4\r\nConnection: close\r\n\r\nDATA")
    ) {url,seen ->
        DownloadHttp.connect(url,emptyMap(),0,null,
            preferInitialRange=true,closeAfterResponse=true).withDisconnect {response ->
            assertEquals(206,response.responseCode)
            assertEquals(4L,DownloadHttp.range(response.getHeaderField("Content-Range"))?.total)
        }
        assertEquals(1,seen.size)
        assertEquals("bytes=0-",seen[0].get("Range"))
        assertEquals("close",seen[0].get("Connection"))
    }

    @Test fun explicitlySelectingOneConnectionStartsWithAPlainGet() = serve(
        listOf("HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\nDATA")
    ) {url,seen ->
        DownloadHttp.connect(url,emptyMap(),0,null,
            preferInitialRange=preferNewDownloadRange(0,1)).withDisconnect {
            assertEquals("DATA",it.inputStream.bufferedReader().readText())
        }
        assertEquals(1,seen.size)
        assertEquals("",seen.single().get("Range"))
        assertTrue(preferNewDownloadRange(0, downloadConnectionCount("4", 0)))
        assertFalse(preferNewDownloadRange(0, downloadConnectionCount("1", 0)))
        assertFalse(preferNewDownloadRange(0, 4, parallelDisabled = true))
    }

    @Test fun explicitlySelectingOneConnectionStillResumesWithAValidator() = serve(
        listOf("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 2-3/4\r\nContent-Length: 2\r\nConnection: close\r\n\r\nTA")
    ) {url,seen ->
        DownloadHttp.connect(url,emptyMap(),2,"\"known\"",
            preferInitialRange=preferNewDownloadRange(2,1)).withDisconnect {
            assertEquals(206,it.responseCode)
            assertEquals("TA",it.inputStream.bufferedReader().readText())
        }
        assertEquals("bytes=2-",seen.single().get("Range"))
        assertEquals("\"known\"",seen.single().get("If-Range"))
    }

    @Test fun badRangeFallsBackToPlainGetWithSameFirstPartySession() = serve(
        listOf("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
            "HTTP/1.1 200 OK\r\nContent-Length: 4\r\nContent-Type: video/mp4\r\nConnection: close\r\n\r\nDATA")
    ) {url,seen ->
        val headers=mapOf("Cookie" to "valid=own","User-Agent" to "ReiVex-Test",
            "Accept-Language" to "pt-BR","X-Source-App" to "ReiVex")
        DownloadHttp.connect(url,headers,0,null,
            preferInitialRange=true).withDisconnect {response ->
            assertEquals(200,response.responseCode)
            assertEquals("DATA",response.inputStream.bufferedReader().readText())
        }
        assertEquals(2,seen.size)
        assertEquals("bytes=0-",seen[0].get("Range"))
        assertEquals("",seen[1].get("Range"))
        assertEquals("valid=own",seen[1].get("Cookie"))
        assertEquals("pt-BR",seen[1].get("Accept-Language"))
        assertEquals("ReiVex",seen[1].get("X-Source-App"))
    }

    @Test fun authorizationDenialIsNotRetriedWithAlternateRequest() = serve(
        listOf("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
    ) {url,seen ->
        DownloadHttp.connect(url,emptyMap(),0,null,preferInitialRange=true).withDisconnect {
            assertEquals(403,it.responseCode)
        }
        assertEquals(1,seen.size)
        assertEquals("bytes=0-",seen[0].get("Range"))
    }

    @Test fun invalidPartialResponseFallsBackToPlainGet() = serve(
        listOf("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes */*\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
            "HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\nDATA")
    ) {url,seen ->
        DownloadHttp.connect(url,emptyMap(),0,null,preferInitialRange=true).withDisconnect {
            assertEquals(200,it.responseCode)
        }
        assertEquals(2,seen.size)
        assertEquals("",seen[1].get("Range"))
    }
    @Test fun crossOriginRedirectDropsCookiesAuthorizationAndCustomHeaders() {
        ServerSocket(0,10,InetAddress.getByName("127.0.0.1")).use {first ->
            ServerSocket(0,10,InetAddress.getByName("127.0.0.1")).use {second ->
                first.soTimeout=8_000
                second.soTimeout=8_000
                val received=java.util.Collections.synchronizedMap(mutableMapOf<String,String>())
                val redirectHosts=java.util.Collections.synchronizedList(mutableListOf<String>())
                fun request(socket:java.net.Socket):Map<String,String> {
                    val input=socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    input.readLine()
                    val headers=linkedMapOf<String,String>()
                    while(true) {
                        val row=input.readLine() ?: break
                        if(row.isEmpty())break
                        headers[row.substringBefore(':').lowercase()]=row.substringAfter(':').trim()
                    }
                    return headers
                }
                val firstWorker=thread(isDaemon=true) {
                    first.accept().use {socket ->
                        request(socket)
                        val location="http://127.0.0.1:"+second.localPort+"/final.mp4"
                        socket.getOutputStream().write((
                            "HTTP/1.1 302 Found\r\nLocation: "+location+
                            "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        ).toByteArray())
                    }
                }
                val secondWorker=thread(isDaemon=true) {
                    second.accept().use {socket ->
                        received.putAll(request(socket))
                        socket.getOutputStream().write(
                            "HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\nDATA".toByteArray()
                        )
                    }
                }
                val url="http://127.0.0.1:"+first.localPort+"/media.mp4"
                DownloadHttp.connect(url,mapOf(
                    "Cookie" to "secret=session",
                    "Authorization" to "Bearer secret",
                    "Origin" to "https://example.com",
                    "X-Private-Session" to "secret",
                    "User-Agent" to "ReiVex-Test"
                ),0,null,preferInitialRange=true,
                    onRedirectHost = { host -> redirectHosts.add(host) }).withDisconnect {
                    assertEquals(200,it.responseCode)
                }
                firstWorker.join(8_000);secondWorker.join(8_000)
                assertFalse(firstWorker.isAlive);assertFalse(secondWorker.isAlive)
                assertNull(received["cookie"])
                assertNull(received["authorization"])
                assertNull(received["origin"])
                assertNull(received["x-private-session"])
                assertEquals("ReiVex-Test",received["user-agent"])
                assertEquals(listOf("127.0.0.1"), redirectHosts.toList())
            }
        }
    }

    @Test fun htmlGatewayReceivesOneSameOriginRefererRetryThenRedirects() = serve(
        listOf(
            "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK",
            "HTTP/1.1 302 Found\r\nLocation: /media-final.mp4\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
            "HTTP/1.1 206 Partial Content\r\nContent-Type: video/mp4\r\nContent-Length: 4\r\nContent-Range: bytes 0-3/4\r\nConnection: close\r\n\r\nDATA"
        )
    ) {url,seen ->
        DownloadHttp.connect(url,emptyMap(),0,null,preferInitialRange=true,
            retryHtmlWithSelfReferer=true).withDisconnect {
            assertEquals(206,it.responseCode)
            assertEquals("/media-final.mp4",it.url.path)
            assertEquals(4L,DownloadHttp.range(it.getHeaderField("Content-Range"))?.total)
        }
        assertEquals(3,seen.size)
        assertEquals("",seen[0].get("Referer"))
        assertEquals(url,seen[1].get("Referer"))
        assertEquals(url,seen[2].get("Referer"))
    }

    @Test fun serverHtmlWithExplicitRefererIsNotRetried() = serve(
        listOf("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK")
    ) {url,seen ->
        DownloadHttp.connect(url,mapOf("Referer" to "https://source.example/episode"),
            0,null,preferInitialRange=true,retryHtmlWithSelfReferer=true)
            .withDisconnect {assertEquals(200,it.responseCode)}
        assertEquals(1,seen.size)
        assertEquals("https://source.example/episode",seen[0].get("Referer"))
    }

    @Test fun selfRefererDoesNotRetry403() = serve(
        listOf("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
    ) {url,seen ->
        DownloadHttp.connect(url,emptyMap(),0,null,preferInitialRange=true,
            retryHtmlWithSelfReferer=true).withDisconnect {
            assertEquals(403,it.responseCode)
        }
        assertEquals(1,seen.size)
    }

    @Test fun mediaOnlyMayFollowHttpsToHttpRedirectWithCredentialsStillOriginScoped() {
        val origin=java.net.URL("https://gateway.example/series/example")
        val endpoint=java.net.URL("http://media.example/files/video.mp4")
        assertFalse(DownloadHttp.canFollowRedirect(origin,endpoint,false))
        assertTrue(DownloadHttp.canFollowRedirect(origin,endpoint,true))
        assertFalse(DownloadHttp.sameOrigin(origin,endpoint))
        assertFalse(DownloadHttp.sameOrigin(
            java.net.URL("https://media.example/file.mp4"),endpoint))
        assertTrue(DownloadHttp.canFollowRedirect(
            java.net.URL("http://media.example/redirect"),
            java.net.URL("https://media.example/video.mp4"),false))
    }
    @Test fun unsupportedRedirectSchemesRemainDeniedEvenForMedia() {
        assertFalse(DownloadHttp.canFollowRedirect(
            java.net.URL("https://example.org/video"),
            java.net.URL("file:///tmp/video.mp4"),true))
    }

    @Test fun redirectedHostUsesItsOwnCookieNotTheOriginalCookie() {
        ServerSocket(0,10,InetAddress.getByName("127.0.0.1")).use {gateway ->
            ServerSocket(0,10,InetAddress.getByName("127.0.0.1")).use {cdn ->
                gateway.soTimeout=6_000;cdn.soTimeout=6_000
                val actual=java.util.concurrent.atomic.AtomicReference<Map<String,String>>()
                fun readHeaders(socket:java.net.Socket):Map<String,String> {
                    val input=socket.getInputStream().bufferedReader()
                    input.readLine()
                    val h=linkedMapOf<String,String>()
                    while(true) {
                        val row=input.readLine()?:break
                        if(row.isBlank())break
                        h[row.substringBefore(':').lowercase()]=row.substringAfter(':').trim()
                    }
                    return h
                }
                val gatewayThread=thread(isDaemon=true) {
                    gateway.accept().use {socket->
                        readHeaders(socket)
                        val dest="http://127.0.0.1:"+cdn.localPort+"/movie.mp4"
                        socket.getOutputStream().write((
                            "HTTP/1.1 302 Found\r\nLocation: "+dest+
                                "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                            ).toByteArray())
                    }
                }
                val cdnThread=thread(isDaemon=true) {
                    cdn.accept().use {socket ->
                        actual.set(readHeaders(socket))
                        socket.getOutputStream().write(
                            "HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\nDATA"
                                .toByteArray())
                    }
                }
                val url="http://127.0.0.1:"+gateway.localPort+"/series/one"
                DownloadHttp.connect(url,mapOf(
                    "Cookie" to "source=private",
                    "Authorization" to "Bearer private",
                    "User-Agent" to "ReiVex-Test"
                ),0,null,preferInitialRange=true,
                    redirectCookieProvider={target ->
                        if(java.net.URL(target).port==cdn.localPort)"cdn=own" else null
                    }).withDisconnect {assertEquals(200,it.responseCode)}
                gatewayThread.join(6_000);cdnThread.join(6_000)
                assertFalse(gatewayThread.isAlive);assertFalse(cdnThread.isAlive)
                assertEquals("cdn=own",actual.get()?.get("cookie"))
                assertNull(actual.get()?.get("authorization"))
                assertEquals("ReiVex-Test",actual.get()?.get("user-agent"))
            }
        }
    }

}
