package com.reivex.browser.downloads

import com.reivex.browser.proxy.DownloadTransferProxy
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.TreeMap
import java.util.concurrent.TimeUnit

/** Routes a single HTTP hop through OkHttp. DownloadHttp still owns redirects and credentials. */
internal class DownloadOkHttpConnection(
    url: URL,
    private val transferProxy: DownloadTransferProxy? = null,
    // Addresses already validated as public by DownloadNetworkPolicy. When
    // present the connection is pinned to them, closing the DNS-rebinding
    // race between the policy check and the socket connect.
    private val pinnedAddresses: List<java.net.InetAddress>? = null,
) : HttpURLConnection(url) {
    private val outgoing = TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
    private var response: Response? = null
    private var call: okhttp3.Call? = null

    override fun setRequestProperty(key: String, value: String) {
        check(!connected)
        outgoing[key] = value
    }
    override fun connect() {
        if (response != null) return
        check(!connected)
        val request = Request.Builder().url(url).method(requestMethod, null)
        outgoing.forEach { (key, value) -> request.header(key, value) }
        val builder = shared.newBuilder().connectTimeout(connectTimeout.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(readTimeout.toLong(), TimeUnit.MILLISECONDS)
        if (pinnedAddresses != null && transferProxy == null) {
            val pinned = pinnedAddresses
            // Every pinned address already passed the public-address
            // policy, so letting OkHttp fall through to the next one on a
            // connect failure (dead anycast node, broken IPv6 route) is
            // safe and matches what HttpURLConnection would do. Without
            // this the shared client's retryOnConnectionFailure(false)
            // made the first pinned IP a single point of failure: the
            // whole attempt died and the queue retry re-resolved to the
            // same order. This only retries connection establishment /
            // stale pooled connections for idempotent GET/HEAD; it does
            // not replay a received response (the 503 Retry-After guard
            // in the shared client still applies).
            builder.retryOnConnectionFailure(true)
            builder.dns(object : okhttp3.Dns {
                override fun lookup(hostname: String) =
                    if (hostname.equals(url.host, true)) pinned
                    else DownloadNetworkPolicy.resolvePublicAddresses(hostname)
            })
        }
        val client = (transferProxy?.configure(builder, url) ?: builder).build()
        val active = client.newCall(request.build())
        call = active
        response = active.execute()
        connected = true
    }
    override fun getResponseCode(): Int { connect(); return checkNotNull(response).code }
    override fun getHeaderField(name: String?): String? {
        connect()
        val received = checkNotNull(response)
        return if (name == null) "${received.protocol} ${received.code} ${received.message}" else received.header(name)
    }
    override fun getHeaderFields(): Map<String, List<String>> { connect(); return checkNotNull(response).headers.toMultimap() }
    override fun getContentType(): String? = getHeaderField("Content-Type")
    override fun getContentLengthLong(): Long = getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
    override fun getContentLength(): Int = contentLengthLong.takeIf { it in 0..Int.MAX_VALUE }?.toInt() ?: -1
    override fun getInputStream(): java.io.InputStream {
        if (responseCode >= 400) throw IOException("HTTP $responseCode")
        return checkNotNull(response?.body).byteStream()
    }
    override fun getErrorStream(): java.io.InputStream? = response?.takeIf { it.code >= 400 }?.body?.byteStream()
    override fun usingProxy(): Boolean = transferProxy != null
    override fun disconnect() {
        try { response?.close() } finally { call?.cancel(); response = null; call = null; connected = false }
    }
    companion object {
        // Do not silently retry a transfer response (OkHttp otherwise replays 503 Retry-After: 0).
        private val shared = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).protocols(listOf(Protocol.HTTP_1_1))
            .addNetworkInterceptor { chain ->
                val r = chain.proceed(chain.request())
                if (r.code == 503 && r.header("Retry-After") == "0")
                    r.newBuilder().header("Retry-After", "00").build()
                else r
            }.build()
    }
}
