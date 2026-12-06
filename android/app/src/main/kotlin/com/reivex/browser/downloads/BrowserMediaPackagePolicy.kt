package com.reivex.browser.downloads

internal object BrowserMediaPackagePolicy {
    enum class Action { DOWNLOAD_NOW, ADD_TO_QUEUE }
    data class Candidate(
        val url: String,
        val page: String,
        val format: String,
        val knownBytes: Long? = null,
        val observedCredential: Boolean = false,
        val targetAllowed: Boolean = true,
        val reportedVideoHeight: Int? = null,
        val observedDurationSeconds: Long? = null,
        val observedResponse: Boolean = false,
    )

    data class Review(
        val page: String,
        val candidates: List<Candidate>,
        val skipped: Int,
        val candidatesMayBeTruncated: Boolean = false,
    )

    fun review(
        candidates: List<Candidate>,
        currentPage: String,
        eligible: Boolean,
        candidatesMayBeTruncated: Boolean = false,
    ): Review? {
        if (!eligible || currentPage.length !in 8..16_384) return null
        val page = runCatching { DownloadHttp.validateUrl(currentPage).toString() }.getOrNull() ?: return null
        val seen = mutableSetOf<String>()
        val accepted = candidates.filter { item ->
            if (item.url.length !in 8..16_384 || item.page != page || item.observedCredential || !item.targetAllowed) {
                return@filter false
            }
            val safe = runCatching {
                DownloadHttp.validateUrl(item.url)
            }.isSuccess && item.format in setOf("video", "audio", "hls", "dash", "file", "subtitle") &&
                item.knownBytes?.let { it <= 0 } != true
            // Fragments are not sent over HTTP, but preserve the complete query:
            // signed URLs differing by tokens/parameters are different resources.
            safe && seen.add(item.url.substringBefore('#'))
        }
        return Review(page, accepted, candidates.size - accepted.size, candidatesMayBeTruncated)
    }

    fun appendReviewed(review: Review, candidates: List<Candidate>): Review {
        val batch = this.review(candidates, review.page, eligible = true) ?: return review
        val seen = review.candidates.mapTo(HashSet()) { it.url.substringBefore('#') }
        val accepted = batch.candidates.filter { seen.add(it.url.substringBefore('#')) }
        return review.copy(
            candidates = review.candidates + accepted,
            skipped = review.skipped + candidates.size - accepted.size,
        )
    }

    fun selected(review: Review, selectedUrls: Set<String>): List<Candidate>? {
        if (selectedUrls.isEmpty()) return null
        val result = review.candidates.filter { it.url in selectedUrls }
        return result.takeIf { it.size == selectedUrls.size }
    }

    internal enum class Filter(val label: String) {
        ALL("Todos"), VIDEO("Vídeos"), AUDIO("Áudios"), FILE("Arquivos"), SUBTITLE("Legendas");
        fun accepts(format: String) = when (this) {
            ALL -> true
            VIDEO -> format == "video" || format == "hls" || format == "dash"
            AUDIO -> format == "audio"
            FILE -> format == "file"
            SUBTITLE -> format == "subtitle"
        }
    }

    internal enum class SizeFilter(val label: String) {
        ALL("Qualquer tamanho"), KNOWN("Tamanho estimado"), UNKNOWN("Sem estimativa");

        fun accepts(bytes: Long?) = when (this) {
            ALL -> true
            KNOWN -> bytes != null
            UNKNOWN -> bytes == null
        }
    }

    internal enum class ResolutionFilter(val label: String, val minimumHeight: Int?) {
        ALL("Qualquer resolução", null), HD("720p ou superior", 720),
        FULL_HD("1080p ou superior", 1080), ULTRA_HD("2160p ou superior", 2160);

        fun accepts(height: Int?) = minimumHeight == null || (height != null && height >= minimumHeight)
    }

    private val numericQualityLabel = Regex("[0-9]{2,5}[pP]")

    /** Prefer the dimension already measured by the player; do not infer it from a URL or a marketing label. */
    fun reportedHeight(format: String, playerHeight: Int?, quality: String, declaredAudio: Boolean): Int? {
        if (!Filter.VIDEO.accepts(format) || declaredAudio) return null
        return playerHeight?.takeIf { it in 90..4320 }
            ?: quality.trim().takeIf(numericQualityLabel::matches)?.dropLast(1)
                ?.toIntOrNull()?.takeIf { it in 90..4320 }
    }

    /** A DOM duration is scoped to the directly used URL and its page, not all variants. */
    fun observedDuration(choice: BrowserDownloadChoice): Long? {
        val capture = choice.capture ?: return null
        if (!capture.durationFromCurrentSrc || capture.source != "video" || choice.format != "video" ||
            choice.declaredAudio || choice.separateAudio || capture.url != choice.url || capture.page != choice.page ||
            DownloadSourceSelection.kind(choice.url) != DownloadSourceSelection.Kind.DIRECT_FILE ||
            choice.mimeHint.contains("mpegurl", ignoreCase = true) ||
            choice.mimeHint.contains("dash+xml", ignoreCase = true)) return null
        return capture.duration.takeIf { it.isFinite() && it in 120.0..604_800.0 }?.toLong()
    }

    internal enum class DurationFilter(val label: String, val minimum: Long?) {
        ALL("Qualquer duração", null), FIVE("5 minutos ou mais", 300),
        TWENTY("20 minutos ou mais", 1200), HOUR("1 hora ou mais", 3600);

        fun accepts(seconds: Long?) = minimum == null || (seconds != null && seconds >= minimum)
    }

    internal enum class SortOrder(val label: String) {
        DETECTED("Ordem de detecção"), NAME("Nome (A–Z)"), SIZE_DESCENDING("Maior tamanho primeiro"),
        RESOLUTION_DESCENDING("Maior resolução informada"), DURATION_DESCENDING("Maior duração observada");
    }

    fun visible(
        candidates: List<Candidate>,
        filter: Filter,
        nameQuery: String,
        sizeFilter: SizeFilter = SizeFilter.ALL,
        sortOrder: SortOrder = SortOrder.DETECTED,
        resolutionFilter: ResolutionFilter = ResolutionFilter.ALL,
        durationFilter: DurationFilter = DurationFilter.ALL,
        displayName: (Candidate) -> String? = { DownloadResourceIdentity.bestName(null, it.url, null) },
    ): List<Candidate> {
        val query = nameQuery.trim()
        val filtered = if (filter == Filter.ALL && sizeFilter == SizeFilter.ALL &&
            resolutionFilter == ResolutionFilter.ALL && durationFilter == DurationFilter.ALL && query.isEmpty()) {
            candidates
        } else {
            candidates.filter { item ->
                filter.accepts(item.format) && sizeFilter.accepts(item.knownBytes) &&
                    resolutionFilter.accepts(item.reportedVideoHeight) && durationFilter.accepts(item.observedDurationSeconds) &&
                    (query.isEmpty() || displayName(item)?.contains(query, ignoreCase = true) == true)
            }
        }
        return when (sortOrder) {
            SortOrder.DETECTED -> filtered
            SortOrder.NAME -> filtered.sortedWith(compareBy(nullsLast(String.CASE_INSENSITIVE_ORDER), displayName))
            // Preserve the detection order for ties and put unreported sizes last.
            SortOrder.SIZE_DESCENDING -> filtered.sortedByDescending(Candidate::knownBytes)
            SortOrder.RESOLUTION_DESCENDING -> filtered.sortedByDescending(Candidate::reportedVideoHeight)
            SortOrder.DURATION_DESCENDING -> filtered.sortedByDescending(Candidate::observedDurationSeconds)
        }
    }

    /** Invert only the visible rows; retain selections hidden by search, format or size. */
    fun invertVisible(selected: Set<String>, visible: List<Candidate>): Set<String> =
        selected.toMutableSet().apply {
            visible.forEach { if (!remove(it.url)) add(it.url) }
        }

    data class SelectionSummary(
        val knownBytes: java.math.BigInteger,
        val unknownSizes: Int,
        val observedResponses: Int,
        val unverifiedResponses: Int,
    )

    fun summary(selection: List<Candidate>): SelectionSummary = SelectionSummary(
        knownBytes = selection.mapNotNull { it.knownBytes }.fold(java.math.BigInteger.ZERO) { total, bytes ->
            total + java.math.BigInteger.valueOf(bytes)
        },
        unknownSizes = selection.count { it.knownBytes == null },
        observedResponses = selection.count(Candidate::observedResponse),
        unverifiedResponses = selection.count { !it.observedResponse },
    )

    fun shouldReleaseQueue(action: Action, insertedCount: Int, contextCurrent: Boolean): Boolean =
        action == Action.DOWNLOAD_NOW && insertedCount > 0 && contextCurrent

    fun isCurrent(review: Review, page: String, profile: String, expectedProfile: String,
        epoch: Int, expectedEpoch: Int, resumed: Boolean, privateMode: Boolean): Boolean =
        resumed && !privateMode && page == review.page && profile == expectedProfile && epoch == expectedEpoch
}
