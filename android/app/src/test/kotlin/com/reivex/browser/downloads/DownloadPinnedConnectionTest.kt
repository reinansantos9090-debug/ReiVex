package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import kotlin.concurrent.thread

/**
 * Pin multi-IP: when the first validated address refuses the connection,
 * the pinned OkHttp hop must fall through to the next validated address
 * instead of failing the whole attempt (the queue retry would re-resolve
 * to the same order and hit the same dead first IP forever).
 */
class DownloadPinnedConnectionTest {
    @Test fun deadFirstPinnedAddressFallsThroughToNext() {
        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 8_000
            val worker = thread(isDaemon = true) {
                server.accept().use { socket ->
                    socket.soTimeout = 8_000
                    val lines = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    while (true) {
                        val line = lines.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    socket.getOutputStream().apply {
                        write(
                            ("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n" +
                                "Connection: close\r\n\r\nDATA").toByteArray(Charsets.ISO_8859_1),
                        )
                        flush()
                    }
                }
            }
            // 127.0.0.2 has nothing listening on this port: connect refused,
            // exactly like a dead anycast node in a validated pin list. The
            // constructor is used directly here, so the loopback addresses
            // stand in for already-validated public ones.
            val connection = DownloadOkHttpConnection(
                URL("http://cdn.example:" + server.localPort + "/seg1.ts"),
                pinnedAddresses = listOf(
                    InetAddress.getByName("127.0.0.2"),
                    InetAddress.getByName("127.0.0.1"),
                ),
            )
            try {
                connection.connectTimeout = 5_000
                connection.readTimeout = 5_000
                connection.requestMethod = "GET"
                assertEquals(200, connection.responseCode)
                assertEquals(
                    "DATA",
                    connection.inputStream.bufferedReader().use { it.readText() },
                )
            } finally {
                connection.disconnect()
            }
            worker.join(8_000)
            assertFalse("server did not finish", worker.isAlive)
        }
    }
}
