package com.reivex.browser.integration

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Locale
import kotlin.concurrent.thread

internal data class TransferRequest(val path: String, val headers: Map<String, String>) {
    fun header(key: String) = headers[key.lowercase(Locale.ROOT)]
}

internal data class TransferReply(
    val status: String = "200 OK",
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray = byteArrayOf(),
)

/** A bounded one-request-per-connection test server, bound only to loopback. */
internal class TransferLoopbackFixture : Closeable {
    private val socket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    val origin = "http://127.0.0.1:${socket.localPort}"
    private var worker: Thread? = null

    fun start(onRequest: (TransferRequest) -> TransferReply) {
        check(worker == null)
        worker = thread(isDaemon = true, name = "transfer-test-loopback") {
            while (!socket.isClosed) {
                try {
                    socket.accept().use { accepted ->
                        accepted.soTimeout = 3000
                        val reader = accepted.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val line = reader.readLine() ?: return@use
                        val path = line.split(' ').getOrNull(1) ?: return@use
                        val headers = LinkedHashMap<String, String>()
                        repeat(48) {
                            val header = reader.readLine() ?: return@use
                            if (header.isEmpty()) {
                                val reply = onRequest(TransferRequest(path, headers))
                                val prefix = buildString {
                                    append("HTTP/1.1 ").append(reply.status).append("\r\nConnection: close\r\n")
                                    reply.headers.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
                                    append("Content-Length: ").append(reply.body.size).append("\r\n\r\n")
                                }
                                accepted.getOutputStream().apply {
                                    write(prefix.toByteArray(Charsets.US_ASCII))
                                    write(reply.body)
                                    flush()
                                }
                                return@use
                            }
                            val key = header.substringBefore(':').lowercase(Locale.ROOT)
                            headers[key] = header.substringAfter(':').trim()
                        }
                    }
                } catch (_: java.io.IOException) {
                    if (socket.isClosed) return@thread
                }
            }
        }
    }

    override fun close() {
        socket.close()
        worker?.join(500)
    }
}
