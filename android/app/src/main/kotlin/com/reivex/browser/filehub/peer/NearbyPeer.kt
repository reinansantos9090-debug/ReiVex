package com.reivex.browser.filehub.peer

import com.reivex.browser.nearby.NearbySecurityPolicy
import com.reivex.browser.nearby.NearbyQueueStatus
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Proxy
import java.net.URI
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import okhttp3.ConnectionSpec
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONObject

internal data class NearbyPeerAddress(
    val url: HttpUrl,
    val fingerprint: String,
    val code: String?,
) {
    val origin: String get() = "https://${url.host}:${url.port}"
    companion object {
        private val fingerprintFormat = Regex("[0-9a-f]{64}")
        private val codeFormat = Regex("[A-Za-z0-9_-]{6,128}")

        fun parse(value: String, verification: String): NearbyPeerAddress? {
            if (value.length !in 1..512 || verification.length > 128) return null
            val uri = runCatching { URI(value.trim()) }.getOrNull() ?: return null
            if (uri.scheme != "https" || uri.rawUserInfo != null || uri.rawQuery != null ||
                uri.rawPath !in setOf("", "/") || uri.port !in 1..65535) return null
            val host = uri.host ?: return null
            val parts = host.split('.')
            if (parts.size != 4 || parts.any {
                it.isEmpty() || it.length > 3 || !it.all { c -> c in '0'..'9' } ||
                    (it.length > 1 && it.startsWith('0'))
                }) return null
            val n = parts.map { it.toInt() }
            if (n.any { it !in 0..255 }) return null
            if (!(n[0] == 10 || n[0] == 172 && n[1] in 16..31 || n[0] == 192 && n[1] == 168 ||
                    n[0] == 169 && n[1] == 254)) return null
            val fields = mutableMapOf<String, String>()
            if (uri.rawFragment != null) for (field in uri.rawFragment.split('&')) {
                val name = field.substringBefore('=')
                val fieldValue = field.substringAfter('=', "")
                if (name !in setOf("fp", "pair") || fields.put(name, fieldValue) != null) return null
            }
            val embedded = fields["fp"]?.lowercase(Locale.ROOT)
            val explicit = verification.filterNot { it == ':' || it == ' ' }.lowercase(Locale.ROOT)
            val pin = explicit.takeIf(String::isNotEmpty) ?: embedded ?: return null
            if (!fingerprintFormat.matches(pin) || (embedded != null && embedded != pin)) return null
            val code = fields["pair"]
            if (code != null && !codeFormat.matches(code)) return null
            return NearbyPeerAddress(HttpUrl.Builder().scheme("https").host(host).port(uri.port).build(), pin, code)
        }
    }
}

/** Authenticates the exact certificate compared with the host screen before sending any HTTP bytes. */
internal class NearbyPinnedTrust(private val pin: ByteArray) : X509TrustManager {
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("Client certificate is not accepted by this client")
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val cert = chain?.firstOrNull() ?: throw CertificateException("Missing peer certificate")
        val actual = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        if (!MessageDigest.isEqual(pin, actual)) throw CertificateException("Peer certificate differs from pin")
        cert.checkValidity()
    }
}

internal class NearbyPeerSessionEnded : IOException("Local pairing expired")
internal class NearbyPeerQueueStatusNotAllowed : IOException("Queue status was not authorized")
internal class NearbyPeerQueueStatusThrottled : IOException("Queue status refresh was throttled")

internal data class NearbyPeerOffer(
    val id: String, val name: String, val kind: String, val bytes: Long?, val text: String?,
)

internal fun nearbyPinnedHttpClient(address: NearbyPeerAddress): OkHttpClient {
    val anchor = NearbyPinnedTrust(address.fingerprint.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
    val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(anchor), null) }
    return OkHttpClient.Builder()
        .sslSocketFactory(tls.socketFactory, anchor)
        // OkHttp's normal hostname verifier remains enabled: IP SAN must match.
        .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .proxy(Proxy.NO_PROXY).build()
}

internal class NearbyPeer(private val address: NearbyPeerAddress) {
    private val http = nearbyPinnedHttpClient(address)
    @Volatile private var session: String? = null

    fun pair(code: String, label: String) {
        if (!Regex("[A-Za-z0-9_-]{6,128}").matches(code)) throw IOException("Invalid pairing code")
        val body = JSONObject().put("code", code).put("deviceName", NearbySecurityPolicy.sanitizeDeviceName(label)).toString()
        val result = json("/api/pair", body.toRequestBody(JSON), auth = false)
        session = result.optString("token").takeIf { Regex("[A-Za-z0-9_-]{32,128}").matches(it) }
            ?: throw IOException("Missing session")
    }

    fun list(): List<NearbyPeerOffer> {
        val all = json("/api/offers").optJSONArray("items") ?: throw IOException("Invalid offer list")
        if (all.length() > NearbySecurityPolicy.MAX_ITEMS) throw IOException("Too many offers")
        return buildList {
            repeat(all.length()) { position ->
                val item = all.optJSONObject(position) ?: return@repeat
                val id = item.optString("id")
                val kind = item.optString("kind")
                if (!ITEM.matches(id) || kind !in setOf("file", "text", "link")) return@repeat
                val name = NearbySecurityPolicy.sanitizeFileName(item.optString("name")) ?: "Item"
                val bytes = item.optLong("bytes", -1).takeIf { it in 0..NearbySecurityPolicy.MAX_FILE_BYTES }
                val content = item.optString("text").takeIf {
                    kind != "file" && it.length <= NearbySecurityPolicy.MAX_TEXT_BYTES &&
                        it.toByteArray(Charsets.UTF_8).size <= NearbySecurityPolicy.MAX_TEXT_BYTES
                }
                if (kind != "file" || bytes != null) add(NearbyPeerOffer(id, name, kind, bytes, content))
            }
        }
    }

    fun queueStatus(): NearbyQueueStatus {
        val result = json("/api/v1/queue-status")
        return NearbyQueueStatus.fromJson(result) ?: throw IOException("Invalid queue status")
    }

    fun sendText(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (text.isBlank() || bytes.size > NearbySecurityPolicy.MAX_TEXT_BYTES) throw IOException("Invalid text")
        request("/api/text", bytes.toRequestBody(TEXT)).close()
    }

    fun upload(name: String, length: Long, open: () -> InputStream?) {
        val safe = NearbySecurityPolicy.sanitizeFileName(name) ?: throw IOException("Invalid file name")
        if (length !in 0..NearbySecurityPolicy.MAX_FILE_BYTES) throw IOException("Invalid file length")
        val label = java.net.URLEncoder.encode(safe, "UTF-8").replace("+", "%20")
        val body = object : RequestBody() {
            override fun contentType() = BINARY
            override fun contentLength() = length
            override fun writeTo(sink: BufferedSink) {
                (open() ?: throw IOException("Cannot open file")).use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var remaining = length
                    while (remaining > 0) {
                        val n = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                        if (n <= 0) throw IOException("Source changed during upload")
                        sink.write(buffer, 0, n)
                        remaining -= n
                    }
                }
            }
        }
        request("/api/upload", body, fileName = label).close()
    }

    fun fetch(offer: NearbyPeerOffer, output: OutputStream) {
        if (!ITEM.matches(offer.id) || offer.kind != "file" || offer.bytes == null) throw IOException("Invalid offer")
        val ticket = json("/api/offers/${offer.id}/ticket", EMPTY).optString("url")
        if (!TICKET.matches(ticket)) throw IOException("Invalid download ticket")
        request(ticket, auth = false).use { response ->
            val body = response.body ?: throw IOException("Missing body")
            val length = body.contentLength()
            if (length != offer.bytes || length !in 0..NearbySecurityPolicy.MAX_FILE_BYTES) throw IOException("Size changed")
            body.byteStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                var remaining = length
                while (remaining > 0) {
                    val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (n <= 0) throw IOException("Incomplete file")
                    output.write(buffer, 0, n)
                    remaining -= n
                }
            }
        }
    }

    fun stop() {
        session = null
        http.dispatcher.cancelAll()
        http.connectionPool.evictAll()
    }

    fun disconnect() {
        try { if (session != null) request("/api/disconnect", EMPTY).close() } finally { stop() }
    }

    private fun json(path: String, body: RequestBody? = null, auth: Boolean = true): JSONObject =
        request(path, body, auth).use { response ->
            val input = response.body?.byteStream() ?: throw IOException("Missing JSON")
            val data = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0 || data.size() > MAX_JSON - n) throw IOException("JSON too large")
                data.write(buffer, 0, n)
            }
            JSONObject(data.toString("UTF-8"))
        }

    private fun request(path: String, body: RequestBody? = null, auth: Boolean = true, fileName: String? = null): Response {
        if (!path.startsWith('/') || path.startsWith("//")) throw IOException("Invalid route")
        val url = address.url.resolve(path) ?: throw IOException("Invalid route")
        if (!url.isHttps || url.host != address.url.host || url.port != address.url.port) throw IOException("Invalid host")
        val command = Request.Builder().url(url).header("Origin", address.origin).apply {
            if (body != null) post(body) else get()
            if (auth) header("Authorization", "Bearer " + (session ?: throw IOException("Not paired")))
            if (fileName != null) header("X-File-Name", fileName)
        }.build()
        val response = http.newCall(command).execute()
        if (!response.isSuccessful) {
            val status = response.code
            response.close()
            if (status == 401 && auth) {
                session = null
                throw NearbyPeerSessionEnded()
            }
            if (status == 403 && path == "/api/v1/queue-status") throw NearbyPeerQueueStatusNotAllowed()
            if (status == 429 && path == "/api/v1/queue-status") throw NearbyPeerQueueStatusThrottled()
            throw IOException("HTTP $status")
        }
        return response
    }

    private companion object {
        val JSON = "application/json".toMediaType()
        val TEXT = "text/plain; charset=utf-8".toMediaType()
        val BINARY = "application/octet-stream".toMediaType()
        val EMPTY = ByteArray(0).toRequestBody()
        val ITEM = Regex("[a-f0-9]{32}")
        val TICKET = Regex("/transfer/[A-Za-z0-9_-]{32,64}")
        const val MAX_JSON = 6 * 1024 * 1024
    }
}
