package com.reivex.browser.filehub.sftp

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A probe result can only be created after JSch validated the SSH exchange signature and the pin. */
internal class VerifiedSftpEndpoint private constructor(internal val endpoint: SftpEndpoint) {
    companion object {
        suspend fun verify(endpoint: SftpEndpoint): VerifiedSftpEndpoint {
            val socket = AbortableSftpSocket(endpoint)
            return runSftp(socket, OPERATION_TIMEOUT) {
                var session: Session? = null
                try {
                    val pin = ExactHostPin(endpoint, probeOnly = true)
                    session = newSession(endpoint, socket, "reivex-pin-check", pin)
                    try {
                        session.connect(READ_TIMEOUT)
                        // The callback must stop the handshake before authentication starts.
                        throw SftpReadException(SftpFailure.CONNECT)
                    } catch (_: HostPinMatched) {
                        VerifiedSftpEndpoint(endpoint)
                    } catch (_: JSchException) {
                        throw SftpReadException(if (pin.rejected) SftpFailure.KEY_MISMATCH else SftpFailure.CONNECT)
                    }
                } finally {
                    socket.close()
                    session?.disconnect()
                }
            }
        }
    }
}

internal class SftpReadConnection private constructor(
    private val socket: AbortableSftpSocket,
    private val files: SftpScopedFiles,
) : Closeable {
    val root: SftpPath get() = files.root

    suspend fun list(folder: SftpPath): SftpListing =
        runSftp(socket, OPERATION_TIMEOUT) {
            try {
                files.list(folder)
            } catch (error: SftpException) {
                throw SftpReadException(if (error.id == 2 || error.id == 3) SftpFailure.PATH else SftpFailure.TRANSFER)
            }
        }

    suspend fun save(
        entry: SftpEntry,
        openDestination: () -> OutputStream,
        progress: (Long) -> Unit,
    ): Long = coroutineScope {
        val lastActivity = AtomicLong(System.nanoTime())
        val request = async {
            runSftp(socket) {
                try {
                    val destination = {
                        try {
                            SftpLocalOutput(openDestination())
                        } catch (_: Exception) {
                            throw SftpReadException(SftpFailure.STORAGE)
                        }
                    }
                    files.save(entry, destination, socket::requireOpen, progress) {
                        lastActivity.set(System.nanoTime())
                    }
                } catch (_: SftpException) {
                    throw SftpReadException(SftpFailure.TRANSFER)
                } catch (_: IOException) {
                    throw SftpReadException(SftpFailure.TRANSFER)
                }
            }
        }
        var result: Long? = null
        while (result == null) {
            result = withTimeoutOrNull(5_000L) { request.await() }
            if (result == null && System.nanoTime() - lastActivity.get() >=
                TimeUnit.MILLISECONDS.toNanos(OPERATION_TIMEOUT)
            ) {
                request.cancel()
                throw SftpReadException(SftpFailure.TIMEOUT)
            }
        }
        result
    }

    /** A dedicated queue session is never shared with directory browsing. */
    internal suspend fun receiveReviewed(
        entry: SftpEntry,
        permittedReadSize: (Int) -> Int,
        writeChunk: suspend (ByteArray, Int) -> Unit,
    ): Long {
        val source = queuedIo { files.openReviewed(entry, socket::requireOpen) }
        return copyReviewedSftpBody(
            source.size, permittedReadSize,
            read = { buffer, length -> queuedIo { source.read(buffer, length) } },
            finish = { queuedIo { source.use { it.verifyEnd() } } },
            writeChunk = writeChunk,
        )
    }

    // Only blocking SSH operations use the bounded executor and have a network deadline.
    private suspend fun <T : Any> queuedIo(action: () -> T): T =
        runSftp(socket, OPERATION_TIMEOUT) {
            try {
                action()
            } catch (_: SftpException) {
                throw SftpReadException(SftpFailure.TRANSFER)
            } catch (_: IOException) {
                throw SftpReadException(SftpFailure.TRANSFER)
            }
        }

    /** Closing the transport socket unblocks both JSch's session thread and pending channel reads. */
    override fun close() = socket.close()

    companion object {
        suspend fun connect(
            verified: VerifiedSftpEndpoint,
            root: SftpPath,
            username: String,
            password: ByteArray,
        ): Pair<SftpReadConnection, SftpListing> =
            connectPrepared(verified, root, username, password) { files ->
                try {
                    files.list(root)
                } catch (_: SftpException) {
                    throw SftpReadException(SftpFailure.PATH)
                }
            }

        internal suspend fun connectForQueue(
            verified: VerifiedSftpEndpoint, root: SftpPath, username: String, password: ByteArray,
        ): SftpReadConnection = connectPrepared(verified, root, username, password) {}.first

        private suspend fun <T : Any> connectPrepared(
            verified: VerifiedSftpEndpoint, root: SftpPath, username: String, password: ByteArray,
            prepare: (SftpScopedFiles) -> T,
        ): Pair<SftpReadConnection, T> {
            try {
                if (username.isBlank() || username.toByteArray(Charsets.UTF_8).size > 256 ||
                    username.any(Char::isISOControl) || password.isEmpty() || password.size > 1024
                ) throw SftpReadException(SftpFailure.INVALID_SETTINGS)
                val endpoint = verified.endpoint
                val socket = AbortableSftpSocket(endpoint)
                return runSftp(socket, OPERATION_TIMEOUT) {
                    var session: Session? = null
                    try {
                        val pin = ExactHostPin(endpoint, probeOnly = false)
                        session = newSession(endpoint, socket, username, pin)
                        // JSch wipes its own copy after connect(); ours is wiped in the outer finally.
                        socket.requireOpen()
                        session.setPassword(password)
                        try {
                            session.connect(READ_TIMEOUT)
                        } catch (_: JSchException) {
                            throw SftpReadException(
                                when {
                                    pin.rejected -> SftpFailure.KEY_MISMATCH
                                    pin.checked -> SftpFailure.SIGN_IN
                                    else -> SftpFailure.CONNECT
                                },
                            )
                        }
                        // Channel selection is fixed; no exec/shell or dynamic remote path commands.
                        val channel = session.openChannel("sftp") as ChannelSftp
                        channel.connect(READ_TIMEOUT)
                        val files = SftpScopedFiles(JschReadTransport(channel), root)
                        SftpReadConnection(socket, files) to prepare(files)
                    } catch (error: Exception) {
                        socket.close()
                        session?.disconnect()
                        if (error is JSchException) throw SftpReadException(SftpFailure.CONNECT)
                        throw error
                    }
                }
            } finally {
                password.fill(0)
            }
        }
    }
}

/**
 * Receives a reviewed queued file from offset zero. The callback must write only to this
 * attempt's private stage (not a public or append-mode output), and may suspend for pacing.
 * The buffer is reused and must not be retained. Publish only after this returns successfully.
 */
internal suspend fun receiveReviewedSftp(
    request: SftpQueuedSecret,
    permittedReadSize: (Int) -> Int,
    writeChunk: suspend (ByteArray, Int) -> Unit,
): Long {
    val source = request.source
    val verified = VerifiedSftpEndpoint.verify(source.endpoint)
    return SftpReadConnection.connectForQueue(verified, source.root, request.username, request.passwordBytes())
        .use { it.receiveReviewed(source.reviewed, permittedReadSize, writeChunk) }
}

internal suspend fun copyReviewedSftpBody(
    expectedSize: Long,
    permittedReadSize: (Int) -> Int,
    read: suspend (ByteArray, Int) -> Int,
    finish: suspend () -> Unit,
    writeChunk: suspend (ByteArray, Int) -> Unit,
): Long {
    require(expectedSize in 1L..SFTP_QUEUE_MAX_FILE_BYTES)
    val buffer = ByteArray(128 * 1024)
    var saved = 0L
    while (saved < expectedSize) {
        currentCoroutineContext().ensureActive()
        val maximum = minOf(buffer.size.toLong(), expectedSize - saved).toInt()
        val requested = permittedReadSize(maximum)
        require(requested in 1..maximum) { "Invalid SFTP read budget" }
        val count = read(buffer, requested)
        if (count !in 1..requested) throw SftpReadException(SftpFailure.CHANGED)
        currentCoroutineContext().ensureActive()
        writeChunk(buffer, count)
        saved += count
    }
    currentCoroutineContext().ensureActive()
    finish()
    return saved
}

private class SftpLocalOutput(private val output: OutputStream) : OutputStream() {
    override fun write(value: Int) = writing { output.write(value) }
    override fun write(data: ByteArray, start: Int, size: Int) = writing { output.write(data, start, size) }
    override fun close() = writing { output.close() }

    private inline fun writing(action: () -> Unit) {
        try {
            action()
        } catch (_: IOException) {
            throw SftpReadException(SftpFailure.STORAGE)
        } catch (_: SecurityException) {
            throw SftpReadException(SftpFailure.STORAGE)
        }
    }
}

private class HostPinMatched : JSchException("Identity verified without authentication")

private class ExactHostPin(
    private val endpoint: SftpEndpoint,
    private val probeOnly: Boolean,
) : HostKeyRepository {
    var checked = false
        private set
    var rejected = false
        private set

    override fun check(host: String, key: ByteArray): Int {
        checked = true
        if (!endpoint.matches(host, key)) {
            rejected = true
            return HostKeyRepository.CHANGED
        }
        if (probeOnly) throw HostPinMatched()
        return HostKeyRepository.OK
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) = error("No mutable host keys")
    override fun remove(host: String?, type: String?) = error("No mutable host keys")
    override fun remove(host: String?, type: String?, key: ByteArray?) = error("No mutable host keys")
    override fun getKnownHostsRepositoryID(): String = "Explicit host and port pin"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
}

private fun newSession(
    endpoint: SftpEndpoint,
    socket: AbortableSftpSocket,
    username: String,
    pin: ExactHostPin,
): Session =
    JSch().getSession(username, endpoint.host, endpoint.port).apply {
        setHostKeyAlias(endpoint.pinScope)
        hostKeyRepository = pin
        setSocketFactory(socket)
        setDaemonThread(true)
        timeout = READ_TIMEOUT
        setConfig(
            java.util.Properties().apply {
                setProperty("StrictHostKeyChecking", "yes")
                setProperty("enable_strict_kex", "yes")
                setProperty("FingerprintHash", "sha256")
                setProperty("PreferredAuthentications", "password")
                // Do not silently opt into unauthenticated servers, SHA-1, or providers not
                // guaranteed by the Android 24 platform. GCM does not use SSH compression.
                setProperty("enable_auth_none", "no")
                setProperty("MaxAuthTries", "1")
                setProperty("server_host_key", endpoint.keyType.algorithms)
                setProperty("kex", "ecdh-sha2-nistp256,diffie-hellman-group14-sha256")
                setProperty("CheckCiphers", "")
                setProperty("CheckKexes", "")
                setProperty("CheckSignatures", "")
                setProperty("cipher.c2s", "aes128-gcm@openssh.com,aes256-gcm@openssh.com")
                setProperty("cipher.s2c", "aes128-gcm@openssh.com,aes256-gcm@openssh.com")
                setProperty("mac.c2s", "hmac-sha2-256,hmac-sha2-512")
                setProperty("mac.s2c", "hmac-sha2-256,hmac-sha2-512")
                setProperty("compression.c2s", "none")
                setProperty("compression.s2c", "none")
                setProperty("host_certificate_to_key_fallback", "no")
            },
        )
    }

private class JschReadTransport(private val channel: ChannelSftp) : SftpReadTransport {
    override fun lstat(path: String) = channel.lstat(path).checkedAttributes()
    override fun canonicalPath(path: String): String = channel.realpath(path)
    override fun list(path: String, visit: (String, SftpAttributes) -> Boolean) {
        channel.ls(path, ChannelSftp.LsEntrySelector { entry ->
            if (visit(entry.filename, entry.attrs.checkedAttributes())) ChannelSftp.LsEntrySelector.CONTINUE
            else ChannelSftp.LsEntrySelector.BREAK
        })
    }
    override fun openRead(path: String) = channel.get(path)

    private fun SftpATTRS.checkedAttributes() = SftpAttributes(
        when {
            isDir -> SftpAttributes.Type.DIRECTORY
            isReg -> SftpAttributes.Type.FILE
            else -> SftpAttributes.Type.UNSUPPORTED
        },
        size.takeIf { flags and SftpATTRS.SSH_FILEXFER_ATTR_SIZE != 0 && it >= 0 },
        mTime.takeIf { flags and SftpATTRS.SSH_FILEXFER_ATTR_ACMODTIME != 0 },
    )
}

private class AbortableSftpSocket(private val endpoint: SftpEndpoint) : SocketFactory, Closeable {
    private val aborted = AtomicBoolean(false)
    private val socket = AtomicReference<Socket?>()

    override fun createSocket(host: String, port: Int): Socket {
        if (host != endpoint.host || port != endpoint.port) throw IOException()
        requireOpen()
        val connection = Socket()
        if (!socket.compareAndSet(null, connection)) {
            connection.close()
            throw IOException()
        }
        try {
            requireOpen()
            connection.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT)
            requireOpen()
            return connection
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    override fun getInputStream(socket: Socket) = socket.getInputStream()
    override fun getOutputStream(socket: Socket) = socket.getOutputStream()

    fun requireOpen() {
        if (aborted.get() || Thread.currentThread().isInterrupted) throw IOException()
    }

    override fun close() {
        aborted.set(true)
        runCatching { socket.getAndSet(null)?.close() }
    }
}

private const val CONNECT_TIMEOUT = 10_000
private const val READ_TIMEOUT = 15_000
private const val OPERATION_TIMEOUT = 45_000L
private val sftpExecutor = ThreadPoolExecutor(
    2, 2, 30, TimeUnit.SECONDS, ArrayBlockingQueue(8),
    { action -> Thread(action, "ReiVex-SFTP").apply { isDaemon = true } },
).apply { allowCoreThreadTimeOut(true) }

private suspend fun <T : Any> runSftp(
    socket: AbortableSftpSocket,
    deadline: Long? = null,
    action: () -> T,
): T {
    suspend fun request(): T = suspendCancellableCoroutine { continuation ->
        try {
            val work = sftpExecutor.submit {
                try {
                    socket.requireOpen()
                    continuation.resume(action())
                } catch (error: Exception) {
                    continuation.resumeWithException(error)
                }
            }
            continuation.invokeOnCancellation {
                socket.close()
                work.cancel(true)
                (work as? Runnable)?.let(sftpExecutor::remove)
            }
        } catch (_: RejectedExecutionException) {
            socket.close()
            continuation.resumeWithException(SftpReadException(SftpFailure.CONNECT))
        }
    }
    if (deadline == null) return request()
    return withTimeoutOrNull(deadline) { request() } ?: throw SftpReadException(SftpFailure.TIMEOUT)
}
