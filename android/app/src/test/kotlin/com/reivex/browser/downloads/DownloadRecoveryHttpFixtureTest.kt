package com.reivex.browser.downloads

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

/** Loopback fixtures cover interruption, stale validators, and a server that never answers. */
class DownloadRecoveryHttpFixtureTest {
    private data class Request(val line: String, val headers: Map<String,String>) {
        fun header(name: String): String = headers[name.lowercase()].orEmpty()
    }

    private fun readRequest(socket: Socket): Request {
        val lines=socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val line=lines.readLine().orEmpty()
        val headers=linkedMapOf<String,String>()
        while(true) {
            val value=lines.readLine() ?: break
            if(value.isEmpty()) break
            headers[value.substringBefore(':').lowercase()]=value.substringAfter(':').trim()
        }
        return Request(line,headers)
    }

    private fun writeResponse(socket: Socket, etag: String, range: String, body: String) {
        val header="HTTP/1.1 206 Partial Content\r\n"+
            "Content-Range: $range\r\nContent-Length: ${body.toByteArray().size}\r\n"+
            "Content-Type: application/octet-stream\r\nETag: $etag\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().apply {
            write(header.toByteArray(Charsets.ISO_8859_1))
            write(body.toByteArray())
            flush()
        }
    }

    @Test fun metalinkAlternativeStartsAtByteZeroAndChecksTheReferenceDigest() {
        val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).also { it.soTimeout = 5_000 }
        val requests = CopyOnWriteArrayList<Request>()
        val serverFailure = AtomicReference<Throwable?>()
        val body = "verified fixture".toByteArray()
        val worker = thread(isDaemon = true) {
            try {
                server.accept().use { socket ->
                    requests += readRequest(socket)
                    socket.getOutputStream().write(
                        "HTTP/1.1 503 Service Unavailable\r\nRetry-After: 5\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(),
                    )
                }
                server.accept().use { socket ->
                    requests += readRequest(socket)
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body)
                        flush()
                    }
                }
            } catch (failure: Throwable) {
                serverFailure.set(failure)
            }
        }
        val sources = listOf("primary", "mirror").map { "http://127.0.0.1:${server.localPort}/$it.bin" }
        try {
            val primary = DownloadHttp.connect(sources[0], emptyMap(), 0, null, closeAfterResponse = true)
            val alternate = try {
                assertEquals(503, primary.responseCode)
                assertEquals(5000L, DownloadRetryPolicy.retryAfterDelay(primary.getHeaderField("Retry-After"), 0L))
                MetalinkMirrorPolicy.nextSourceIndex(sources.size, 0, 0, primary.responseCode, false, false)
            } finally { primary.disconnect() }
            assertEquals(1, alternate)
            val mirror = DownloadHttp.connect(sources[requireNotNull(alternate)], emptyMap(), 0, null, closeAfterResponse = true)
            try {
                assertEquals(200, mirror.responseCode)
                val expected = calculateDownloadDigests(body.inputStream(), setOf("SHA-256"))
                assertEquals(expected, mirror.inputStream.use { calculateDownloadDigests(it, setOf("SHA-256")) })
            } finally { mirror.disconnect() }
        } finally {
            server.close()
            worker.join(3_000)
        }
        assertFalse(worker.isAlive)
        assertNull(serverFailure.get())
        assertEquals(listOf("GET /primary.bin HTTP/1.1", "GET /mirror.bin HTTP/1.1"), requests.map { it.line })
        assertTrue(requests.all { it.header("Range").isEmpty() && it.header("Cookie").isEmpty() &&
            it.header("Authorization").isEmpty() })
    }

    @Test fun interruptedPrefixIsNotAppendedWhenTheServerChangesItsEntity() {
        val server=ServerSocket(0,4,InetAddress.getByName("127.0.0.1"))
        val requests=CopyOnWriteArrayList<Request>()
        val serverFailure=AtomicReference<Throwable?>()
        val worker=thread(isDaemon=true) {
            try {
                server.accept().use { socket ->
                    requests += readRequest(socket)
                    writeResponse(socket,"\"v1\"","bytes 0-1/4","AB")
                }
                server.accept().use { socket ->
                    requests += readRequest(socket)
                    writeResponse(socket,"\"v2\"","bytes 2-3/4","YZ")
                }
            } catch(error: Throwable) { serverFailure.set(error) }
        }
        val url="http://127.0.0.1:${server.localPort}/fixture.bin"
        val prefix=java.io.ByteArrayOutputStream()
        try {
            val first=DownloadHttp.connect(url,emptyMap(),0,null,preferInitialRange=true,closeAfterResponse=true)
            try {
                assertEquals(206,first.responseCode)
                assertEquals(4L,DownloadHttp.range(first.getHeaderField("Content-Range"))?.total)
                prefix.write(first.inputStream.use { it.readBytes() })
            } finally { first.disconnect() }

            val resumed=DownloadHttp.connect(url,emptyMap(),2,"\"v1\"",closeAfterResponse=true)
            try {
                assertEquals(206,resumed.responseCode)
                val range=DownloadHttp.range(resumed.getHeaderField("Content-Range"))
                val mayAppend=confirmedDownloadResume(
                    2,resumed.responseCode,"\"v1\"",resumed.getHeaderField("ETag"),4,
                    range?.total ?: -1L,
                )
                if(mayAppend) prefix.write(resumed.inputStream.use { it.readBytes() })
                else resumed.inputStream.use { it.readBytes() } // drain the fixture response without reusing its bytes
                assertFalse("stale response must never be appended",mayAppend)
            } finally { resumed.disconnect() }
        } finally {
            server.close()
            worker.join(3_000)
        }
        assertFalse("fixture server should terminate",worker.isAlive)
        assertNull(serverFailure.get())
        assertEquals("AB",prefix.toString(Charsets.UTF_8.name()))
        assertEquals("bytes=0-",requests[0].header("Range"))
        assertEquals("bytes=2-",requests[1].header("Range"))
        assertEquals("\"v1\"",requests[1].header("If-Range"))
    }

    @Test fun aSilentServerTimesOutAndGetsADeferredRetry() {
        val server=ServerSocket(0,2,InetAddress.getByName("127.0.0.1"))
        val serverFailure=AtomicReference<Throwable?>()
        val worker=thread(isDaemon=true) {
            try {
                server.accept().use { socket ->
                    socket.soTimeout=5_000
                    readRequest(socket)
                    socket.getInputStream().read() // Wait for the timed-out client to close.
                }
            } catch(error: Throwable) { serverFailure.set(error) }
        }
        val began=System.nanoTime()
        val error=try {
            DownloadHttp.connect("http://127.0.0.1:${server.localPort}/silent",emptyMap(),0,null,
                readTimeoutMs=1_000)
            fail("expected a bounded response timeout")
            return
        } catch(timeout: SocketTimeoutException) { timeout }
        finally { server.close();worker.join(3_000) }

        val elapsedMs=(System.nanoTime()-began)/1_000_000L
        assertTrue("response timeout should be bounded",elapsedMs in 500L..5_000L)
        assertTrue(DownloadFailureMessage.pending(error,DownloadFailureMessage.Phase.CONNECTION,1,0)
            .contains("demorou demais"))
        val now=System.currentTimeMillis()
        assertTrue(DownloadRetryPolicy.nextAttempt(1,"silent-fixture",null,now)>now)
        assertFalse("fixture server should terminate",worker.isAlive)
        assertNull(serverFailure.get())
    }
}
