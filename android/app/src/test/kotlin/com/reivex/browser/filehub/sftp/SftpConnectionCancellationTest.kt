package com.reivex.browser.filehub.sftp

import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.UUID
import kotlin.concurrent.thread

class SftpConnectionCancellationTest {
    @Test fun cancelsBlockedHandshakeAndClosesSocket() = runBlocking {
        cancelBlockedHandshake { VerifiedSftpEndpoint.verify(it) }
    }

    @Test fun queuedReadCancelsPinnedPreflightBeforeDeliveringAnyBytes() = runBlocking {
        cancelBlockedHandshake { endpoint ->
            val root = requireNotNull(SftpPath.parse("/share"))
            val entry = SftpEntry(requireNotNull(root.child("fixture.bin")), false, 1L, 5)
            val source = requireNotNull(SftpQueuedSource.review(endpoint, root, entry, UUID.randomUUID()))
            val secret = requireNotNull(SftpQueuedSecret.create(source, "fixture-user", "fixture-password"))
            receiveReviewedSftp(secret, { it }) { _, _ -> error("Unverified source delivered bytes") }
        }
    }

    private suspend fun cancelBlockedHandshake(connect: suspend (SftpEndpoint) -> Unit) = kotlinx.coroutines.coroutineScope {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5_000
            val requestReceived = CompletableFuture<Unit>()
            val eof = CompletableFuture<Int>()
            val fakeServer = thread(isDaemon = true) {
                try {
                    server.accept().use { connection ->
                        connection.soTimeout = 5_000
                        // Consume the client's version line but never send a server version.
                        val source = connection.getInputStream()
                        do {
                            val next = source.read()
                            if (next == -1 || next == '\n'.code) break
                        } while (true)
                        requestReceived.complete(Unit)
                        eof.complete(source.read())
                    }
                } catch (error: Exception) {
                    requestReceived.completeExceptionally(error)
                    eof.completeExceptionally(error)
                }
            }
            val endpoint = requireNotNull(
                SftpEndpoint.parse("127.0.0.1", server.localPort.toString(), "SHA256:" + "A".repeat(43))
            )
            val candidate = async { connect(endpoint) }
            withTimeout(5_000L) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    requestReceived.get(5, TimeUnit.SECONDS)
                }
                candidate.cancelAndJoin()
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    assertEquals(-1, eof.get(5, TimeUnit.SECONDS).toInt())
                }
            }
            fakeServer.join(1_000)
        }
    }
}
