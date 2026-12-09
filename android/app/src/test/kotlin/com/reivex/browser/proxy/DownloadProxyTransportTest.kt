package com.reivex.browser.proxy

import com.reivex.browser.downloads.DownloadHttp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DownloadProxyTransportTest {
    @Test fun directHttpAndRedirectStayOnTheExplicitProxyWithoutForwardingOriginAuth() {
        fixture(
            "HTTP/1.1 302 Found\r\nLocation: http://other.invalid/file\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
            "HTTP/1.1 200 OK\r\nContent-Length: 3\r\nConnection: close\r\n\r\nyes",
        ) { port ->
            val cfg = DownloadProxyPolicy.parse("127.0.0.1", port.toString(), "", "")
            DownloadTransferProxy(cfg).use { proxy ->
                runBlocking {
                    DownloadHttp.connectTransfer(
                        "http://origin.invalid/file", mapOf("Authorization" to "Basic b3JpZ2lu"),
                        0, null, stillActive = { true }, transferProxy = proxy,
                    ).use { response ->
                        assertEquals(200, response.connection.responseCode)
                        assertEquals("yes", response.connection.inputStream.bufferedReader().readText())
                    }
                }
            }
        }.let { captured ->
            assertTrue(captured[0].startsWith("GET http://origin.invalid/file HTTP/1.1"))
            assertTrue(captured[1].startsWith("GET http://other.invalid/file HTTP/1.1"))
            assertTrue(captured[0].contains("Authorization: Basic b3JpZ2lu", ignoreCase = true))
            assertFalse(captured[1].contains("Authorization", ignoreCase = true))
            assertFalse(captured.any { it.contains("Proxy-Authorization", ignoreCase = true) })
        }
    }

    @Test fun onlyRealConnectChallengeGetsAuthAndRejectedCredentialsStop() {
        val rejected =
            "HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"test\"\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        fixture(rejected, rejected) { port ->
            val cfg = DownloadProxyPolicy.parse("127.0.0.1", port.toString(), "a", "b")
            DownloadTransferProxy(cfg).use { proxy ->
                val error = assertThrows(DownloadProxyFailure::class.java) {
                    runBlocking {
                        DownloadHttp.connectTransfer("https://origin.invalid/file",
                            mapOf("Authorization" to "Basic b3JpZ2lu"), 0, null,
                            stillActive = { true }, transferProxy = proxy,
                        ).close()
                    }
                }
                assertTrue(error.permanent)
            }
        }.let { captured ->
            assertTrue(captured.all { it.startsWith("CONNECT origin.invalid:443 HTTP/1.1") })
            assertFalse(captured[0].contains("Proxy-Authorization", ignoreCase = true))
            assertTrue(captured[1].contains("Proxy-Authorization: Basic YTpi", ignoreCase = true))
            assertFalse(captured.any { it.contains("Basic b3JpZ2lu") })
        }
    }

    @Test fun authenticatedProxyRefusesPlainHttpBeforeOpeningConnection() {
        // This endpoint is only a placeholder: no outbound connection is needed.
        val cfg = DownloadProxyPolicy.parse("proxy.invalid", "8080", "a", "b")
        DownloadTransferProxy(cfg).use { proxy ->
            val error = assertThrows(DownloadProxyFailure::class.java) {
                runBlocking {
                    DownloadHttp.connectTransfer("http://origin.invalid/file", emptyMap(), 0, null,
                        stillActive = { true }, transferProxy = proxy).close()
                }
            }
            assertTrue(error.permanent)
            assertTrue(error.message.orEmpty().contains("exige download HTTPS"))
        }
    }

    private fun fixture(vararg responses: String, run: (port: Int) -> Unit): List<String> {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5_000
            val executor = Executors.newSingleThreadExecutor()
            try {
                val result = executor.submit<List<String>> {
                    responses.map { reply ->
                        server.accept().use { socket ->
                            socket.readHeaders().also {
                                socket.getOutputStream().apply { write(reply.toByteArray(Charsets.US_ASCII)); flush() }
                            }
                        }
                    }
                }
                run(server.localPort)
                return result.get(5, TimeUnit.SECONDS)
            } finally {
                executor.shutdownNow()
            }
        }
    }

    private fun Socket.readHeaders(): String {
        soTimeout = 3_000
        val reader = getInputStream().bufferedReader(Charsets.US_ASCII)
        return buildString {
            repeat(64) {
                val line = reader.readLine().orEmpty()
                if (line.isEmpty()) return@buildString
                appendLine(line)
            }
            error("Mais de 64 linhas de cabeçalho")
        }
    }
}
