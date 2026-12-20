package com.reivex.browser.downloads

import com.reivex.browser.proxy.DownloadProxyFailure
import com.reivex.browser.proxy.DownloadTransferProxy
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.UnknownHostException

internal class RestrictedDownloadRedirect : IOException("O servidor WebDAV pediu redirecionamento. Nenhum dado da sessão foi encaminhado.")

internal class DownloadDnsLookupFailure(val afterRedirect: Boolean, cause: UnknownHostException) :
    UnknownHostException("Não foi possível localizar o destino da conexão.") {
    init { initCause(cause) }
}

/** HTTP policy separated from Android so range/redirect behavior is independently reviewable. */
object DownloadHttp {
    fun validateUrl(value: String): URI {
        val uri=URI(value.trim())
        require(uri.scheme?.lowercase() in setOf("http","https") && !uri.host.isNullOrBlank() && uri.userInfo==null) { "Use um link HTTP/HTTPS válido; informe credenciais nos campos próprios" }
        require(value.none { it=='\r' || it=='\n' })
        return uri
    }
    /**
     * Encryption keys are credentials for the media payload, not ordinary CDN
     * chunks. A secure playlist must never fetch its AES-128 key over cleartext,
     * including after a redirect.
     */
    internal fun validateSensitiveResourceUrl(origin: String, resource: String) {
        val source = validateUrl(origin)
        val target = validateUrl(resource)
        require(!source.scheme.equals("https", true) || target.scheme.equals("https", true)) {
            "A chave de mídia de uma playlist HTTPS precisa ser obtida por HTTPS."
        }
    }

    fun sameOrigin(a: URL,b: URL): Boolean = a.protocol.equals(b.protocol,true) && a.host.equals(b.host,true) &&
        (if(a.port<0) a.defaultPort else a.port)==(if(b.port<0)b.defaultPort else b.port)
    internal fun connect(url: String, headers: Map<String,String>, offset: Long, validator: String?, end: Long? = null, credentialOrigin: String = url,
        method: String = "GET", connectTimeoutMs: Int = 20_000, readTimeoutMs: Int = 25_000,
        probeRange: String? = null, conditionalEtag: String? = null,
        preferInitialRange: Boolean = false, closeAfterResponse: Boolean = false,
        retryHtmlWithSelfReferer: Boolean = false,
        allowMediaHttpDowngrade: Boolean = false,
        redirectCookieProvider: ((String)->String?)? = null, useOkHttp: Boolean = false,
        browserProfileBound: Boolean = false,
        onRedirectHost: ((String) -> Unit)? = null,
        transferProxy: DownloadTransferProxy? = null): HttpURLConnection =
        connectInternal(url, headers, offset, validator, end, credentialOrigin, method,
            connectTimeoutMs, readTimeoutMs, probeRange, conditionalEtag, preferInitialRange,
            closeAfterResponse, retryHtmlWithSelfReferer, allowMediaHttpDowngrade, redirectCookieProvider,
            useOkHttp, browserProfileBound, onRedirectHost, true, transferProxy, null, { null }) { connection, _ -> connection }

    internal suspend fun connectTransfer(
        url: String, headers: Map<String, String>, offset: Long, validator: String?, end: Long? = null,
        preferInitialRange: Boolean = false, closeAfterResponse: Boolean = false,
        retryHtmlWithSelfReferer: Boolean = false, allowMediaHttpDowngrade: Boolean = false,
        redirectCookieProvider: DownloadCookieProvider? = null, useOkHttp: Boolean = false,
        browserProfileBound: Boolean = false, onRedirectHost: ((String) -> Unit)? = null,
        hostConnections: DownloadHostAdmission? = null, credentialOrigin: String = url,
        followRedirects: Boolean = true, stillActive: () -> Boolean,
        transferProxy: DownloadTransferProxy? = null, originUserAgent: String? = null,
    ): DownloadHttpResponse =
        connectInternal(url, headers, offset, validator, end, credentialOrigin, "GET", 20_000, 25_000, null, null,
            preferInitialRange, closeAfterResponse, retryHtmlWithSelfReferer, allowMediaHttpDowngrade,
            redirectCookieProvider, useOkHttp, browserProfileBound, onRedirectHost, followRedirects, transferProxy, originUserAgent,
            { host -> hostConnections?.acquire(host, stillActive) }, ::DownloadHttpResponse)

    private inline fun <T> connectInternal(
        url: String, headers: Map<String, String>, offset: Long, validator: String?, end: Long?,
        credentialOrigin: String, method: String, connectTimeoutMs: Int, readTimeoutMs: Int,
        probeRange: String?, conditionalEtag: String?, preferInitialRange: Boolean, closeAfterResponse: Boolean,
        retryHtmlWithSelfReferer: Boolean, allowMediaHttpDowngrade: Boolean,
        noinline redirectCookieProvider: ((String) -> String?)?, useOkHttp: Boolean, browserProfileBound: Boolean,
        noinline onRedirectHost: ((String) -> Unit)?, followRedirects: Boolean, transferProxy: DownloadTransferProxy?, originUserAgent: String?,
        acquire: (String) -> AutoCloseable?,
        retain: (HttpURLConnection, AutoCloseable?) -> T,
    ): T {
        require(method in setOf("GET","HEAD"))
        if(browserProfileBound && redirectCookieProvider==null)
            throw DownloadSessionUnavailableException()
        val origin=URL(validateUrl(credentialOrigin).toASCIIString())
        var target=URL(validateUrl(url).toASCIIString())
        // SSRF policy (DownloadNetworkPolicy): the origin the user chose may
        // be on the LAN, but a resource named by a remote document (segment,
        // key, mirror, derived probe: target host != origin host) and any
        // cross-host redirect must stay on public addresses. Same-host hops
        // keep working, so a NAS playlist/redirect on the NAS itself is fine.
        val derivedCrossHost = !target.host.equals(origin.host, true)
        var previousHopHost: String? = null
        // Hosts already validated in this transfer keep their pinned
        // addresses on retries and same-host redirects.
        val validatedHosts = mutableMapOf<String, List<java.net.InetAddress>>()
        // A full-file initial range is common in download managers, but some
        // servers reject it. On a 400/405/416/501 or unusable 206, retry once
        // with plain GET. Transport failures go to the queue; 401/403 never fall back.
        var initialRange=preferInitialRange && method=="GET" && offset==0L &&
            end==null && probeRange==null
        var redirects=0
        var selfReferer=false
        val alreadyHasReferer=headers.keys.any {it.equals("Referer",true)}
        repeat(12) {
            val permit = acquire(target.host)
            var opened: HttpURLConnection? = null
            var returned = false
            try {
                val crossHostHop = previousHopHost?.let { !target.host.equals(it, true) } ?: derivedCrossHost
                // Pin enforced hops to the validated addresses via OkHttp's
                // Dns so DNS cannot rebind between check and connect. With a
                // transfer proxy the proxy resolves names, so only literal
                // local destinations can (and must) be refused here.
                val pinnedAddresses = when {
                    validatedHosts.containsKey(target.host.lowercase(java.util.Locale.ROOT)) ->
                        validatedHosts[target.host.lowercase(java.util.Locale.ROOT)]
                    !crossHostHop -> null
                    transferProxy != null -> {
                        if (DownloadNetworkPolicy.isNonPublicLiteral(target.host))
                            throw IOException("Destino de rede local bloqueado para recurso indicado por documento remoto.")
                        null
                    }
                    else -> try {
                        DownloadNetworkPolicy.resolvePublicAddresses(target.host)
                    } catch (error: UnknownHostException) {
                        // Cross-host pre-resolution (redirect/derived HLS
                        // resource) must carry the same DNS stage as a
                        // connect-time lookup, not surface as UNDETERMINED.
                        throw DownloadDnsLookupFailure(redirects > 0 || derivedCrossHost, error)
                    }.also {
                        validatedHosts[target.host.lowercase(java.util.Locale.ROOT)] = it
                    }
                }
                previousHopHost = target.host
                val connection = (if(useOkHttp || transferProxy != null || pinnedAddresses != null)
                    DownloadOkHttpConnection(target, transferProxy, pinnedAddresses)
                else target.openConnection() as HttpURLConnection)
                    .also { opened = it }
                connection.instanceFollowRedirects=false
                connection.connectTimeout=connectTimeoutMs.coerceIn(1000,30_000)
                connection.readTimeout=readTimeoutMs.coerceIn(1000,30_000)
                connection.requestMethod=method
                connection.setRequestProperty("Accept-Encoding","identity")
                connection.setRequestProperty("User-Agent","ReiVex/Downloads")
                if(closeAfterResponse)connection.setRequestProperty("Connection","close")
                applySessionHeaders(origin,target,headers,redirectCookieProvider,connection::setRequestProperty,
                    browserProfileBound=browserProfileBound)
                if (sameOrigin(origin, target)) originUserAgent?.takeIf {
                    it.isNotBlank() && it.length <= 1024 && it.none { char -> char.isISOControl() }
                }?.let { connection.setRequestProperty("User-Agent", it) }
                // Navi's metadata discovery retries some HTML landing responses
                // with the original source as Referer. Only the original same
                // origin receives the full referer; never resend a signed query to
                // a cross-origin redirect.
                if(selfReferer && sameOrigin(origin,target))
                    connection.setRequestProperty("Referer",origin.toString())
                if(initialRange) {
                    connection.setRequestProperty("Range","bytes=0-")
                } else if(method=="GET" && !probeRange.isNullOrBlank()) {
                    require(probeRange.length<=64 && probeRange.startsWith("bytes=") &&
                        probeRange.drop(6).all { it.isDigit() || it==',' || it=='-' })
                    connection.setRequestProperty("Range",probeRange)
                } else if(end!=null || (offset>0 && !validator.isNullOrBlank())) {
                    connection.setRequestProperty("Range","bytes="+offset+"-"+(end?.toString() ?: ""))
                    if(!validator.isNullOrBlank()) connection.setRequestProperty("If-Range",validator)
                }
                // Validators are used only for metadata checks, not for cross-origin
                // authentication or to change a download's byte representation.
                if(!conditionalEtag.isNullOrBlank() && conditionalEtag.length<=256 &&
                    conditionalEtag.none { it=='\r' || it=='\n' } && sameOrigin(origin,target))
                    connection.setRequestProperty("If-None-Match",conditionalEtag)
                val code = try {
                    connection.responseCode
                } catch (error: UnknownHostException) {
                    if (transferProxy != null) throw DownloadProxyFailure(
                        false, "O endereço do proxy não foi localizado (DNS). Confira a conexão e o proxy configurado.",
                    )
                    throw DownloadDnsLookupFailure(redirects > 0, error)
                }
                if (transferProxy != null && code == 407) throw DownloadProxyFailure(
                    true, "O proxy pediu autenticação. Confira as credenciais nas configurações.",
                )
                if(code in setOf(301,302,303,307,308)) {
                    if (!followRedirects) throw RestrictedDownloadRedirect()
                    val location=connection.getHeaderField("Location")
                    if(location.isNullOrBlank())throw IOException("Redirecionamento sem destino")
                    if(++redirects>8)throw IOException("Redirecionamentos demais")
                    val next=URL(target,location);validateUrl(next.toString())
                    if(!canFollowRedirect(target,next,allowMediaHttpDowngrade))
                        throw IOException("Redirecionamento HTTPS para HTTP não permitido")
                    onRedirectHost?.invoke(next.host)
                    // All first-party cookies, Authorization and nonstandard
                    // headers are automatically withheld when scheme/host changes.
                    // Do not send the original HTTPS Referer to an HTTP target.
                    target=next
                    return@repeat
                }
                if(retryHtmlWithSelfReferer && !selfReferer && !alreadyHasReferer &&
                    code==200 && method=="GET" && sameOrigin(origin,target) &&
                    connection.contentType.orEmpty().substringBefore(';')
                        .trim().equals("text/html",true)) {
                    selfReferer=true
                    initialRange=false
                    return@repeat
                }
                if(initialRange && shouldRetryWithoutInitialRange(code,
                    connection.getHeaderField("Content-Range"))) {
                    initialRange=false
                    return@repeat
                }
                val result = retain(connection, permit)
                returned = true
                return result
            } finally {
                if (!returned) {
                    try { opened?.disconnect() } finally { permit?.close() }
                }
            }
        }
        throw IOException("Limite de tentativas HTTP excedido")
    }
    internal fun applySessionHeaders(origin: URL, target: URL, headers: Map<String,String>,
        redirectCookieProvider: ((String)->String?)?, put: (String,String)->Unit,
        browserProfileBound: Boolean = false) {
        if(browserProfileBound && redirectCookieProvider==null)
            throw DownloadSessionUnavailableException()
        // Preserve legitimate source-session request headers on the exact
        // origin only. Never override transport-managed HTTP fields or
        // forward authorization/cookies/custom headers after a redirect.
        if(sameOrigin(origin,target))headers.forEach { (key,value) ->
            val k=key.lowercase(java.util.Locale.ROOT)
            val safeName=key.length in 1..64 && key.all {
                it.isLetterOrDigit() || it=='-'
            }
            // A profile provider applies CookieManager URL/path/Secure scoping
            // independently for every request, including same-origin redirects.
            if(safeName && !(k=="cookie" && browserProfileBound) &&
                value.length<=16384 && value.none {
                it=='\r'||it=='\n'
            } && k !in setOf("host","content-length","transfer-encoding",
                "accept-encoding","range","if-range","connection","upgrade",
                "proxy-authorization","proxy-connection","te","trailer"))
                put(key,value)
        }
        // Browser-bound items read cookies for every exact target URL from
        // their stored profile. Legacy jobs preserve an explicit same-origin
        // Cookie and consult the default store only for cross-origin redirects.
        if(browserProfileBound || !sameOrigin(origin,target))
            redirectCookieProvider?.invoke(target.toString())
                ?.takeIf {it.isNotBlank() && it.length<=16384 &&
                    it.none{c->c=='\r'||c=='\n'}}
                ?.let{put("Cookie",it)}
        if(!sameOrigin(origin,target)) {
            headers.entries.firstOrNull {it.key.equals("user-agent",true)}
                ?.value?.takeIf {it.length<=1024 && it.none {c->c=='\r'||c=='\n'}}
                ?.let {put("User-Agent",it)}
            headers.entries.firstOrNull {it.key.equals("referer",true)}
                ?.value?.let { value ->
                    runCatching {
                        val page=URL(value)
                        if(page.protocol in setOf("http","https") &&
                            !(page.protocol=="https" && target.protocol!="https"))
                            put("Referer",
                                URL(page.protocol,page.host,page.port,"/").toString())
                    }
                }
        }
    }

    /**
     * Some public media CDNs redirect an HTTPS gateway to an HTTP file.
     * Mirror download managers only for explicitly requested media; never
     * downgrade by default for arbitrary API requests. Credential forwarding
     * remains origin scoped, independent of this opt-in.
     */
    fun canFollowRedirect(from:URL,to:URL,allowMediaHttpDowngrade:Boolean):Boolean =
        to.protocol in setOf("http","https") &&
            (from.protocol!="https" || to.protocol=="https" ||
                allowMediaHttpDowngrade)

    /**
     * HTTPS-to-HTTP downgrade is only considered for known media transfers.
     * Generic downloads must not inherit the media CDN compatibility exception
     * merely because they are not WebDAV or Metalink jobs.
     */
    internal fun isLikelyMediaResource(
        url: String, filename: String, mime: String, managedMedia: Boolean,
    ): Boolean {
        if (managedMedia) return true
        val mediaMime = mime.substringBefore(';').trim().lowercase()
        if (mediaMime.startsWith("video/") || mediaMime.startsWith("audio/") ||
            mediaMime in setOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "application/dash+xml")
        ) return true
        val mediaExtensions = setOf(
            "mp4", "m4v", "mkv", "webm", "ts", "m2ts", "avi", "mov", "flv", "3gp",
            "m3u8", "mpd", "mp3", "m4a", "aac", "ogg", "opus", "wav", "flac",
        )
        val urlExtension = runCatching {
            URI(url).path.orEmpty().substringAfterLast('/', "").substringAfterLast('.', "").lowercase()
        }.getOrDefault("")
        val nameExtension = filename.substringAfterLast('.', "").lowercase()
        return urlExtension in mediaExtensions || nameExtension in mediaExtensions
    }

    /** Never retry authentication denials with a different request shape. */
    fun shouldRetryWithoutInitialRange(code:Int,contentRange:String?):Boolean =
        code in setOf(400,405,416,501) ||
            (code==206 && range(contentRange)?.start!=0L)

    data class Range(val start: Long,val end: Long,val total: Long)
    fun range(header: String?): Range? {
        val m=Regex("bytes (\\d+)-(\\d+)/(\\d+)",RegexOption.IGNORE_CASE).matchEntire(header?.trim().orEmpty()) ?: return null
        val start=m.groupValues[1].toLongOrNull() ?: return null
        val end=m.groupValues[2].toLongOrNull() ?: return null
        val total=m.groupValues[3].toLongOrNull() ?: return null
        return if(start>=0 && end>=start && total>end) Range(start,end,total) else null
    }
}
