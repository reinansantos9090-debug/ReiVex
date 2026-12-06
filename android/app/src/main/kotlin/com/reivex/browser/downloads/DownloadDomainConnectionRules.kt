package com.reivex.browser.downloads

internal const val DOWNLOAD_DOMAIN_CONNECTION_RULES = "downloads.domain_connection_rules"
internal val downloadDomainConnectionChoices = downloadHostConnectionChoices.filter { it > 0 }

/** Local exact-host response limits. A rule can tighten a positive global fallback, never raise it. */
internal object DownloadDomainConnectionRules {
    const val MAX_RULES = DownloadDomainRatePolicy.MAX_RULES
    const val MAX_ENCODED_CHARS = DownloadDomainRatePolicy.MAX_ENCODED_CHARS
    private val limitsByText = downloadDomainConnectionChoices.associateBy(Int::toString)

    /** One `host=limit` per line. Null means invalid; empty means no overrides. */
    fun parse(raw: String?): Map<String, Int>? {
        if (raw == null) return emptyMap()
        if (raw.length > MAX_ENCODED_CHARS) return null
        val rules = sortedMapOf<String, Int>()
        for (line in raw.lineSequence()) {
            if (line.isBlank()) continue
            if (rules.size >= MAX_RULES || line.count { it == '=' } != 1) return null
            val host = DownloadDomainRatePolicy.canonicalHost(line.substringBefore('=')) ?: return null
            val limit = limitsByText[line.substringAfter('=')] ?: return null
            if (rules.put(host, limit) != null) return null
        }
        return rules
    }

    fun encode(rules: Map<String, Int>): String? {
        if (rules.size > MAX_RULES) return null
        val normalized = sortedMapOf<String, Int>()
        for ((rawHost, limit) in rules) {
            val host = DownloadDomainRatePolicy.canonicalHost(rawHost) ?: return null
            if (limit !in downloadDomainConnectionChoices || normalized.put(host, limit) != null) return null
        }
        return normalized.entries.joinToString("\n") { (host, limit) -> "$host=$limit" }
            .takeIf { it.length <= MAX_ENCODED_CHARS }
    }

    /** Rules must be canonical, as returned by [parse]. Zero means no positive limit applies. */
    fun effectiveLimit(host: String?, globalLimit: Int, rules: Map<String, Int>): Int =
        effectiveLimitForCanonicalHost(DownloadDomainRatePolicy.canonicalHost(host), globalLimit, rules)

    fun effectiveLimitForCanonicalHost(host: String?, globalLimit: Int, rules: Map<String, Int>): Int {
        val fallback = globalLimit.coerceAtLeast(0)
        val exact = host?.let(rules::get)
            ?.takeIf { it in downloadDomainConnectionChoices } ?: return fallback
        return if (fallback == 0) exact else minOf(exact, fallback)
    }
}
