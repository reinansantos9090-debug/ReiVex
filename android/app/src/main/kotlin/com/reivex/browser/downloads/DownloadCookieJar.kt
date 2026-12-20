package com.reivex.browser.downloads

import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Ephemeral, per-job cookie jar for cookies a download response itself sets.
 *
 * Gateways/CDNs commonly set a signed cookie on the playlist (or on a
 * redirect) and require it on the segments. The browser profile jar cannot
 * cover that: the cookie is issued during this transfer, possibly for a CDN
 * host the browser never visited. This jar lives only in memory for one job
 * (callers fetching many resources for one job pass one shared instance; a
 * single redirect chain when the caller passes none) and is never persisted
 * or written back into the browser profile.
 *
 * Scoping follows RFC 6265bis, conservatively:
 * - no `Domain` attribute: host-only cookie, sent only to the exact host
 *   that set it;
 * - `Domain` attribute: accepted only when it domain-matches the setter,
 *   is not a public suffix / single label, and stays inside the setter's
 *   registrable domain ([DownloadNetworkPolicy.registrableDomain]); it is
 *   then sent only to hosts inside that domain. A playlist can therefore
 *   never plant a cookie for an unrelated registrable domain, and a cookie
 *   set by one CDN tenant never reaches another;
 * - `Path` scoping, `Secure` (HTTPS only), `Max-Age`/`Expires`, and the
 *   `__Secure-`/`__Host-` prefixes are honored;
 * - caps on count and size keep a hostile playlist from bloating requests.
 */
internal class DownloadCookieJar(
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private data class Cookie(
        val name: String,
        val value: String,
        val domain: String,
        val hostOnly: Boolean,
        val path: String,
        val secure: Boolean,
        val expiresAtMillis: Long,
    )

    private val cookies = mutableListOf<Cookie>()

    /** Stores every `Set-Cookie` value of a response received for [url]. */
    @Synchronized
    fun storeFrom(url: URL, setCookieHeaders: List<String>) {
        for (header in setCookieHeaders) storeOne(url, header)
    }

    /** `Cookie` header value for [url], or null when nothing in scope. */
    @Synchronized
    fun headerFor(url: URL): String? {
        val now = nowMillis()
        cookies.removeAll { it.expiresAtMillis <= now }
        val host = normalizeHost(url.host) ?: return null
        val requestPath = url.path.ifEmpty { "/" }
        val matching = cookies.filter { cookie ->
            (!cookie.secure || url.protocol.equals("https", true)) &&
                if (cookie.hostOnly) host == cookie.domain
                else host == cookie.domain || host.endsWith(".${cookie.domain}")
        }.filter { pathMatches(requestPath, it.path) }
        if (matching.isEmpty()) return null
        // Longer (more specific) paths first, per RFC 6265bis ordering.
        return matching.sortedByDescending { it.path.length }
            .joinToString("; ") { "${it.name}=${it.value}" }
            .takeIf { it.length <= MAX_HEADER_LENGTH }
    }

    private fun storeOne(url: URL, header: String) {
        if (header.length > MAX_SET_COOKIE_LENGTH ||
            header.any { it == '\r' || it == '\n' || (it.isISOControl() && it != '\t') }
        ) return
        val setterHost = normalizeHost(url.host) ?: return
        val parts = header.split(';')
        val nameValue = parts.firstOrNull()?.trim().orEmpty()
        val equals = nameValue.indexOf('=')
        if (equals <= 0) return
        val name = nameValue.substring(0, equals).trim()
        var value = nameValue.substring(equals + 1).trim()
        if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length - 1)
        }
        if (name.length !in 1..128 || name.any { it.isWhitespace() || it.isISOControl() || it in "()<>@,;:\\\"/[]?={}" }) return
        if (value.length > MAX_VALUE_LENGTH || value.any { it == ';' || it.isISOControl() }) return

        var domainAttribute: String? = null
        var pathAttribute: String? = null
        var secure = false
        var maxAgeSeconds: Long? = null
        var expiresAtMillis: Long? = null
        for (rawAttribute in parts.drop(1)) {
            val attribute = rawAttribute.trim()
            val attrEquals = attribute.indexOf('=')
            val attrName = (if (attrEquals >= 0) attribute.substring(0, attrEquals) else attribute)
                .trim().lowercase(Locale.ROOT)
            val attrValue = if (attrEquals >= 0) attribute.substring(attrEquals + 1).trim() else ""
            when (attrName) {
                "domain" -> domainAttribute = attrValue
                "path" -> pathAttribute = attrValue
                "secure" -> secure = true
                "max-age" -> maxAgeSeconds = attrValue.toLongOrNull()
                "expires" -> expiresAtMillis = parseExpires(attrValue)
                // HttpOnly / SameSite / Partitioned do not change what this
                // non-browser jar may send; unknown attributes are ignored.
            }
        }

        val path = pathAttribute?.takeIf { it.startsWith("/") && it.length <= 512 }
            ?: defaultPath(url.path)

        // __Secure-/__Host- prefixes (RFC 6265bis): refuse look-alikes that
        // do not carry the promised attributes.
        if (name.startsWith("__Secure-", true) && !secure) return
        if (name.startsWith("__Host-", true) &&
            (!secure || domainAttribute != null || path != "/")
        ) return
        // A Secure cookie planted over cleartext could shadow the real one
        // for later HTTPS requests in this job; browsers reject it too.
        if (secure && !url.protocol.equals("https", true)) return

        val domain: String
        val hostOnly: Boolean
        if (domainAttribute.isNullOrBlank()) {
            domain = setterHost
            hostOnly = true
        } else {
            val claimed = normalizeHost(domainAttribute.removePrefix(".")) ?: return
            // Domain must domain-match the setter, must not be a public
            // suffix (registrableDomain == null covers single labels and
            // known multi-label suffixes), and must stay inside the
            // setter's registrable domain so segments on sibling CDN hosts
            // work but nothing crosses to another tenant/site. IP setters
            // may only claim themselves.
            val setterIsIp = DownloadNetworkPolicy.parseLooseIpv4(setterHost) != null ||
                setterHost.contains(':')
            if (setterIsIp) {
                if (claimed != setterHost) return
            } else {
                if (setterHost != claimed && !setterHost.endsWith(".$claimed")) return
                val claimedRegistrable = DownloadNetworkPolicy.registrableDomain(claimed) ?: return
                if (claimedRegistrable != DownloadNetworkPolicy.registrableDomain(setterHost)) return
            }
            domain = claimed
            hostOnly = false
        }

        val now = nowMillis()
        val expiry = when {
            maxAgeSeconds != null -> if (maxAgeSeconds <= 0) 0L
                else now + maxAgeSeconds.coerceAtMost(MAX_AGE_SECONDS) * 1000L
            expiresAtMillis != null -> expiresAtMillis
            else -> Long.MAX_VALUE // session cookie: dies with the job jar
        }
        cookies.removeAll {
            it.name == name && it.domain == domain && it.path == path
        }
        if (expiry <= now) return // deletion
        if (cookies.size >= MAX_COOKIES) cookies.removeAt(0)
        cookies += Cookie(name, value, domain, hostOnly, path, secure, expiry)
    }

    private fun defaultPath(requestPath: String): String {
        if (requestPath.isEmpty() || !requestPath.startsWith("/")) return "/"
        val lastSlash = requestPath.lastIndexOf('/')
        return if (lastSlash <= 0) "/" else requestPath.substring(0, lastSlash)
    }

    private fun pathMatches(requestPath: String, cookiePath: String): Boolean =
        requestPath == cookiePath ||
            (requestPath.startsWith(cookiePath) &&
                (cookiePath.endsWith("/") || requestPath.getOrNull(cookiePath.length) == '/'))

    private fun parseExpires(value: String): Long? {
        // RFC 1123 is what servers send; RFC 850 / asctime are legacy.
        // java.time needs API 26 (minSdk is 24), so SimpleDateFormat it is.
        val patterns = listOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEEE, dd-MMM-yy HH:mm:ss zzz",
            "EEE MMM d HH:mm:ss yyyy",
        )
        for (pattern in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                    isLenient = false
                }.parse(value)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    private fun normalizeHost(host: String?): String? =
        host?.lowercase(Locale.ROOT)?.trim()?.trimEnd('.')
            ?.removeSurrounding("[", "]")?.takeIf { it.isNotEmpty() }

    private companion object {
        const val MAX_COOKIES = 64
        const val MAX_VALUE_LENGTH = 4096
        const val MAX_SET_COOKIE_LENGTH = 8192
        const val MAX_HEADER_LENGTH = 16384
        const val MAX_AGE_SECONDS = 400L * 24 * 60 * 60 // RFC 6265bis cap
    }
}
