package com.reivex.browser.offline

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/** URL and lineage rules for locally captured, normal-profile offline snapshots. */
internal object OfflinePageVersionPolicy {
    const val MAX_SOURCE_URL_CHARS = 2_048

    private val credentialRouteTokens = setOf(
        "login", "logout", "signin", "signout", "auth", "oauth", "authorize", "authorization",
        "account", "accounts", "session", "sessions", "password", "passcode", "credential",
        "credentials", "token", "signed", "signature", "sso", "mfa", "2fa", "register", "signup", "checkout",
        "payment", "payments", "reset", "forgot",
    )

    /**
     * Returns a canonical URL only when it is safe to retain as a local recapture address.
     * This only validates a string; it never resolves hosts or performs network access.
     */
    fun validatedSourceUrl(value: String?): String? {
        if (value.isNullOrBlank() || value.length > MAX_SOURCE_URL_CHARS || value.any(Char::isISOControl)) return null
        val uri = runCatching { URI(value).normalize() }.getOrNull() ?: return null
        if (uri.isOpaque || !uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null ||
            uri.rawQuery != null || uri.rawFragment != null ||
            (uri.port != -1 && uri.port !in 1..65535)
        ) return null
        val host = uri.host?.takeIf(String::isNotBlank)?.lowercase(Locale.ROOT) ?: return null
        if (host.split(Regex("[.:]+"), limit = 0).any(::isCredentialRouteSegment)) return null

        var decodedPath = uri.rawPath.orEmpty().replace("+", "%2B")
        repeat(3) {
            decodedPath = runCatching {
                URLDecoder.decode(decodedPath, StandardCharsets.UTF_8.name())
            }.getOrNull() ?: return null
        }
        if (decodedPath.any(Char::isISOControl) || ';' in decodedPath) return null
        val pathHasCredentialRoute = decodedPath.split('/').any(::isCredentialRouteSegment)
        if (pathHasCredentialRoute) return null

        val formattedHost = if (host.contains(':') && !host.startsWith('[')) "[$host]" else host
        val port = uri.port.takeUnless { it == -1 || it == 443 }?.let { ":$it" }.orEmpty()
        val path = uri.rawPath.orEmpty().ifBlank { "/" }
        return "https://$formattedHost$port$path".takeIf { it.length <= MAX_SOURCE_URL_CHARS }
    }

    fun matchesParent(parent: OfflinePage?, sourceUrl: String, isArticle: Boolean): Boolean {
        val parentUrl = parent?.sourceUrl ?: return false
        return parentUrl == sourceUrl && parent.isArticle == isArticle
    }

    private fun isCredentialRouteToken(token: String): Boolean = token.lowercase(Locale.ROOT) in credentialRouteTokens

    private fun isCredentialRouteSegment(segment: String): Boolean {
        val tokens = segment.split(Regex("[^A-Za-z0-9]+"), limit = 0).filter(String::isNotBlank)
        return tokens.any(::isCredentialRouteToken) || isCredentialRouteToken(tokens.joinToString(""))
    }
}
