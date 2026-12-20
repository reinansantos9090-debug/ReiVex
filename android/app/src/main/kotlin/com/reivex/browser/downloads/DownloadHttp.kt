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
        transferProxy: DownloadTransferProxy? = null,
        cookieJar: DownloadCookieJar? = null,
        dnsPinCache: DownloadDnsPinCache? = null): HttpURLConnection =
        connectInternal(url, headers, offset, validator, end, credentialOrigin, method,
            connectTimeoutMs, readTimeoutMs, probeRange, conditionalEtag, preferInitialRange,
            closeAfterResponse, retryHtmlWithSelfReferer, allowMediaHttpDowngrade, redirectCookieProvider,
            useOkHttp, browserProfileBound, onRedirectHost, true, transferProxy, null,
            cookieJar, dnsPinCache, { null }) { connection, _ -> connection }

    internal suspend fun connectTransfer(
        url: String, headers: Map<String, String>, offset: Long, validator: String?, end: Long? = null,
        preferInitialRange: Boolean = false, closeAfterResponse: Boolean = false,
        retryHtmlWithSelfReferer: Boolean = false, allowMediaHttpDowngrade: Boolean = false,
        redirectCookieProvider: DownloadCookieProvider? = null, useOkHttp: Boolean = false,
        browserProfileBound: Boolean = false, onRedirectHost: ((String) -> Unit)? = null,
        hostConnections: DownloadHostAdmission? = null, credentialOrigin: String = url,
        followRedirects: Boolean = true, stillActive: () -> Boolean,
        transferProxy: DownloadTransferProxy? = null, originUserAgent: String? = null,
        cookieJar: DownloadCookieJar? = null, dnsPinCache: DownloadDnsPinCache? = null,
    ): DownloadHttpResponse =
        connectInternal(url, headers, offset, validator, end, credentialOrigin, "GET", 20_000, 25_000, null, null,
            preferInitialRange, closeAfterResponse, retryHtmlWithSelfReferer, allowMediaHttpDowngrade,
            redirectCookieProvider, useOkHttp, browserProfileBound, onRedirectHost, followRedirects, transferProxy, originUserAgent,
            cookieJar, dnsPinCache,
            { host -> hostConnections?.acquire(host, stillActive) }, ::DownloadHttpResponse)

    private inline fun <T> connectInternal(
        url: String, headers: Map<String, String>, offset: Long, validator: String?, end: Long?,
        credentialOrigin: String, method: String, connectTimeoutMs: Int, readTimeoutMs: Int,
        probeRange: String?, conditionalEtag: String?, preferInitialRange: Boolean, closeAfterResponse: Boolean,
        retryHtmlWithSelfReferer: Boolean, allowMediaHttpDowngrade: Boolean,
        noinline redirectCookieProvider: ((String) -> String?)?, useOkHttp: Boolean, browserProfileBound: Boolean,
        noinline onRedirectHost: ((String) -> Unit)?, followRedirects: Boolean, transferProxy: DownloadTransferProxy?, originUserAgent: String?,
        cookieJar: DownloadCookieJar?, dnsPinCache: DownloadDnsPinCache?,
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
        // Cookies set by responses of this job (playlist/redirect signed
        // cookies). Callers that fetch many resources for one job pass a
        // shared jar; otherwise the jar still covers this redirect chain.
        val jobCookieJar = cookieJar ?: DownloadCookieJar()
        // A full-file initial range is common in download managers, but some
        // servers reject it. On a 400/405/416/501 or unusable 206, retry once
        // with plain GET. Transport failures go to the queue; 401 never falls
        // back, and a 403 shape change is decided by the caller, which knows
        // whether the link may be replayed at all.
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
                    crossHostHop && transferProxy == null ->
                        dnsPinCache?.get(target.host)?.also {
                            validatedHosts[target.host.lowercase(java.util.Locale.ROOT)] = it
                        } ?: try {
                            DownloadNetworkPolicy.resolvePublicAddresses(target.host)
                        } catch (error: UnknownHostException) {
                            // Cross-host pre-resolution (redirect/derived HLS
                            // resource) must carry the same DNS stage as a
                            // connect-time lookup, not surface as UNDETERMINED.
                            throw DownloadDnsLookupFailure(redirects > 0 || derivedCrossHost, error)
                        }.also {
                            validatedHosts[target.host.lowercase(java.util.Locale.ROOT)] = it
                            dnsPinCache?.put(target.host, it)
                        }
                    !crossHostHop -> null
                    transferProxy != null -> {
                        if (DownloadNetworkPolicy.isNonPublicLiteral(target.host))
                            throw IOException("Destino de rede local bloqueado para recurso indicado por documento remoto.")
                        null
                    }
                    else -> null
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
                    browserProfileBound=browserProfileBound, cookieJar=jobCookieJar,
                    // CDN playback headers only on the derived resource the
                    // manifest named; a cross-origin redirect target never
                    // receives Origin/custom headers or the Referer path.
                    allowCrossOriginCdnHeaders = redirects == 0 && derivedCrossHost)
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
                } else if(end!=null || offset>0) {
                    // A resume offset always asks for its range, even when the
                    // server never gave a validator: the caller validates the
                    // 206/Content-Range/total before appending anything, and a
                    // 200 still restarts from the whole body. If-Range carries
                    // only a strong ETag or a date, never a weak ETag.
                    connection.setRequestProperty("Range","bytes="+offset+"-"+(end?.toString() ?: ""))
                    downloadIfRangeValidator(validator)?.let {
                        connection.setRequestProperty("If-Range",it)
                    }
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
                // Signed cookies issued by the playlist/gateway/redirect
                // must reach the segments of the same host/registrable
                // domain; the jar enforces that scope. Captured for every
                // response, including redirects and the final one.
                runCatching {
                    val setCookies = connection.headerFields.entries
                        .filter { it.key?.equals("Set-Cookie", true) == true }
                        .flatMap { it.value.orEmpty() }
                    if (setCookies.isNotEmpty()) jobCookieJar.storeFrom(target, setCookies)
                }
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
        browserProfileBound: Boolean = false, cookieJar: DownloadCookieJar? = null,
        allowCrossOriginCdnHeaders: Boolean = false) {
        if(browserProfileBound && redirectCookieProvider==null)
            throw DownloadSessionUnavailableException()
        // Preserve legitimate source-session request headers on the exact
        // origin only. Never override transport-managed HTTP fields.
        var explicitCookie: String? = null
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
                "proxy-authorization","proxy-connection","te","trailer")) {
                if(k=="cookie") explicitCookie=value else put(key,value)
            }
        }
        // Cookies for this exact target come from three scoped sources,
        // freshest first: the per-job jar (Set-Cookie issued by this
        // transfer, domain/path/Secure scoped by DownloadCookieJar), the
        // browser profile provider (CookieManager scoping for the exact
        // URL), and an explicit same-origin Cookie header. A name present
        // in a fresher source shadows the older ones. No source can put a
        // cookie on a host outside its scope, so nothing leaks cross-site.
        val providerCookie = if(browserProfileBound || !sameOrigin(origin,target))
            redirectCookieProvider?.invoke(target.toString())
                ?.takeIf {it.isNotBlank() && it.length<=16384 &&
                    it.none{c->c=='\r'||c=='\n'}}
        else null
        mergeCookieHeaders(cookieJar?.headerFor(target), providerCookie, explicitCookie)
            ?.let { put("Cookie", it) }
        if(!sameOrigin(origin,target)) {
            headers.entries.firstOrNull {it.key.equals("user-agent",true)}
                ?.value?.takeIf {it.length<=1024 && it.none {c->c=='\r'||c=='\n'}}
                ?.let {put("User-Agent",it)}
            // The page that played the media. Hotlink-protected CDNs check
            // Origin and the Referer path; the query/fragment (which may
            // carry page tokens) never leaves, and an HTTPS page is never
            // revealed to a cleartext target.
            val page = headers.entries.firstOrNull {it.key.equals("referer",true)}
                ?.value?.let { runCatching { URL(it) }.getOrNull() }
                ?.takeIf { it.protocol in setOf("http","https") && it.host.isNotBlank() }
            val pageDowngrade = page?.protocol=="https" && target.protocol!="https"
            if(page!=null && !pageDowngrade) {
                val path = if(allowCrossOriginCdnHeaders) page.path.takeIf {
                    it.isNotBlank() && it.length<=2048 &&
                    it.none {c->c.isISOControl() || c==' '} } ?: "/" else "/"
                put("Referer", originHeaderValue(page) + path)
            }
            // Origin: the captured one when the player sent a well-formed
            // value, otherwise derived from the page. It names only the
            // page origin, which the Referer above already reveals.
            val capturedOrigin = headers.entries.firstOrNull {it.key.equals("origin",true)}
                ?.value?.let { value ->
                    runCatching { URL(value.trim()) }.getOrNull()?.takeIf {
                        it.protocol in setOf("http","https") && it.host.isNotBlank() &&
                            it.userInfo==null && it.query==null && it.ref==null &&
                            (it.path.isNullOrEmpty() || it.path=="/")
                    }?.let { if(it.protocol=="https" && target.protocol!="https") null
                        else originHeaderValue(it) }
                }
            if(allowCrossOriginCdnHeaders)
                (capturedOrigin ?: page?.takeIf { !pageDowngrade }?.let(::originHeaderValue))
                    ?.let { put("Origin", it) }
            // Custom headers the player sent (playback/session markers a
            // CDN may require) reach the cross-origin CDN named by the
            // manifest, with hard limits: Authorization and Cookie never
            // cross origins, transport fields are never forwarded, and
            // credential-looking names (token/secret/api-key/auth/...)
            // only travel inside the same registrable domain as the
            // credential origin or the page.
            val sameSite = DownloadNetworkPolicy.sameRegistrableDomain(origin.host, target.host) ||
                (page!=null && DownloadNetworkPolicy.sameRegistrableDomain(page.host, target.host))
            if(allowCrossOriginCdnHeaders) headers.forEach { (key,value) ->
                val k=key.lowercase(java.util.Locale.ROOT)
                val safeName=key.length in 1..64 && key.all {
                    it.isLetterOrDigit() || it=='-'
                }
                val credentialLike = listOf("token","secret","api-key","apikey",
                    "auth","session","password","credential","signature")
                    .any { it in k }
                if(safeName && value.length<=16384 &&
                    value.none { it=='\r'||it=='\n' } &&
                    k !in setOf("host","content-length","transfer-encoding",
                        "accept-encoding","range","if-range","connection","upgrade",
                        "proxy-authorization","proxy-connection","te","trailer",
                        "cookie","authorization","user-agent","referer","origin") &&
                    !k.startsWith("proxy-") && (!credentialLike || sameSite))
                    put(key,value)
            }
        }
    }

    /** `scheme://host[:port]` with no path, for Origin/Referer building. */
    private fun originHeaderValue(url: URL): String {
        val host = if(url.host.contains(':')) "[${url.host}]" else url.host
        val port = if(url.port>=0 && url.port!=url.defaultPort) ":${url.port}" else ""
        return "${url.protocol}://$host$port"
    }

    /** Merges Cookie header values; earlier sources shadow later names. */
    private fun mergeCookieHeaders(vararg sources: String?): String? {
        val seen = mutableSetOf<String>()
        val pairs = mutableListOf<String>()
        for(source in sources) {
            if(source.isNullOrBlank()) continue
            for(part in source.split(';')) {
                val pair = part.trim()
                val name = pair.substringBefore('=').trim()
                if(name.isEmpty() || !pair.contains('=')) continue
                if(seen.add(name)) pairs += pair
            }
        }
        return pairs.joinToString("; ").takeIf { it.isNotEmpty() && it.length<=16384 }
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

    /**
     * One controlled shape change after a 403, or none.
     *
     * Some CDNs refuse Range (or If-Range) while serving the same file to a
     * plain GET. Retrying once is safe only when the refused request actually
     * carried a range, the link is an ordinary replayable one (never an
     * external one-use handoff or WebDAV), and no mirror policy owns the
     * failure. A resumed prefix is retried as the same range without
     * If-Range, so the saved bytes are never discarded for a whole GET; a
     * fresh download is retried as a plain GET. A plain GET that already
     * got 403 has no different safe shape and stays permanent.
     */
    fun download403Fallback(
        resumeOffset: Long,
        refusedRequestHadRange: Boolean,
        refusedRequestHadIfRange: Boolean,
        externalHandoff: Boolean,
        webDav: Boolean,
        mirrorManaged: Boolean,
    ): Download403Fallback = when {
        externalHandoff || webDav || mirrorManaged -> Download403Fallback.NONE
        resumeOffset > 0L ->
            if (refusedRequestHadRange && refusedRequestHadIfRange) Download403Fallback.RANGE_WITHOUT_IF_RANGE
            else Download403Fallback.NONE
        refusedRequestHadRange -> Download403Fallback.WHOLE_GET
        else -> Download403Fallback.NONE
    }

    enum class Download403Fallback { NONE, WHOLE_GET, RANGE_WITHOUT_IF_RANGE }

    data class Range(val start: Long,val end: Long,val total: Long)
    fun range(header: String?): Range? {
        val m=Regex("bytes (\\d+)-(\\d+)/(\\d+)",RegexOption.IGNORE_CASE).matchEntire(header?.trim().orEmpty()) ?: return null
        val start=m.groupValues[1].toLongOrNull() ?: return null
        val end=m.groupValues[2].toLongOrNull() ?: return null
        val total=m.groupValues[3].toLongOrNull() ?: return null
        return if(start>=0 && end>=start && total>end) Range(start,end,total) else null
    }

    /**
     * Same as [range], but also accepts the RFC 9110 form with an unknown
     * complete length (bytes 1024-2047 with a star total), reported as total -1. Callers
     * must then confirm identity/size from their stored state before
     * appending; [range] stays strict for callers that need a real total.
     */
    fun rangeOrUnknownTotal(header: String?): Range? {
        range(header)?.let { return it }
        val m=Regex("bytes (\\d+)-(\\d+)/\\*",RegexOption.IGNORE_CASE)
            .matchEntire(header?.trim().orEmpty()) ?: return null
        val start=m.groupValues[1].toLongOrNull() ?: return null
        val end=m.groupValues[2].toLongOrNull() ?: return null
        return if(start>=0 && end>=start) Range(start,end,-1L) else null
    }
}
