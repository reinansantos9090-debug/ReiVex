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

    fun visible(
        candidates: List<Candidate>,
        filter: Filter,
        nameQuery: String,
        displayName: (Candidate) -> String? = { DownloadResourceIdentity.bestName(null, it.url, null) },
    ): List<Candidate> {
        val query = nameQuery.trim()
        return candidates.filter { item ->
            filter.accepts(item.format) && (query.isEmpty() ||
                displayName(item)?.contains(query, ignoreCase = true) == true)
        }
    }

    /** Invert only visible rows; retain selections hidden by search or a format filter. */
    fun invertVisible(selected: Set<String>, visible: List<Candidate>): Set<String> =
        selected.toMutableSet().apply {
            visible.forEach { if (!remove(it.url)) add(it.url) }
        }

    data class SelectionSummary(val knownBytes: java.math.BigInteger, val unknownSizes: Int)

    fun summary(selection: List<Candidate>): SelectionSummary = SelectionSummary(
        knownBytes = selection.mapNotNull { it.knownBytes }.fold(java.math.BigInteger.ZERO) { total, bytes ->
            total + java.math.BigInteger.valueOf(bytes)
        },
        unknownSizes = selection.count { it.knownBytes == null },
    )

    fun shouldReleaseQueue(action: Action, insertedCount: Int, contextCurrent: Boolean): Boolean =
        action == Action.DOWNLOAD_NOW && insertedCount > 0 && contextCurrent

    fun isCurrent(review: Review, page: String, profile: String, expectedProfile: String,
        epoch: Int, expectedEpoch: Int, resumed: Boolean, privateMode: Boolean): Boolean =
        resumed && !privateMode && page == review.page && profile == expectedProfile && epoch == expectedEpoch
}
