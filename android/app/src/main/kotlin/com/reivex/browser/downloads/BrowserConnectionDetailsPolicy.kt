package com.reivex.browser.downloads

internal data class BrowserCertificateFacts(
    val subject: String? = null,
    val issuer: String? = null,
    val validFrom: String? = null,
    val validUntil: String? = null,
)

internal data class BrowserConnectionDetails(
    val origin: String,
    val encrypted: Boolean,
    val certificateAvailable: Boolean,
    val subject: String? = null,
    val issuer: String? = null,
    val validFrom: String? = null,
    val validUntil: String? = null,
)

internal data class BrowserConnectionState(
    val normalProfile: Boolean,
    val visibleWebView: Boolean,
    val mainDocumentCommitted: Boolean,
    val failed: Boolean,
    val sameUrl: Boolean,
    val sameEpoch: Boolean,
)

internal data class BrowserConnectionSheet(val url: String, val epoch: Int, val viewToken: Any, val details: BrowserConnectionDetails)

internal object BrowserConnectionDetailsPolicy {
    fun canInspect(state: BrowserConnectionState): Boolean =
        state.normalProfile && state.visibleWebView && state.mainDocumentCommitted &&
            !state.failed && state.sameUrl && state.sameEpoch

    fun origin(url: String): String? {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host ?: return null
        if (scheme !in setOf("http", "https") || host.isBlank() || uri.userInfo != null) return null
        if (uri.port != -1 && uri.port !in 1..65535) return null
        val port = uri.port.takeIf { it >= 0 && it != if (scheme == "https") 443 else 80 }
        return buildString {
            append(scheme).append("://").append(host.lowercase())
            if (port != null) append(':').append(port)
        }
    }

    fun inspect(url: String, facts: BrowserCertificateFacts?): BrowserConnectionDetails? {
        val origin = origin(url) ?: return null
        if (origin.startsWith("http://")) return BrowserConnectionDetails(origin, encrypted = false, certificateAvailable = false)
        val certificate = facts ?: return BrowserConnectionDetails(origin, encrypted = true, certificateAvailable = false)
        return BrowserConnectionDetails(
            origin = origin,
            encrypted = true,
            certificateAvailable = true,
            subject = clean(certificate.subject),
            issuer = clean(certificate.issuer),
            validFrom = clean(certificate.validFrom),
            validUntil = clean(certificate.validUntil),
        )
    }

    private fun clean(value: String?): String? = value?.take(512)?.map { c ->
        if (c.isISOControl() || Character.getType(c) == Character.FORMAT.toInt()) ' ' else c
    }?.joinToString("")?.trim()
        ?.take(180)?.takeIf(String::isNotEmpty)
}
