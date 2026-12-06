package com.reivex.browser.filehub.ftps

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Limited explicit FTPS (RFC 4217): no cleartext authentication, PASV fallback, or remote writes. */
internal class FtpsReadClient(
    private val endpoint: FtpsEndpoint,
    private val ssl: SSLContext = SSLContext.getInstance("TLS").apply { init(null, null, null) },
) : Closeable {
    private val socketLock = Any()
    private val commands = Mutex()
    private var closed = false
    private var rawControl: Socket? = null
    private var rawData: Socket? = null
    private var control: SSLSocket? = null
    private var data: SSLSocket? = null
    private lateinit var controlInput: InputStream
    private lateinit var controlOutput: OutputStream
    private lateinit var verifiedLeaf: ByteArray

    suspend fun connect(user: String, password: String): List<FtpsEntry> = io {
        if (!ftpsCredential(user) || !ftpsCredential(password)) fail(FtpsProblem.SETTINGS)
        val socket = attach(Socket(Proxy.NO_PROXY), isData = false)
        socket.connect(InetSocketAddress(endpoint.host, endpoint.port), CONNECT_TIMEOUT)
        socket.soTimeout = SOCKET_TIMEOUT
        controlInput = socket.getInputStream()
        controlOutput = socket.getOutputStream()
        accept(220)
        command("AUTH TLS", 234, problem = FtpsProblem.TLS)
        val secured = tls(socket, endpoint.port, isData = false)
        verifiedLeaf = leaf(secured)
        controlInput = BufferedInputStream(secured.getInputStream())
        controlOutput = secured.getOutputStream()
        val login = command("USER $user", 230, 331, problem = FtpsProblem.AUTH)
        if (login.code == 331) command("PASS $password", 230, problem = FtpsProblem.AUTH)
        command("PBSZ 0", 200, problem = FtpsProblem.TLS)
        command("PROT P", 200, problem = FtpsProblem.TLS)
        command("TYPE I", 200)
        listNow(emptyList())
    }

    suspend fun list(children: List<String>): List<FtpsEntry> = io { listNow(children) }

    /** The caller supplies a private staging stream, never an already published SAF document. */
    suspend fun fetch(children: List<String>, reviewed: FtpsFile, output: OutputStream) {
        fetchPaced(children, reviewed) { buffer, count ->
            blockingIo {
                try {
                    output.write(buffer, 0, count)
                } catch (_: java.io.IOException) {
                    fail(FtpsProblem.STORAGE)
                }
            }
        }
    }

    /**
     * Receives one bounded chunk at a time. The caller may suspend in [writeChunk] for a rate
     * limiter and must consume the shared buffer before returning. Nothing is complete until
     * exact data EOF and the protected control-channel completion reply have both succeeded.
     * The destination must remain private until then.
     */
    suspend fun fetchPaced(
        children: List<String>,
        reviewed: FtpsFile,
        permittedReadSize: (maximum: Int) -> Int = { it },
        writeChunk: suspend (buffer: ByteArray, count: Int) -> Unit,
    ) = commands.withLock {
        withTimeout(10 * 60_000L) {
            withContext(Dispatchers.IO) {
                var opened: OpenDataTransfer? = null
                var completed = false
                try {
                    val transfer = blockingIo {
                        recheckFile(children, reviewed)
                        openTransfer("RETR ${reviewed.name}")
                    }
                    opened = transfer
                    val source = blockingIo { transfer.secured.inputStream }
                    val buffer = ByteArray(64 * 1024)
                    var left = reviewed.size
                    while (left > 0) {
                        val maximum = minOf(buffer.size.toLong(), left).toInt()
                        val requested = permittedReadSize(maximum)
                        require(requested in 1..maximum) { "Invalid FTPS read budget" }
                        val count = blockingIo { source.read(buffer, 0, requested) }
                        if (count <= 0) fail(FtpsProblem.CHANGED)
                        writeChunk(buffer, count)
                        left -= count
                    }
                    blockingIo {
                        if (source.read() != -1) fail(FtpsProblem.CHANGED)
                        source.close()
                        finishTransfer(transfer)
                    }
                    completed = true
                } finally {
                    // Also close if cancellation happens in the suspending consumer, where no
                    // blocking socket operation has a cancellation handler installed.
                    if (!completed) close()
                    opened?.let { releaseData(it.raw) }
                }
            }
        }
    }

    private fun recheckFile(children: List<String>, reviewed: FtpsFile) {
        if (!ftpsLiteralName(reviewed.name) || reviewed.size !in 0..FTPS_MAX_FILE) fail(FtpsProblem.CHANGED)
        if (listNow(children).filterIsInstance<FtpsFile>().singleOrNull { it.name == reviewed.name } != reviewed) {
            fail(FtpsProblem.CHANGED)
        }
    }

    private fun listNow(children: List<String>): List<FtpsEntry> {
        val path = ftpsDirectoryPath(endpoint, children) ?: fail(FtpsProblem.DIRECTORY)
        command("CWD $path", 250, problem = FtpsProblem.DIRECTORY)
        val reported = command("PWD", 257, problem = FtpsProblem.DIRECTORY).last
        // Reject aliases or a directory resolved outside the reviewed path.
        val quotedPath = parsePwd(reported) ?: fail(FtpsProblem.DIRECTORY)
        if (quotedPath != path && !(path != "/" && quotedPath == "$path/")) fail(FtpsProblem.DIRECTORY)
        return transfer("MLSD") { stream ->
            val source = BufferedInputStream(stream)
            var bytes = 0
            var records = 0
            val seen = hashSetOf<String>()
            val result = mutableListOf<FtpsEntry>()
            while (true) {
                val line = line(source, 1536, eof = true, problem = FtpsProblem.LISTING) {
                    if (++bytes > FTPS_MAX_LISTING_BYTES) fail(FtpsProblem.LISTING)
                } ?: break
                if (++records > FTPS_MAX_LISTING_RECORDS) fail(FtpsProblem.LISTING)
                val entry = ftpsEntryFromMlsd(line) ?: continue
                if (!seen.add(entry.name)) fail(FtpsProblem.LISTING)
                result += entry
            }
            result.sortedWith(compareBy<FtpsEntry> { it !is FtpsFolder }.thenBy { it.name.lowercase(java.util.Locale.ROOT) })
        }
    }

    private data class OpenDataTransfer(val raw: Socket, val secured: SSLSocket)

    private fun <T> transfer(transferCommand: String, body: (InputStream) -> T): T {
        val opened = openTransfer(transferCommand)
        try {
            val result = opened.secured.inputStream.use(body)
            finishTransfer(opened)
            return result
        } finally {
            releaseData(opened.raw)
        }
    }

    private fun openTransfer(transferCommand: String): OpenDataTransfer {
        val parent = control ?: fail(FtpsProblem.TRANSFER)
        val passive = command("EPSV", 229).last
        val port = parseEpsv(passive)?.takeIf { ftpsPassivePort(it, parent.port) } ?: fail(FtpsProblem.TRANSFER)
        // EPSV supplies a port only. The already verified control peer is the only possible address.
        val socket = attach(Socket(Proxy.NO_PROXY), isData = true)
        var opened = false
        try {
            socket.connect(InetSocketAddress(parent.inetAddress, port), CONNECT_TIMEOUT)
            socket.soTimeout = SOCKET_TIMEOUT
            command(transferCommand, 125, 150)
            val secured = tls(socket, port, isData = true)
            if (parent.inetAddress != secured.inetAddress || !MessageDigest.isEqual(verifiedLeaf, leaf(secured))) {
                fail(FtpsProblem.TLS)
            }
            val transfer = OpenDataTransfer(socket, secured)
            opened = true
            return transfer
        } finally {
            if (!opened) releaseData(socket)
        }
    }

    private fun finishTransfer(transfer: OpenDataTransfer) {
        transfer.secured.close()
        accept(226, 250)
    }

    private fun tls(socket: Socket, port: Int, isData: Boolean): SSLSocket {
        val secured = ssl.socketFactory.createSocket(socket, endpoint.host, port, true) as? SSLSocket
            ?: fail(FtpsProblem.TLS)
        val accepted = synchronized(socketLock) {
            if (closed) false else {
                if (isData) data = secured else control = secured
                true
            }
        }
        if (!accepted) { secured.close(); fail(FtpsProblem.TRANSFER) }
        secured.useClientMode = true
        secured.soTimeout = SOCKET_TIMEOUT
        val modern = secured.enabledProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }
        if (modern.isEmpty()) fail(FtpsProblem.TLS)
        secured.enabledProtocols = modern.toTypedArray()
        // Android's platform trust validates the chain, and HTTPS matching covers the entered hostname or IP SAN.
        secured.sslParameters = secured.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        secured.startHandshake()
        return secured
    }

    private fun leaf(socket: SSLSocket): ByteArray =
        socket.session.peerCertificates.firstOrNull()?.encoded ?: fail(FtpsProblem.TLS)

    private fun attach(socket: Socket, isData: Boolean): Socket {
        synchronized(socketLock) {
            if (!closed) {
                if (isData) rawData = socket else rawControl = socket
                return socket
            }
        }
        socket.close()
        fail(FtpsProblem.TRANSFER)
    }

    private fun releaseData(socket: Socket) {
        val secured = synchronized(socketLock) {
            val previous = data
            if (rawData === socket) {
                rawData = null
                data = null
            }
            previous
        }
        runCatching { socket.close() }
        runCatching { secured?.close() }
    }

    override fun close() {
        val sockets = synchronized(socketLock) {
            if (closed) return
            closed = true
            listOfNotNull(rawData, rawControl, data, control)
        }
        // Close the raw transports first to interrupt control, data or handshake reads.
        sockets.forEach { runCatching { it.close() } }
    }

    private suspend fun <T> io(timeout: Long = 45_000L, action: () -> T): T =
        commands.withLock {
            withTimeout(timeout) { withContext(Dispatchers.IO) { blockingIo(action) } }
        }

    /** Install cancellation before starting the synchronous socket operation on Dispatchers.IO. */
    private suspend fun <T> blockingIo(action: () -> T): T =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { close() }
            if (!continuation.isActive) return@suspendCancellableCoroutine
            val result = try {
                Result.success(action())
            } catch (failure: Exception) {
                close()
                Result.failure(when (failure) {
                    is FtpsReadException -> failure
                    is SSLException, is java.security.GeneralSecurityException -> FtpsReadException(FtpsProblem.TLS)
                    is SocketTimeoutException -> FtpsReadException(FtpsProblem.TIMEOUT)
                    else -> FtpsReadException(FtpsProblem.TRANSFER)
                })
            }
            continuation.resumeWith(result)
        }

    private fun command(text: String, vararg expected: Int, problem: FtpsProblem = FtpsProblem.TRANSFER): Reply {
        // All dynamic command parameters have already been validated; retain a final framing check.
        if (text.any(Char::isISOControl)) fail(problem)
        controlOutput.write((text + "\r\n").toByteArray(Charsets.UTF_8))
        controlOutput.flush()
        return accept(*expected, problem = problem)
    }

    private fun accept(vararg expected: Int, problem: FtpsProblem = FtpsProblem.TRANSFER): Reply {
        val first = line(controlInput, MAX_REPLY_LINE, problem = problem) ?: fail(problem)
        val code = first.take(3).takeIf { it.length == 3 && it.all { c -> c in '0'..'9' } }?.toInt() ?: fail(problem)
        if (code !in expected || first.length < 4 || first[3] !in " -") fail(problem)
        if (first[3] == ' ') return Reply(code, first)
        repeat(MAX_REPLY_LINES) {
            val current = line(controlInput, MAX_REPLY_LINE, problem = problem) ?: fail(problem)
            if (current.startsWith("$code ")) return Reply(code, current)
        }
        fail(problem)
    }

    private data class Reply(val code: Int, val last: String)
    companion object {
        private const val CONNECT_TIMEOUT = 8_000
        private const val SOCKET_TIMEOUT = 10_000
        private const val MAX_REPLY_LINE = 6144
        private const val MAX_REPLY_LINES = 32
    }
}

internal fun parseEpsv(reply: String): Int? {
    val open = reply.indexOf('(')
    val close = reply.indexOf(')', open + 1)
    if (open < 0 || close <= open || close - open !in 6..10) return null
    val fields = reply.substring(open + 1, close)
    val delimiter = fields.first()
    if (delimiter.code !in 33..126 || delimiter in '0'..'9' || delimiter in "()") return null
    if (fields.take(3).any { it != delimiter } || fields.last() != delimiter || fields.count { it == delimiter } != 4) return null
    return fields.substring(3, fields.lastIndex).takeIf { n -> n.all { it in '0'..'9' } }?.toIntOrNull()
}

internal fun parsePwd(reply: String): String? {
    if (!reply.startsWith("257 \"")) return null
    var i = 5
    val result = StringBuilder()
    while (i < reply.length) {
        val char = reply[i++]
        if (char != '"') {
            result.append(char)
        } else if (reply.getOrNull(i) == '"') {
            result.append('"')
            i++
        } else return result.toString()
    }
    return null
}

private fun line(
    input: InputStream, limit: Int, eof: Boolean = false, problem: FtpsProblem, count: () -> Unit = {},
): String? {
    val bytes = ByteArrayOutputStream()
    while (true) {
        val b = input.read()
        if (b == -1) {
            if (bytes.size() == 0 && eof) return null
            fail(problem)
        }
        count()
        if (b == 13) {
            if (input.read() != 10) fail(problem)
            count()
            break
        }
        if (b == 10 || b == 0 || bytes.size() >= limit) fail(problem)
        bytes.write(b)
    }
    return try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
    } catch (_: java.nio.charset.CharacterCodingException) {
        fail(problem)
    }
}

private fun fail(problem: FtpsProblem): Nothing = throw FtpsReadException(problem)
