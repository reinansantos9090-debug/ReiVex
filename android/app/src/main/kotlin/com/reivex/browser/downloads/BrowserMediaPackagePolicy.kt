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
        val sizeEstimated: Boolean = false,
        val mime: String? = null,
        val durationSeconds: Double? = null,
        val captureEvidence: BrowserCaptureSourceEvidence? = null,
        val namingEvidence: NamingEvidence? = null,
        val hlsPeakBitsPerSecond: Long? = null,
        val hlsVariantMetadata: BrowserHlsVariantMetadata.Hints? = null,
        // Rendition identity from detection. Without it the package could
        // neither label rows by quality nor avoid preselecting every
        // quality/source of the same video.
        val quality: String = "",
        val masterUrl: String = "",
        val separateAudio: Boolean = false,
        val playerConfirmed: Boolean = false,
    )

    class NamingEvidence private constructor(
        val disposition: String?,
        val mime: String?,
    ) {
        companion object {
            private val mediaType = Regex("[a-zA-Z0-9][a-zA-Z0-9!_.+-]*/[a-zA-Z0-9][a-zA-Z0-9!_.+-]*")

            fun fromOption(option: BrowserMediaOption): NamingEvidence? {
                val observation = option.unmergedPackageNameObservation()
                val disposition = observation.disposition.takeIf {
                    option.fromObservedResponse && it.length in 1..512 && it.none(Char::isISOControl) &&
                        it.substringBefore(';').trim().equals("attachment", ignoreCase = true)
                }
                val mime = observation.mimeHint.takeIf { it.length in 1..80 && it.none(Char::isISOControl) }
                    ?.substringBefore(';')?.trim()?.takeIf(mediaType::matches)
                return if (disposition == null && mime == null) null else NamingEvidence(disposition, mime)
            }
        }
    }

    /**
     * Use the same-page shelf snapshot, not the picker's URL-only merged choices.
     * Keep the header and MIME together from one usable option; never match
     * signed variants or a different page by a shortened URL.
     */
    fun capturedNames(
        page: String,
        options: List<BrowserMediaOption>,
    ): Map<String, NamingEvidence> {
        val names = mutableMapOf<String, NamingEvidence>()
        // Response reports take priority over page hints for name suggestions.
        // The native timestamp resolves newer reports within the same tier.
        options.asSequence().filter { it.page == page }
            .sortedWith(compareByDescending<BrowserMediaOption> { it.fromObservedResponse }.thenByDescending { it.receivedAt })
            .forEach { option ->
                if (option.url !in names) NamingEvidence.fromOption(option)?.let { names[option.url] = it }
            }
        return names
    }

    /** Scope the native declaration to the exact current page and signed variant URL. */
    fun capturedHlsPeaks(page: String, options: List<BrowserMediaOption>, now: Long): Map<String, Long> {
        val rates = mutableMapOf<String, Long?>()
        for (option in options) {
            if (option.page != page || option.format != "hls") continue
            val receipt = option.hlsPeakBandwidth?.takeIf {
                it.freshAt(now) && it.belongsTo(option.page, option.url, option.masterUrl)
            } ?: continue
            val peak = receipt.bitsPerSecond
            // Several manifests or observations can describe one variant; don't choose a conflicting value.
            if (!rates.containsKey(option.url)) rates[option.url] = peak
            else if (rates[option.url] != peak) rates[option.url] = null
        }
        return rates.mapNotNull { (url, peak) -> peak?.let { url to it } }.toMap()
    }

    /** The package preview, name/extension filters, and enqueue use one local suggestion. */
    fun fileName(candidate: Candidate): String? {
        val mime = when (candidate.format) {
            "hls" -> "application/vnd.apple.mpegurl"
            "dash" -> "application/dash+xml"
            else -> candidate.namingEvidence?.mime
        }
        val base = DownloadResourceIdentity.bestName(candidate.namingEvidence?.disposition, candidate.url, mime)
        // Renditions of one video must not all be suggested as the same
        // generic name ("download", "index"-like): carry the quality.
        val height = BrowserMediaRendition.height(candidate.quality)
            ?.takeIf { candidate.format in setOf("hls", "dash", "video") } ?: return base
        if (base == null) return "video-${height}p"
        if (base.contains("${height}p", ignoreCase = true)) return base
        val extension = base.substringAfterLast('.', "")
        return if (extension.length in 1..5 && extension.all(Char::isLetterOrDigit) &&
            base.length > extension.length + 1
        ) {
            base.dropLast(extension.length + 1) + "-${height}p." + extension
        } else {
            "$base-${height}p"
        }
    }

    fun enqueueFileName(candidate: Candidate): String = fileName(candidate) ?: "download"

    data class Review(
        val page: String,
        val candidates: List<Candidate>,
        val skipped: Int,
        val candidatesMayBeTruncated: Boolean = false,
    )

    /**
     * [sourcePages] are the frame pages the caller vouches belong to the
     * current document (the top page plus embedded-player iframes whose
     * candidates are already listed in Download Inteligente). A candidate
     * from any other page is still refused: detection in an iframe must
     * not become a way to package stale or foreign-page links. The review
     * itself stays bound to [currentPage] for context checks.
     */
    fun review(
        candidates: List<Candidate>,
        currentPage: String,
        eligible: Boolean,
        candidatesMayBeTruncated: Boolean = false,
        sourcePages: Set<String> = emptySet(),
    ): Review? {
        if (!eligible || currentPage.length !in 8..16_384) return null
        val page = runCatching { DownloadHttp.validateUrl(currentPage).toString() }.getOrNull() ?: return null
        val allowedPages = sourcePages + page
        val seen = mutableSetOf<String>()
        val accepted = candidates.filter { item ->
            if (item.url.length !in 8..16_384 || item.page !in allowedPages ||
                item.page.length !in 8..16_384 || item.observedCredential || !item.targetAllowed
            ) {
                return@filter false
            }
            val safe = runCatching {
                DownloadHttp.validateUrl(item.url)
                DownloadHttp.validateUrl(item.page)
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

    /**
     * Initial package selection. Independent items (files, audio,
     * subtitles, unknown quality) stay preselected as before, but the
     * renditions of one video preselect only the best quality from the
     * best-evidenced source: opening the package on a player page must
     * not queue 1080p + 720p + 480p, each from two sources. Every
     * candidate remains listed and can be marked manually.
     */
    fun preselectedUrls(candidates: List<Candidate>): Set<String> {
        val preselected = linkedSetOf<String>()
        val renditions = candidates.filter {
            BrowserMediaRendition.isRendition(it.format, it.quality)
        }
        candidates.filterNot { it in renditions }.forEach { preselected += it.url }
        if (renditions.isEmpty()) return preselected
        // Union renditions that share a master, a duplicate-source key or
        // a content stem, then keep one winner per connected group.
        val parent = IntArray(renditions.size) { it }
        fun find(index: Int): Int {
            var root = index
            while (parent[root] != root) root = parent[root]
            var current = index
            while (parent[current] != root) {
                val next = parent[current]
                parent[current] = root
                current = next
            }
            return root
        }
        val firstByKey = mutableMapOf<String, Int>()
        renditions.forEachIndexed { index, candidate ->
            BrowserMediaRendition.contentKeys(
                candidate.format, candidate.quality, candidate.separateAudio,
                candidate.url, candidate.masterUrl, candidate.mime.orEmpty(),
            ).forEach { key ->
                val first = firstByKey.putIfAbsent(key, index)
                if (first != null) parent[find(index)] = find(first)
            }
        }
        renditions.indices.groupBy(::find).values.forEach { group ->
            val winner = group.minWithOrNull(
                compareByDescending<Int> { BrowserMediaRendition.height(renditions[it].quality) ?: 0 }
                    .thenBy { renditions[it].separateAudio }
                    .thenByDescending {
                        BrowserMediaRendition.evidenceRank(
                            renditions[it].playerConfirmed,
                            renditions[it].captureEvidence?.source ==
                                BrowserCaptureSourceEvidence.Source.PAGE_REPORTED_RESPONSE,
                            "",
                            renditions[it].captureEvidence?.source,
                        )
                    }
                    .thenByDescending { renditions[it].knownBytes != null }
                    .thenBy { it },
            ) ?: return@forEach
            preselected += renditions[winner].url
        }
        return preselected
    }

    /** A successful local reread replaces this draft, never the actual downloads queue. */
    fun replaceWithLocalRead(previous: Review, candidates: List<Candidate>, finished: Boolean): Review =
        appendReviewed(Review(previous.page, emptyList(), skipped = 0, candidatesMayBeTruncated = !finished), candidates)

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
        ALL("Qualquer tamanho"), KNOWN("Tamanho informado"), UNKNOWN("Tamanho desconhecido");

        fun accepts(bytes: Long?) = when (this) {
            ALL -> true
            KNOWN -> bytes != null
            UNKNOWN -> bytes == null
        }
    }

    internal enum class SortOrder(val label: String) {
        DETECTED("Ordem de detecção"), NAME("Nome (A–Z)"), SIZE_DESCENDING("Maior tamanho primeiro");
    }

    fun visible(
        candidates: List<Candidate>,
        filter: Filter,
        nameQuery: String,
        sizeFilter: SizeFilter = SizeFilter.ALL,
        sortOrder: SortOrder = SortOrder.DETECTED,
        displayName: (Candidate) -> String? = ::fileName,
    ): List<Candidate> {
        val query = nameQuery.trim()
        val filtered = if (filter == Filter.ALL && sizeFilter == SizeFilter.ALL && query.isEmpty()) {
            candidates
        } else {
            candidates.filter { item ->
                filter.accepts(item.format) && sizeFilter.accepts(item.knownBytes) &&
                    (query.isEmpty() || displayName(item)?.contains(query, ignoreCase = true) == true)
            }
        }
        return when (sortOrder) {
            SortOrder.DETECTED -> filtered
            SortOrder.NAME -> filtered.sortedWith(compareBy(nullsLast(String.CASE_INSENSITIVE_ORDER), displayName))
            // Preserve the detection order for ties and put unreported sizes last.
            SortOrder.SIZE_DESCENDING -> filtered.sortedByDescending(Candidate::knownBytes)
        }
    }

    /** Invert only the visible rows; retain selections hidden by search, format or size. */
    /** Local projection of the filtered, sorted rows; never use it as the confirmation input. */
    fun selectedProjection(filtered: List<Candidate>, selectedUrls: Set<String>): List<Candidate> =
        if (selectedUrls.isEmpty()) emptyList() else filtered.filter { it.url in selectedUrls }

    fun invertVisible(selected: Set<String>, visible: List<Candidate>): Set<String> =
        selected.toMutableSet().apply {
            visible.forEach { if (!remove(it.url)) add(it.url) }
        }

    data class SelectionSummary(val knownBytes: java.math.BigInteger, val unknownSizes: Int,
        val estimatedBytes: java.math.BigInteger, val estimatedSizes: Int)

    fun summary(selection: List<Candidate>): SelectionSummary = SelectionSummary(
        knownBytes = totalBytes(selection, estimated = false),
        unknownSizes = selection.count { it.knownBytes == null },
        estimatedBytes = totalBytes(selection, estimated = true),
        estimatedSizes = selection.count { it.knownBytes != null && it.sizeEstimated },
    )

    private fun totalBytes(selection: List<Candidate>, estimated: Boolean): java.math.BigInteger =
        selection.asSequence().filter { it.sizeEstimated == estimated }.mapNotNull { it.knownBytes }
            .fold(java.math.BigInteger.ZERO) { total, bytes -> total + java.math.BigInteger.valueOf(bytes) }

    fun shouldReleaseQueue(action: Action, insertedCount: Int, contextCurrent: Boolean): Boolean =
        action == Action.DOWNLOAD_NOW && insertedCount > 0 && contextCurrent

    fun isCurrent(review: Review, page: String, profile: String, expectedProfile: String,
        epoch: Int, expectedEpoch: Int, resumed: Boolean, privateMode: Boolean): Boolean =
        resumed && !privateMode && page == review.page && profile == expectedProfile && epoch == expectedEpoch
}
