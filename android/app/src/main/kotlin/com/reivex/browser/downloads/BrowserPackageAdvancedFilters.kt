package com.reivex.browser.downloads

import java.math.BigDecimal
import java.net.IDN
import java.net.URI
import java.util.Locale

/** Filters only evidence already in the review; never probes an address or guesses missing sizes. */
internal object BrowserPackageAdvancedFilters {
    enum class SizeUnit(val label: String, val multiplier: Long) {
        KB("KB", 1_000L), MB("MB", 1_000_000L), GB("GB", 1_000_000_000L),
    }

    enum class Order(val label: String) {
        DETECTED("Ordem de detecção"), NAME("Nome (A–Z)"),
        SIZE_DESCENDING("Maior tamanho primeiro"), SIZE_ASCENDING("Menor tamanho primeiro"),
        DOMAIN("Domínio (A–Z)"),
    }

    data class Parsed(
        val extensions: Set<String>,
        val domain: String?,
        val includeSubdomains: Boolean,
        val minimumBytes: Long?,
        val maximumBytes: Long?,
        val error: String? = null,
    ) {
        val active: Boolean get() = extensions.isNotEmpty() || domain != null ||
            minimumBytes != null || maximumBytes != null

        fun accepts(candidate: BrowserMediaPackagePolicy.Candidate, name: String?): Boolean {
            if (error != null) return false
            if (extensions.isNotEmpty() &&
                name?.let(DownloadFileKind::extension)?.lowercase(Locale.ROOT) !in extensions) return false
            if (domain != null) {
                val host = host(candidate.url) ?: return false
                if (host != domain && !(includeSubdomains && host.endsWith(".$domain"))) return false
            }
            if (minimumBytes != null || maximumBytes != null) {
                val bytes = candidate.knownBytes ?: return false
                if (minimumBytes != null && bytes < minimumBytes) return false
                if (maximumBytes != null && bytes > maximumBytes) return false
            }
            return true
        }
    }

    fun parse(
        extensions: String, domain: String, includeSubdomains: Boolean,
        minimum: String, maximum: String, unit: SizeUnit,
    ): Parsed {
        val tokens = extensions.trim().split(Regex("[,;\\s]+"))
            .filter(String::isNotEmpty).map { it.removePrefix(".").lowercase(Locale.ROOT) }.toSet()
        val normalizedDomain = domain.trim().takeIf(String::isNotEmpty)?.let(::normalizeDomain)
        var error = when {
            tokens.size > 32 || tokens.any { !it.matches(Regex("[a-z0-9]{1,16}")) } ->
                "Use extensões como mp4, apk ou pdf, separadas por vírgulas."
            domain.isNotBlank() && normalizedDomain == null -> "Informe somente o domínio, sem caminho nem porta."
            else -> null
        }
        val min = parseBytes(minimum, unit)
        val max = parseBytes(maximum, unit)
        if (error == null && ((minimum.isNotBlank() && min == null) || (maximum.isNotBlank() && max == null)))
            error = "Informe um tamanho válido, maior ou igual a zero, sem ultrapassar o limite de bytes suportado."
        if (error == null && min != null && max != null && min > max)
            error = "O tamanho mínimo não pode ser maior que o máximo."
        return Parsed(tokens, normalizedDomain, includeSubdomains, min, max, error)
    }

    private fun parseBytes(text: String, unit: SizeUnit): Long? {
        val value = text.trim()
        if (value.isEmpty()) return null
        if (!value.matches(Regex("[0-9]{1,19}(?:[.,][0-9]{1,9})?"))) return null
        return runCatching {
            BigDecimal(value.replace(',', '.')).multiply(BigDecimal.valueOf(unit.multiplier))
                .longValueExact().takeIf { it >= 0L }
        }.getOrNull()
    }

    private fun normalizeDomain(value: String): String? = runCatching {
        if (value.length !in 1..253 || value.any { it.isWhitespace() || it in "/\\:@?#*" }) return null
        val ascii = IDN.toASCII(value.trimEnd('.'), IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT)
        ascii.takeIf { it.isNotEmpty() && it.split('.').all { label ->
            label.length in 1..63 && label.first() != '-' && label.last() != '-'
        } }
    }.getOrNull()

    internal fun host(url: String): String? = runCatching {
        URI(url).host?.let(::normalizeDomain)
    }.getOrNull()

    fun visible(
        candidates: List<BrowserMediaPackagePolicy.Candidate>, filters: Parsed, order: Order,
        displayName: (BrowserMediaPackagePolicy.Candidate) -> String?,
    ): List<BrowserMediaPackagePolicy.Candidate> {
        val filtered = if (filters.active || filters.error != null)
            candidates.filter { filters.accepts(it, displayName(it)) } else candidates
        return when (order) {
            Order.DETECTED -> filtered
            Order.NAME -> filtered.sortedWith(compareBy(nullsLast(String.CASE_INSENSITIVE_ORDER), displayName))
            Order.SIZE_DESCENDING -> filtered.sortedByDescending { it.knownBytes }
            Order.SIZE_ASCENDING -> filtered.sortedWith(compareBy(nullsLast()) { it.knownBytes })
            Order.DOMAIN -> filtered.sortedWith(compareBy(nullsLast(String.CASE_INSENSITIVE_ORDER)) { host(it.url) })
        }
    }
}
