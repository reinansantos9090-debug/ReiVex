package com.reivex.browser.downloads

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Removes only a small set of known analytics identifiers from an explicitly
 * requested share URL. The input is never canonicalized: retained raw query
 * fields, their order/encoding, and the fragment are copied verbatim.
 */
internal object BrowserSharePrivacy {
    private const val MAX_URL_LENGTH = 8_192
    private const val MAX_QUERY_FIELDS = 64

    private val trackingKeys = setOf(
        "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
        "utm_id", "utm_source_platform", "utm_creative_format", "utm_marketing_tactic",
        "gclid", "dclid", "gbraid", "wbraid", "fbclid", "msclkid", "twclid",
        "igshid", "mc_cid", "mc_eid", "_ga", "_gl",
    )

    // Any indication that the query carries authorization makes the URL opaque.
    private val signedKeys = setOf(
        "sign", "signature", "sig", "token", "auth", "authorization",
        "access_token", "jwt", "api_key", "apikey", "client_secret", "session",
        "sessionid", "password", "code", "state", "expires", "expiry",
        "expiration", "expire", "x-amz-algorithm", "x-amz-signature",
        "x-amz-credential", "x-amz-date", "x-amz-signedheaders", "x-amz-expires",
        "x-amz-security-token", "x-goog-algorithm", "x-goog-signature",
        "x-goog-credential", "x-goog-date", "x-goog-signedheaders", "x-goog-expires",
        "hdntl", "hdnts", "policy", "__token__", "awsaccesskeyid",
    )

    fun stripTrackingParameters(url: String): String {
        if (url.length > MAX_URL_LENGTH) return url

        val uri = runCatching { URI(url) }.getOrNull() ?: return url
        if (!uri.scheme.equals("http", true) && !uri.scheme.equals("https", true)) return url
        if (uri.host.isNullOrEmpty() || uri.rawUserInfo != null) return url

        val rawQuery = uri.rawQuery ?: return url
        if (rawQuery.isEmpty() || ';' in rawQuery) return url
        val fragmentStart = url.indexOf('#').let { if (it < 0) url.length else it }
        val queryStart = fragmentStart - rawQuery.length - 1
        if (queryStart < 0 || url[queryStart] != '?') return url

        val fields = rawQuery.split('&')
        if (fields.size > MAX_QUERY_FIELDS) return url

        val names = fields.map { field ->
            val rawName = field.substringBefore('=')
            if (BAD_PERCENT_ESCAPE.containsMatchIn(rawName)) return url
            runCatching { URLDecoder.decode(rawName, StandardCharsets.UTF_8.name()) }
                .getOrNull() ?: return url
        }
        val normalizedNames = names.map { it.lowercase() }
        if (normalizedNames.any { it in signedKeys }) return url

        val retained = fields.filterIndexed { index, _ -> normalizedNames[index] !in trackingKeys }
        if (retained.size == fields.size) return url

        val prefix = url.substring(0, queryStart)
        val suffix = url.substring(fragmentStart)
        return if (retained.isEmpty()) prefix + suffix
        else prefix + "?" + retained.joinToString("&") + suffix
    }

    private val BAD_PERCENT_ESCAPE = Regex("%(?![0-9a-fA-F]{2})")
}
