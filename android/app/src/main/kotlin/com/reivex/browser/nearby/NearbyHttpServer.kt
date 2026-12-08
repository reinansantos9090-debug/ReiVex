package com.reivex.browser.nearby

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import javax.net.ssl.SSLServerSocket

internal data class NearbyDeviceSession(
    val id: String,
    val deviceName: String,
    val connectedAt: Long,
    val lastSeen: Long,
    val queueStatusAllowed: Boolean = false,
)

/** A small, TLS-wrapped, single-request HTTP/1.1 server for the explicit transfer API. */
internal class NearbyHttpServer(
    private val address: Inet4Address,
    private val prefixLength: Int = 24,
    private val allowLoopbackForTest: Boolean = false,
    private val catalog: NearbyShareCatalog,
    private val store: NearbyTransferStore,
    private val webPage: ByteArray,
    private val tlsIdentity: NearbyTlsIdentity = NearbyTlsIdentity.create(address),
    pairingCode: String? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onSessionsChanged: (List<NearbyDeviceSession>) -> Unit = {},
    private val onTransferChanged: () -> Unit = {},
    private val queueStatusSnapshot: () -> NearbyQueueStatus = { NearbyQueueStatusPolicy.snapshot(emptyList()) },
    private val textEpoch: Long = store.sessionTextEpoch(),
) : Closeable {
    private val random = SecureRandom()
    @Volatile private var activePairingCode = (pairingCode ?: NearbySecurityPolicy.newPairingCode(random))
        .also { require(NearbySecurityPolicy.validPairCode(it)) }
    @Volatile private var activePairingToken = NearbySecurityPolicy.newSecret(random)
    @Volatile private var pairingExpiresAt = clock() + NearbySecurityPolicy.PAIR_CODE_LIFETIME_MS
    private val running = AtomicBoolean(true)
    private val server: SSLServerSocket = tlsIdentity.newServerSocket()
    private val socketLock = Any()
    private val activeSockets = mutableSetOf<Socket>()
    private val activeSessionBySocket = ConcurrentHashMap<Socket, String>()
    private val requestSlots = Semaphore(MAX_CONNECTIONS)
    private val sessionLock = Any()
    private val sessions = linkedMapOf<String, Session>()
    private val tickets = linkedMapOf<String, DownloadTicket>()
    private var failedPairAttempts = 0
    private var retryAfterMillis = 0L

    private data class Session(
        val id: String,
        val token: String,
        val device: String,
        val connectedAt: Long,
        var expiresAt: Long,
        var lastSeen: Long,
        var queueStatusAllowed: Boolean = false,
        var lastQueueStatusAt: Long = Long.MIN_VALUE,
    )

    private data class DownloadTicket(val sessionId: String, val offerId: String, val expiresAt: Long)

    private data class Request(
        val method: String,
        val target: String,
        val path: String,
        val headers: Map<String, String>,
        val input: InputStream,
    )

    val port: Int get() = server.localPort
    val baseUrl: String get() = "https://${address.hostAddress}:$port/"
    val hostHeader: String get() = NearbySecurityPolicy.expectedHost(address, port)
    val fingerprint: String get() = tlsIdentity.fingerprint
    val certificatePem: String get() = tlsIdentity.certificatePem
    val pairingCode: String get() = activePairingCode
    val pairingToken: String get() = activePairingToken
    val isRunning: Boolean get() = running.get()

    init {
        require(if (allowLoopbackForTest) address.isLoopbackAddress else NearbySecurityPolicy.isPrivateLanAddress(address)) { "O endereço precisa ser de uma rede local privada." }
        require(prefixLength in 1..32) { "Prefixo da rede local inválido." }
        server.reuseAddress = false
        server.soTimeout = SESSION_REAPER_INTERVAL_MS.toInt()
        server.bind(java.net.InetSocketAddress(address, 0), 16)
        thread(name = "ReiVex-nearby-accept", isDaemon = true) { acceptLoop() }
    }

    fun currentSessions(): List<NearbyDeviceSession> = synchronized(sessionLock) {
        pruneExpiredLocked()
        sessions.values.map { NearbyDeviceSession(it.id, it.device, it.connectedAt, it.lastSeen, it.queueStatusAllowed) }
    }

    /** Consent is volatile and belongs only to this live paired session. */
    fun setQueueStatusAllowed(sessionId: String, allowed: Boolean): Boolean {
        val changed = synchronized(sessionLock) {
            pruneExpiredLocked()
            val session = sessions[sessionId] ?: return@synchronized false
            if (session.queueStatusAllowed == allowed) return@synchronized true
            session.queueStatusAllowed = allowed
            session.lastQueueStatusAt = Long.MIN_VALUE
            true
        }
        if (changed) notifySessions()
        return changed
    }

    fun rotatePairingCredentials(): Boolean = synchronized(sessionLock) {
        if (!running.get()) return@synchronized false
        activePairingCode = NearbySecurityPolicy.newPairingCode(random)
        activePairingToken = NearbySecurityPolicy.newSecret(random)
        pairingExpiresAt = clock() + NearbySecurityPolicy.PAIR_CODE_LIFETIME_MS
        true
    }

    fun revoke(sessionId: String): Boolean {
        val changed = synchronized(sessionLock) {
            val removed = sessions.remove(sessionId) != null
            tickets.entries.removeAll { it.value.sessionId == sessionId }
            removed
        }
        if (changed) {
            activeSessionBySocket.entries.filter { it.value == sessionId }.forEach { runCatching { it.key.close() } }
            notifySessions()
        }
        return changed
    }

    private fun acceptLoop() {
        while (running.get()) {
            val socket = try {
                server.accept().apply {
                    soTimeout = SOCKET_TIMEOUT_MS
                    tcpNoDelay = true
                }
            } catch (_: SocketTimeoutException) {
                expireSessionsAndNotify()
                continue
            } catch (_: SocketException) {
                if (running.get()) close()
                return
            } catch (_: IOException) {
                if (running.get()) close()
                return
            }
            if (!isSameSubnet(socket.inetAddress as? Inet4Address)) {
                // Do not start a TLS handshake on the accept thread for an ineligible peer.
                runCatching { socket.close() }
                continue
            }
            if (!requestSlots.tryAcquire()) {
                // A TLS response would wait for the peer's handshake and could stall accept().
                runCatching { socket.close() }
                continue
            }
            val registered = synchronized(socketLock) {
                running.get() && activeSockets.add(socket)
            }
            if (!registered) {
                requestSlots.release()
                runCatching { socket.close() }
                continue
            }
            thread(name = "ReiVex-nearby-request", isDaemon = true) {
                try {
                    handle(socket)
                } catch (_: IOException) {
                    // A peer may cancel an in-progress upload or download.
                } catch (_: RuntimeException) {
                    runCatching { writeSimple(socket.getOutputStream(), 400, "Bad Request", "Solicitação inválida.") }
                } finally {
                    synchronized(socketLock) { activeSockets.remove(socket) }
                    activeSessionBySocket.remove(socket)
                    requestSlots.release()
                    runCatching { socket.close() }
                }
            }
        }
    }

    private fun handle(socket: Socket) {
        val input = BufferedInputStream(socket.getInputStream(), BUFFER_SIZE)
        val output = socket.getOutputStream()
        val request = parseRequest(input) ?: return writeSimple(output, 400, "Bad Request", "Solicitação inválida.")
        if (!NearbySecurityPolicy.validHost(request.headers["host"], hostHeader)) {
            return writeSimple(output, 421, "Misdirected Request", "Host não autorizado.")
        }
        if (request.method != "GET" && request.method != "POST") {
            return writeSimple(output, 405, "Method Not Allowed", "Método não permitido.", mapOf("Allow" to "GET, POST"))
        }
        if (!NearbySecurityPolicy.validTransferPath(request.path)) {
            return writeSimple(output, 404, "Not Found", "Rota não encontrada.")
        }
        val origin = request.headers["origin"]
        val fetchSite = request.headers["sec-fetch-site"]
        if (request.path.startsWith("/api/")) {
            val allowed = if (request.method == "POST") {
                NearbySecurityPolicy.validOrigin(origin, hostHeader)
            } else {
                NearbySecurityPolicy.validApiGetAccess(origin, fetchSite, hostHeader)
            }
            if (!allowed) return writeSimple(output, 403, "Forbidden", "Origem não autorizada.")
        } else if (request.path.startsWith("/transfer/")) {
            if ((origin != null && !NearbySecurityPolicy.validOrigin(origin, hostHeader)) ||
                (fetchSite != null && fetchSite.lowercase() != "same-origin")) {
                return writeSimple(output, 403, "Forbidden", "Origem não autorizada.")
            }
        } else if (origin != null && !NearbySecurityPolicy.validOrigin(origin, hostHeader)) {
            return writeSimple(output, 403, "Forbidden", "Origem não autorizada.")
        }
        if (request.headers.containsKey("transfer-encoding")) {
            return writeSimple(output, 501, "Not Implemented", "Transfer-Encoding não é aceito.")
        }
        val contentLength = request.headers["content-length"]?.toLongOrNull()
        if (request.headers.containsKey("content-length") && (contentLength == null || contentLength < 0)) {
            return writeSimple(output, 400, "Bad Request", "Tamanho inválido.")
        }
        if (request.method == "POST" && contentLength == null) {
            return writeSimple(output, 411, "Length Required", "Content-Length obrigatório.")
        }
        if (request.method == "GET" && (contentLength ?: 0L) > 0L) {
            return writeSimple(output, 400, "Bad Request", "GET não aceita corpo.")
        }

        when {
            request.method == "GET" && request.path == "/" -> sendPage(output)
            request.method == "POST" && request.path == "/api/pair" -> pair(request, output, contentLength!!)
            request.path == "/api/v1/queue-status" -> {
                if (request.method != "GET") return writeSimple(output, 405, "Method Not Allowed", "Método não permitido.", mapOf("Allow" to "GET"))
                when (authorizeQueueStatus(request.headers["authorization"], socket)) {
                    QueueStatusResult.Unauthorized -> writeJson(output, 401, JSONObject().put("error", "Sessão inválida ou expirada."))
                    QueueStatusResult.NotAllowed -> writeJson(output, 403, JSONObject().put("error", "Consulta não autorizada pelo aparelho anfitrião."))
                    QueueStatusResult.Throttled -> writeJson(output, 429, JSONObject().put("error", "Aguarde antes de consultar novamente."))
                    QueueStatusResult.Allowed -> writeJson(output, 200, queueStatusSnapshot().toJson())
                }
            }
            request.method == "GET" && request.path.startsWith("/transfer/") -> transferTicket(request.path.removePrefix("/transfer/"), output, socket)
            request.path.startsWith("/api/") -> {
                val session = authorize(request.headers["authorization"])
                if (session == null) return writeSimple(output, 401, "Unauthorized", "Sessão inválida ou expirada.")
                activeSessionBySocket[socket] = session.id
                when {
                    request.method == "GET" && request.path == "/api/offers" -> sendOffers(output)
                    request.method == "POST" && request.path.startsWith("/api/offers/") && request.path.endsWith("/ticket") ->
                        createDownloadTicket(request.path.removePrefix("/api/offers/").removeSuffix("/ticket").trimEnd('/'), output, session)
                    request.method == "POST" && request.path == "/api/upload" -> upload(request, output, contentLength!!, session)
                    request.method == "POST" && request.path == "/api/text" -> receiveText(request, output, contentLength!!, session)
                    request.method == "POST" && request.path == "/api/disconnect" && contentLength == 0L -> {
                        activeSessionBySocket.remove(socket)
                        try {
                            writeJson(output, 200, JSONObject().put("disconnected", true))
                        } finally {
                            revoke(session.id)
                        }
                    }
                    else -> writeSimple(output, 404, "Not Found", "Rota não encontrada.")
                }
            }
            else -> writeSimple(output, 404, "Not Found", "Rota não encontrada.")
        }
    }

    private fun isSameSubnet(remote: Inet4Address?): Boolean {
        if (remote == null) return false
        return NearbySecurityPolicy.isSameIpv4Subnet(address, remote, prefixLength)
    }

    private fun pair(request: Request, output: OutputStream, length: Long) {
        if (length !in 2..2_048 || !request.headers["content-type"].orEmpty().startsWith("application/json", true)) {
            return writeSimple(output, 415, "Unsupported Media Type", "Use JSON curto para parear.")
        }
        val body = readBody(request.input, length, 2_048) ?: return writeSimple(output, 400, "Bad Request", "Corpo inválido.")
        val payload = runCatching { JSONObject(String(body, StandardCharsets.UTF_8)) }.getOrNull()
            ?: return writeSimple(output, 400, "Bad Request", "JSON inválido.")
        val code = payload.optString("code")
        val deviceName = NearbySecurityPolicy.sanitizeDeviceName(payload.optString("deviceName"))
        val result = synchronized(sessionLock) {
            if (!running.get()) return@synchronized PairResult.Invalid
            val now = clock()
            pruneExpiredLocked()
            if (now < retryAfterMillis) return@synchronized PairResult.Blocked
            val matchesCode = NearbySecurityPolicy.validPairCode(code) &&
                NearbySecurityPolicy.matchesBearer(code, activePairingCode)
            val matchesToken = NearbySecurityPolicy.validPairingToken(code) &&
                NearbySecurityPolicy.matchesBearer(code, activePairingToken)
            if (now >= pairingExpiresAt || !(matchesCode || matchesToken)) {
                failedPairAttempts++
                if (failedPairAttempts >= MAX_PAIR_ATTEMPTS) {
                    failedPairAttempts = 0
                    retryAfterMillis = now + PAIR_BLOCK_MS
                }
                return@synchronized PairResult.Invalid
            }
            if (sessions.size >= MAX_SESSIONS) return@synchronized PairResult.Full
            failedPairAttempts = 0
            val sessionId = NearbySecurityPolicy.newSecret(random, 12)
            val token = NearbySecurityPolicy.newSecret(random)
            val session = Session(sessionId, token, deviceName, now, now + NearbySecurityPolicy.SESSION_LIFETIME_MS, now)
            sessions[sessionId] = session
            activePairingCode = NearbySecurityPolicy.newPairingCode(random)
            activePairingToken = NearbySecurityPolicy.newSecret(random)
            pairingExpiresAt = now + NearbySecurityPolicy.PAIR_CODE_LIFETIME_MS
            PairResult.Accepted(session)
        }
        when (result) {
            PairResult.Blocked -> writeJson(output, 429, JSONObject().put("error", "Muitas tentativas; aguarde 30 segundos."))
            PairResult.Invalid -> writeJson(output, 403, JSONObject().put("error", "Código inválido ou expirado."))
            PairResult.Full -> writeJson(output, 429, JSONObject().put("error", "Limite de dispositivos desta sessão atingido."))
            is PairResult.Accepted -> {
                writeJson(output, 200, JSONObject()
                    .put("token", result.session.token)
                    .put("deviceId", result.session.id)
                    .put("expiresInSeconds", NearbySecurityPolicy.SESSION_LIFETIME_MS / 1000))
                notifySessions()
            }
        }
    }

    private sealed class PairResult {
        data object Blocked : PairResult()
        data object Invalid : PairResult()
        data object Full : PairResult()
        data class Accepted(val session: Session) : PairResult()
    }

    private fun authorize(header: String?): Session? {
        val token = header?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
            ?.substringAfter(' ')?.takeIf { it.length <= 128 } ?: return null
        return synchronized(sessionLock) {
            pruneExpiredLocked()
            val session = sessions.values.firstOrNull { NearbySecurityPolicy.matchesBearer(token, it.token) } ?: return@synchronized null
            session.lastSeen = clock()
            session.expiresAt = session.lastSeen + NearbySecurityPolicy.SESSION_LIFETIME_MS
            session
        }
    }

    private sealed class QueueStatusResult {
        data object Unauthorized : QueueStatusResult()
        data object NotAllowed : QueueStatusResult()
        data object Throttled : QueueStatusResult()
        data object Allowed : QueueStatusResult()
    }

    /** Authenticate, check session consent and throttle under the same lock. */
    private fun authorizeQueueStatus(header: String?, socket: Socket): QueueStatusResult {
        val token = header?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
            ?.substringAfter(' ')?.takeIf { it.length <= 128 } ?: return QueueStatusResult.Unauthorized
        return synchronized(sessionLock) {
            pruneExpiredLocked()
            val session = sessions.values.firstOrNull { NearbySecurityPolicy.matchesBearer(token, it.token) }
                ?: return@synchronized QueueStatusResult.Unauthorized
            if (!session.queueStatusAllowed) return@synchronized QueueStatusResult.NotAllowed
            val now = clock()
            if (session.lastQueueStatusAt != Long.MIN_VALUE && now - session.lastQueueStatusAt < QUEUE_STATUS_INTERVAL_MS) {
                return@synchronized QueueStatusResult.Throttled
            }
            // Read-only status does not extend the lifetime of a pairing.
            session.lastQueueStatusAt = now
            activeSessionBySocket[socket] = session.id
            QueueStatusResult.Allowed
        }
    }

    private fun sendOffers(output: OutputStream) {
        val array = JSONArray()
        catalog.all().forEach { offer ->
            val json = JSONObject().put("id", offer.id).put("name", offer.name)
            when (offer) {
                is NearbyOffer.File -> json.put("kind", "file").put("bytes", offer.bytes)
                is NearbyOffer.Text -> json.put("kind", "text").put("text", offer.value)
            }
            array.put(json)
        }
        writeJson(output, 200, JSONObject().put("items", array))
    }

    private fun createDownloadTicket(id: String, output: OutputStream, session: Session) {
        if (!id.matches(Regex("[A-Za-z0-9_-]{16,64}"))) return writeJson(output, 404, JSONObject().put("error", "Item não encontrado."))
        val offer = catalog.find(id) as? NearbyOffer.File
            ?: return writeJson(output, 404, JSONObject().put("error", "Arquivo não encontrado."))
        val ticket = NearbySecurityPolicy.newSecret(random)
        synchronized(sessionLock) {
            pruneExpiredLocked()
            if (sessions[session.id] == null) return writeJson(output, 401, JSONObject().put("error", "Sessão encerrada."))
            tickets.entries.removeAll { it.value.expiresAt <= clock() }
            tickets[ticket] = DownloadTicket(session.id, offer.id, clock() + DOWNLOAD_TICKET_LIFETIME_MS)
        }
        writeJson(output, 200, JSONObject().put("url", "/transfer/$ticket"))
    }

    private fun transferTicket(ticketValue: String, output: OutputStream, socket: Socket) {
        if (!ticketValue.matches(Regex("[A-Za-z0-9_-]{32,64}"))) return writeSimple(output, 404, "Not Found", "Tíquete inválido.")
        val ticket = synchronized(sessionLock) {
            val item = tickets.remove(ticketValue) ?: return@synchronized null
            val now = clock()
            val session = sessions[item.sessionId]
            if (item.expiresAt <= now || session == null || session.expiresAt <= now) null else {
                session.lastSeen = now
                session.expiresAt = now + NearbySecurityPolicy.SESSION_LIFETIME_MS
                item
            }
        } ?: return writeSimple(output, 410, "Gone", "Tíquete expirado ou já utilizado.")
        activeSessionBySocket[socket] = ticket.sessionId
        val offer = catalog.find(ticket.offerId) as? NearbyOffer.File
            ?: return writeSimple(output, 410, "Gone", "Arquivo não disponível.")
        val source = offer.open() ?: return writeSimple(output, 410, "Gone", "O arquivo autorizado não está mais disponível.")
        source.use { input ->
            writeStream(output, 200, "OK", "application/octet-stream", offer.bytes,
                mapOf("Content-Disposition" to "attachment; filename*=UTF-8''${encodeHeaderName(offer.name)}")) { destination ->
                copyExactly(input, destination, offer.bytes)
            }
        }
        val sessionDevice = synchronized(sessionLock) { sessions[ticket.sessionId]?.device }
        if (sessionDevice != null) {
            store.recordOutgoing(offer.name, offer.bytes, sessionDevice)
            onTransferChanged()
        }
    }

    private fun upload(request: Request, output: OutputStream, length: Long, session: Session) {
        if (length > NearbySecurityPolicy.MAX_FILE_BYTES) return writeJson(output, 413, JSONObject().put("error", "O limite por arquivo é 256 MiB."))
        if (!request.headers["content-type"].orEmpty().startsWith("application/octet-stream", true)) {
            return writeSimple(output, 415, "Unsupported Media Type", "Envie o arquivo como bytes.")
        }
        val name = NearbySecurityPolicy.decodeAndSanitizeFileName(request.headers["x-file-name"])
            ?: return writeJson(output, 400, JSONObject().put("error", "Nome de arquivo inválido."))
        val reservation = store.reserveUpload(name, length, session.device)
            ?: return writeJson(output, 413, JSONObject().put("error", "Cota privada cheia ou limite de itens atingido."))
        try {
            FileOutputStream(reservation.temporaryFile).use { destination -> copyExactly(request.input, destination, length) }
            val received = store.commitUpload(reservation)
                ?: return writeJson(output, 507, JSONObject().put("error", "Não foi possível gravar no armazenamento privado."))
            writeJson(output, 201, JSONObject().put("id", received.id).put("name", received.name).put("bytes", received.bytes))
            onTransferChanged()
        } catch (error: IOException) {
            store.cancelUpload(reservation)
            throw error
        } catch (error: RuntimeException) {
            store.cancelUpload(reservation)
            throw error
        }
    }

    private fun receiveText(request: Request, output: OutputStream, length: Long, session: Session) {
        if (length !in 1..NearbySecurityPolicy.MAX_TEXT_BYTES.toLong()) {
            return writeJson(output, 413, JSONObject().put("error", "Texto vazio ou acima do limite de 16 KiB."))
        }
        if (!request.headers["content-type"].orEmpty().startsWith("text/plain", true)) {
            return writeSimple(output, 415, "Unsupported Media Type", "Envie texto simples.")
        }
        val bytes = readBody(request.input, length, NearbySecurityPolicy.MAX_TEXT_BYTES)
            ?: return writeSimple(output, 400, "Bad Request", "Texto incompleto.")
        val text = String(bytes, StandardCharsets.UTF_8)
        if (text.isBlank() || text.contains('\u0000')) return writeSimple(output, 400, "Bad Request", "Texto inválido.")
        store.recordText(text, session.device, textEpoch)
        writeJson(output, 201, JSONObject().put("accepted", true))
        onTransferChanged()
    }

    private fun sendPage(output: OutputStream) = writeStream(
        output, 200, "OK", "text/html; charset=utf-8", webPage.size.toLong(),
        mapOf("Content-Security-Policy" to CSP),
    ) { it.write(webPage) }

    private fun notifySessions() = onSessionsChanged(currentSessions())

    private fun pruneExpiredLocked(): Boolean {
        val now = clock()
        val expiredIds = sessions.values.filter { it.expiresAt <= now }.map { it.id }
        expiredIds.forEach(sessions::remove)
        tickets.entries.removeAll { it.value.expiresAt <= now || sessions[it.value.sessionId] == null }
        expiredIds.forEach { sessionId ->
            activeSessionBySocket.entries.filter { it.value == sessionId }.forEach { runCatching { it.key.close() } }
        }
        return expiredIds.isNotEmpty()
    }

    private fun expireSessionsAndNotify() {
        val expired = synchronized(sessionLock) { pruneExpiredLocked() }
        if (expired) notifySessions()
    }

    private fun parseRequest(input: InputStream): Request? {
        val start = readLine(input, MAX_LINE_BYTES) ?: return null
        val pieces = start.split(' ')
        if (pieces.size != 3 || pieces[0].length > 8 || pieces[1].length > MAX_TARGET_BYTES || pieces[2] != "HTTP/1.1") return null
        val uri = runCatching { URI(pieces[1]) }.getOrNull() ?: return null
        if (uri.isAbsolute || uri.rawAuthority != null || uri.rawPath.isNullOrEmpty() || uri.rawPath[0] != '/') return null
        val headers = linkedMapOf<String, String>()
        var aggregate = start.length
        repeat(MAX_HEADER_COUNT) {
            val line = readLine(input, MAX_LINE_BYTES) ?: return null
            aggregate += line.length
            if (aggregate > MAX_HEADER_BYTES) return null
            if (line.isEmpty()) return Request(pieces[0], pieces[1], uri.rawPath, headers, input)
            val colon = line.indexOf(':')
            if (colon <= 0) return null
            val name = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            if (!name.matches(Regex("[a-z0-9-]{1,64}")) || value.length > 2_048 || headers.containsKey(name)) return null
            headers[name] = value
        }
        return null
    }

    private fun readLine(input: InputStream, maxBytes: Int): String? {
        val bytes = ByteArrayOutputStream()
        var previous = -1
        while (bytes.size() <= maxBytes) {
            val next = input.read()
            if (next < 0) return null
            if (previous == '\r'.code && next == '\n'.code) {
                val line = bytes.toByteArray()
                if (line.isNotEmpty()) return String(line, 0, line.size - 1, StandardCharsets.US_ASCII)
                return ""
            }
            bytes.write(next)
            previous = next
        }
        return null
    }

    private fun readBody(input: InputStream, length: Long, maxBytes: Int): ByteArray? {
        if (length < 0 || length > maxBytes) return null
        val result = ByteArray(length.toInt())
        var position = 0
        while (position < result.size) {
            val count = input.read(result, position, result.size - position)
            if (count < 0) return null
            position += count
        }
        return result
    }

    private fun copyExactly(input: InputStream, output: OutputStream, expected: Long) {
        val buffer = ByteArray(BUFFER_SIZE)
        var left = expected
        while (left > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
            if (read < 0) throw IOException("Conexão encerrada durante a transferência.")
            output.write(buffer, 0, read)
            left -= read
        }
        output.flush()
    }

    private fun writeJson(output: OutputStream, status: Int, value: JSONObject) =
        writeBytes(output, status, when (status) {
            200 -> "OK"; 201 -> "Created"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden";
            413 -> "Payload Too Large"; 415 -> "Unsupported Media Type"; 429 -> "Too Many Requests";
            507 -> "Insufficient Storage"; else -> "Error"
        }, "application/json; charset=utf-8", value.toString().toByteArray(StandardCharsets.UTF_8))

    private fun writeSimple(
        output: OutputStream,
        status: Int,
        reason: String,
        message: String,
        additional: Map<String, String> = emptyMap(),
    ) = writeBytes(output, status, reason, "text/plain; charset=utf-8", message.toByteArray(StandardCharsets.UTF_8), additional)

    private fun writeBytes(
        output: OutputStream,
        status: Int,
        reason: String,
        type: String,
        bytes: ByteArray,
        additional: Map<String, String> = emptyMap(),
    ) = writeStream(output, status, reason, type, bytes.size.toLong(), additional) { it.write(bytes) }

    private fun writeStream(
        output: OutputStream,
        status: Int,
        reason: String,
        type: String,
        length: Long,
        additional: Map<String, String> = emptyMap(),
        writer: (OutputStream) -> Unit,
    ) {
        val headers = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(type).append("\r\n")
            append("Content-Length: ").append(length).append("\r\n")
            append("Connection: close\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n")
            append("Referrer-Policy: no-referrer\r\n")
            additional.forEach { (key, value) -> append(key).append(": ").append(value).append("\r\n") }
            append("\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)
        output.write(headers)
        writer(output)
        output.flush()
    }

    private fun encodeHeaderName(name: String): String =
        URLEncoder.encode(name, StandardCharsets.UTF_8.name()).replace("+", "%20").replace("%7E", "~")

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        runCatching { server.close() }
        // Admissions and removals share the snapshot's lock. Do not close a socket
        // under the lock: cleanup can be triggered while its request is unwinding.
        val sockets = synchronized(socketLock) {
            activeSockets.toList().also { activeSockets.clear() }
        }
        sockets.forEach { runCatching { it.close() } }
        synchronized(sessionLock) { sessions.clear(); tickets.clear() }
        activeSessionBySocket.clear()
        onSessionsChanged(emptyList())
    }

    companion object {
        private const val BUFFER_SIZE = 32 * 1024
        private const val MAX_CONNECTIONS = 3
        private const val MAX_HEADER_COUNT = 48
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_LINE_BYTES = 4 * 1024
        private const val MAX_TARGET_BYTES = 2_048
        private const val MAX_PAIR_ATTEMPTS = 5
        private const val PAIR_BLOCK_MS = 30_000L
        private const val MAX_SESSIONS = 6
        private const val SOCKET_TIMEOUT_MS = 20_000
        private const val SESSION_REAPER_INTERVAL_MS = 15_000L
        private const val DOWNLOAD_TICKET_LIFETIME_MS = 45_000L
        private const val QUEUE_STATUS_INTERVAL_MS = 5_000L
        private const val CSP = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; img-src 'self' data: blob:; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'"
    }
}
