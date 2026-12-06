package com.reivex.browser.downloads

import com.reivex.browser.downloads.BrowserCaptureSourceEvidence.Source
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
        DETECTED("Ordem da lista"), RECENT("Capturas mais recentes"), NAME("Nome (A–Z)"),
        SIZE_DESCENDING("Maior tamanho primeiro"), SIZE_ASCENDING("Menor tamanho primeiro"),
        DOMAIN("Domínio (A–Z)"),
        LONGEST("Maior duração primeiro"), SHORTEST("Menor duração primeiro"),
        HLS_PEAK_HIGH("Maior taxa de pico HLS"), HLS_PEAK_LOW("Menor taxa de pico HLS"),
    }

    data class Parsed(
        val extensions: Set<String>,
        val domain: String?,
        val includeSubdomains: Boolean,
        val minimumBytes: Long?,
        val maximumBytes: Long?,
        val error: String? = null,
        val mime: String? = null,
        val minimumDuration: Double? = null,
        val maximumDuration: Double? = null,
        val source: Source? = null,
        val minimumHlsPeak: Long? = null,
        val maximumHlsPeak: Long? = null,
        val videoDeclarations: BrowserPackageVideoDeclarations.Filter = BrowserPackageVideoDeclarations.Filter(),
    ) {
        val active: Boolean get() = extensions.isNotEmpty() || domain != null ||
            minimumBytes != null || maximumBytes != null || mime != null ||
            minimumDuration != null || maximumDuration != null || source != null ||
            minimumHlsPeak != null || maximumHlsPeak != null || videoDeclarations.active

        fun accepts(candidate: BrowserMediaPackagePolicy.Candidate, name: String?): Boolean =
            acceptsWithoutName(candidate) && matchesExtension(name)

        fun matchesExtension(name: String?): Boolean =
            extensions.isEmpty() || name?.let(DownloadFileKind::extension)?.lowercase(Locale.ROOT) in extensions

        fun acceptsWithoutName(
            candidate: BrowserMediaPackagePolicy.Candidate,
            resolveHost: (String) -> String? = ::host,
        ): Boolean {
            if (error != null) return false
            if (source != null && captureSource(candidate) != source) return false
            if (!videoDeclarations.accepts(candidate)) return false
            if (domain != null) {
                val host = resolveHost(candidate.url) ?: return false
                if (host != domain && !(includeSubdomains && host.endsWith(".$domain"))) return false
            }
            if (minimumBytes != null || maximumBytes != null) {
                val bytes = candidate.knownBytes ?: return false
                if (minimumBytes != null && bytes < minimumBytes) return false
                if (maximumBytes != null && bytes > maximumBytes) return false
            }
            if (mime != null) {
                val reported = candidate.mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return false
                if (mime.endsWith("/*")) {
                    if (!reported.startsWith(mime.dropLast(1))) return false
                } else if (mime != reported) return false
            }
            if (minimumDuration != null || maximumDuration != null) {
                val duration = knownDuration(candidate) ?: return false
                if (minimumDuration != null && duration < minimumDuration) return false
                if (maximumDuration != null && duration > maximumDuration) return false
            }
            if (minimumHlsPeak != null || maximumHlsPeak != null) {
                val peak = knownHlsPeak(candidate) ?: return false
                if (minimumHlsPeak != null && peak < minimumHlsPeak) return false
                if (maximumHlsPeak != null && peak > maximumHlsPeak) return false
            }
            return true
        }
    }

    fun parse(
        extensions: String, domain: String, includeSubdomains: Boolean,
        minimum: String, maximum: String, unit: SizeUnit,
        mimeType: String = "", durationMin: String = "", durationMax: String = "",
        source: Source? = null,
        hlsPeakMin: String = "", hlsPeakMax: String = "",
        hlsFpsMin: String = "", hlsFpsMax: String = "", hlsCodec: String = "",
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
        val mime = mimeType.trim().lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
        val mimePattern = Regex("[a-z0-9][a-z0-9!_.+-]{0,38}/(\\*|[a-z0-9][a-z0-9!_.+-]{0,38})")
        if (error == null && mime != null && !mimePattern.matches(mime))
            error = "Informe um MIME como video/mp4 ou video/*."
        val shortest = parseDuration(durationMin)
        val longest = parseDuration(durationMax)
        if (error == null && ((durationMin.isNotBlank() && shortest == null) ||
                (durationMax.isNotBlank() && longest == null)))
            error = "Informe a duração em segundos, maior ou igual a zero."
        if (error == null && shortest != null && longest != null && shortest > longest)
            error = "A duração mínima não pode ser maior que a máxima."
        val minimumHlsPeak = parseHlsPeak(hlsPeakMin)
        val maximumHlsPeak = parseHlsPeak(hlsPeakMax)
        if (error == null && ((hlsPeakMin.isNotBlank() && minimumHlsPeak == null) ||
                (hlsPeakMax.isNotBlank() && maximumHlsPeak == null)))
            error = "Informe uma taxa HLS válida em kb/s, com até três casas decimais."
        if (error == null && minimumHlsPeak != null && maximumHlsPeak != null && minimumHlsPeak > maximumHlsPeak)
            error = "A taxa de pico mínima não pode ser maior que a máxima."
        val declarations = BrowserPackageVideoDeclarations.parse(hlsFpsMin, hlsFpsMax, hlsCodec)
        return Parsed(tokens, normalizedDomain, includeSubdomains, min, max, error ?: declarations.error, mime, shortest, longest, source,
            minimumHlsPeak, maximumHlsPeak, declarations)
    }

    private fun parseDuration(input: String): Double? {
        val text = input.trim()
        if (!text.matches(Regex("[0-9]{1,9}(?:[.,][0-9]{1,3})?"))) return null
        return text.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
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

    private fun parseHlsPeak(text: String): Long? {
        val value = text.trim()
        if (!value.matches(Regex("[0-9]{1,9}(?:[.,][0-9]{1,3})?"))) return null
        return runCatching {
            BigDecimal(value.replace(',', '.')).movePointRight(3).longValueExact()
                .takeIf { it in 0L..BrowserHlsPeakBandwidth.MAX_BITS_PER_SECOND }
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

    fun knownDuration(candidate: BrowserMediaPackagePolicy.Candidate): Double? =
        candidate.durationSeconds?.takeIf { it.isFinite() && it > 0.0 }

    fun knownHlsPeak(candidate: BrowserMediaPackagePolicy.Candidate): Long? =
        candidate.hlsPeakBitsPerSecond?.takeIf {
            candidate.format == "hls" && it in 1L..BrowserHlsPeakBandwidth.MAX_BITS_PER_SECOND
        }

    fun captureSource(candidate: BrowserMediaPackagePolicy.Candidate): Source =
        candidate.captureEvidence?.source ?: Source.UNKNOWN

    fun visible(
        candidates: List<BrowserMediaPackagePolicy.Candidate>, filters: Parsed, order: Order,
        displayName: (BrowserMediaPackagePolicy.Candidate) -> String?,
    ): List<BrowserMediaPackagePolicy.Candidate> =
        visibleWithHostResolver(candidates, filters, order, displayName, ::host)

    internal fun visibleWithHostResolver(
        candidates: List<BrowserMediaPackagePolicy.Candidate>, filters: Parsed, order: Order,
        displayName: (BrowserMediaPackagePolicy.Candidate) -> String?,
        resolveHost: (String) -> String?,
    ): List<BrowserMediaPackagePolicy.Candidate> {
        if (filters.error != null) return emptyList()
        if (order == Order.DOMAIN) return sortByDomain(candidates, filters, displayName, resolveHost)
        val filtered = if (filters.active) {
            candidates.filter { candidate ->
                filters.acceptsWithoutName(candidate, resolveHost) &&
                    (filters.extensions.isEmpty() || filters.matchesExtension(displayName(candidate)))
            }
        } else candidates
        return when (order) {
            Order.DETECTED -> filtered
            // The stable sort preserves list order for equal timestamps and rows without a receipt time.
            Order.RECENT -> filtered.sortedWith(compareBy(nullsLast(reverseOrder<Long>())) {
                it.captureEvidence?.receivedAt
            })
            Order.NAME -> filtered.sortedWith(compareBy(nullsLast(String.CASE_INSENSITIVE_ORDER), displayName))
            Order.SIZE_DESCENDING -> filtered.sortedByDescending { it.knownBytes }
            Order.SIZE_ASCENDING -> filtered.sortedWith(compareBy(nullsLast()) { it.knownBytes })
            Order.DOMAIN -> error("Domain order was handled before filtering")
            Order.LONGEST -> filtered.sortedWith(compareBy(nullsLast(reverseOrder<Double>()), ::knownDuration))
            Order.SHORTEST -> filtered.sortedWith(compareBy(nullsLast<Double>(), ::knownDuration))
            Order.HLS_PEAK_HIGH -> filtered.sortedWith(compareBy(nullsLast(reverseOrder<Long>()), ::knownHlsPeak))
            Order.HLS_PEAK_LOW -> filtered.sortedWith(compareBy(nullsLast<Long>(), ::knownHlsPeak))
        }
    }

    private data class DomainRow(val candidate: BrowserMediaPackagePolicy.Candidate, val host: String?)

    private fun sortByDomain(
        candidates: List<BrowserMediaPackagePolicy.Candidate>,
        filters: Parsed,
        displayName: (BrowserMediaPackagePolicy.Candidate) -> String?,
        resolveHost: (String) -> String?,
    ): List<BrowserMediaPackagePolicy.Candidate> {
        val filtered = ArrayList<DomainRow>()
        val filterActive = filters.active
        for (candidate in candidates) {
            var resolved = false
            var host: String? = null
            fun key(): String? {
                if (!resolved) {
                    host = resolveHost(candidate.url)
                    resolved = true // A missing host is also a cached key for this row.
                }
                return host
            }
            if (!filterActive || filters.acceptsWithoutName(candidate) { key() } &&
                (filters.extensions.isEmpty() || filters.matchesExtension(displayName(candidate)))
            ) filtered += DomainRow(candidate, key())
        }
        // Sort in place with the same stable comparator and keep unknown hosts last.
        filtered.sortWith(compareBy(nullsLast(String.CASE_INSENSITIVE_ORDER), DomainRow::host))
        return filtered.map(DomainRow::candidate)
    }

}
