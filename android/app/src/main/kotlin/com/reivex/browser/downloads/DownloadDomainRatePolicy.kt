package com.reivex.browser.downloads

import java.net.IDN
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal const val DOWNLOAD_DOMAIN_RATE_RULES = "downloads.domain_rate_rules"
internal val downloadDomainRateChoicesKiB = listOf(64, 128, 256, 512, 1024, 2048)

/** Exact-host caps for direct HTTP response bodies. No wildcards, ports, paths, or URL data. */
internal object DownloadDomainRatePolicy {
    const val MAX_RULES = 32
    const val MAX_ENCODED_CHARS = 4096

    fun canonicalHost(value: String?): String? {
        if (value == null || value.length !in 1..253 || value.any { it.isWhitespace() || it.isISOControl() }) return null
        if (value.any { it in ":/@?#[]\\*" }) return null
        val trimmed = if (value.endsWith('.')) value.dropLast(1) else value
        if (trimmed.isBlank() || trimmed.length > 253) return null
        val ascii = runCatching { IDN.toASCII(trimmed, IDN.USE_STD3_ASCII_RULES) }.getOrNull()
            ?.lowercase(Locale.ROOT) ?: return null
        if (ascii.length > 253) return null
        val labels = ascii.split('.')
        if (labels.any { it.isEmpty() || it.length > 63 }) return null
        return ascii
    }

    /** Compact local format: one `exact-host=KiB/s` rule per line. Invalid data fails closed. */
    fun parse(raw: String?): Map<String, Int>? {
        if (raw.isNullOrBlank()) return emptyMap()
        if (raw.length > MAX_ENCODED_CHARS) return null
        val lines = raw.lineSequence().filter(String::isNotBlank).toList()
        if (lines.size > MAX_RULES) return null
        val result = linkedMapOf<String, Int>()
        for (line in lines) {
            if (line.count { it == '=' } != 1) return null
            val host = canonicalHost(line.substringBefore('=')) ?: return null
            val rate = line.substringAfter('=').toIntOrNull()?.takeIf { it in downloadDomainRateChoicesKiB } ?: return null
            if (result.put(host, rate) != null) return null
        }
        return result.toSortedMap()
    }

    fun encode(rules: Map<String, Int>): String? {
        if (rules.size > MAX_RULES) return null
        val normalized = linkedMapOf<String, Int>()
        rules.forEach { (rawHost, rate) ->
            val host = canonicalHost(rawHost) ?: return null
            if (rate !in downloadDomainRateChoicesKiB || normalized.put(host, rate) != null) return null
        }
        return normalized.toSortedMap().entries.joinToString("\n") { "${it.key}=${it.value}" }
            .takeIf { it.length <= MAX_ENCODED_CHARS }
    }

    fun rateKiBForHost(host: String?, rules: Map<String, Int>): Int? =
        canonicalHost(host)?.let(rules::get)
}

/** The queue can switch configurations only after all jobs from the current batch have finished. */
internal class DownloadDomainRateBatch(private val raw: String?) {
    val rules = DownloadDomainRatePolicy.parse(raw).orEmpty()
    val limiters = ConcurrentHashMap<String, DownloadGlobalLimiter>()

    fun atIdle(raw: String?): DownloadDomainRateBatch {
        if (raw == this.raw) return this
        val updated = DownloadDomainRateBatch(raw)
        return if (rules == updated.rules) this else updated
    }
}

/** Shares each configured host timeline across all concurrently running direct downloads. */
internal class DownloadDomainRatePacerFactory(
    private val global: DownloadGlobalLimiter,
    itemRateKiB: Int,
    private val rules: Map<String, Int>,
    private val domainLimiters: ConcurrentHashMap<String, DownloadGlobalLimiter>,
    private val elapsed: () -> Long,
    queueLimiter: DownloadGlobalLimiter? = null,
    siteLimiter: DownloadGlobalLimiter? = null,
    liveItemRate: Boolean = false,
) {
    private val itemLimiter = DownloadGlobalLimiter(elapsed)
    init { updateItemRate(itemRateKiB) }

    fun updateItemRate(rateKiB: Int) {
        itemLimiter.setLimit(rateKiB.takeIf { it in downloadableItemRates && it > 0 }?.times(1024L) ?: 0L)
    }
    private val fixedLimiters = listOfNotNull(queueLimiter, siteLimiter)
    // Fixed routes with no local limits keep the original global fast path.
    // Active transfers opt in because their rate can change after issuing a response pacer.
    private val base: DownloadChunkPacer = if (liveItemRate || itemLimiter.rateLimited || fixedLimiters.isNotEmpty())
        DownloadCombinedPacer(global, itemLimiter, fixedLimiters) else global

    fun forHost(host: String?): DownloadChunkPacer = forHosts(listOfNotNull(host))

    /** Applies every matching exact-host cap in the observed redirect chain, so a redirect can't shed the source cap. */
    fun forHosts(hosts: Iterable<String>): DownloadChunkPacer {
        val matching = hosts.mapNotNull { DownloadDomainRatePolicy.canonicalHost(it) }.distinct()
            .mapNotNull { host -> rules[host]?.let { host to it } }
        if (matching.isEmpty()) return base
        val limiters = matching.map { (host, rate) ->
            domainLimiters.computeIfAbsent(host) { DownloadGlobalLimiter(elapsed).apply { setLimit(rate * 1024L) } }
        }
        return DownloadCombinedPacer(global, itemLimiter, fixedLimiters + limiters)
    }
}
