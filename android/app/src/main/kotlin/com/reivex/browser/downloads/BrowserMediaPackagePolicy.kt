package com.reivex.browser.downloads

internal object BrowserMediaPackagePolicy {
    const val MAX_ITEMS = 5
    private const val MAX_REVIEW_CANDIDATES = 96
    const val MAX_KNOWN_BYTES = 8L * 1024 * 1024 * 1024

    data class Candidate(
        val url: String,
        val page: String,
        val format: String,
        val knownBytes: Long? = null,
        val observedCredential: Boolean = false,
        val targetAllowed: Boolean = true,
    )

    data class Review(val page: String, val candidates: List<Candidate>, val skipped: Int)

    fun review(candidates: List<Candidate>, currentPage: String, eligible: Boolean): Review? {
        if (!eligible || candidates.isEmpty() || currentPage.length !in 8..16_384) return null
        val page = runCatching { DownloadHttp.validateUrl(currentPage).toString() }.getOrNull() ?: return null
        val seen = mutableSetOf<String>()
        val reviewed = candidates.take(MAX_REVIEW_CANDIDATES)
        val accepted = reviewed.filter { item ->
            if (item.url.length !in 8..16_384 || item.page != page || item.observedCredential || !item.targetAllowed) {
                return@filter false
            }
            val safe = runCatching {
                DownloadHttp.validateUrl(item.url)
            }.isSuccess && item.format in setOf("video", "audio", "hls", "dash", "file", "subtitle") &&
                item.knownBytes?.let { it !in 1..MAX_KNOWN_BYTES } != true
            safe && seen.add(item.url.substringBefore('#'))
        }
        return Review(page, accepted, candidates.size - accepted.size)
    }

    fun selected(review: Review, selectedUrls: Set<String>): List<Candidate>? {
        if (selectedUrls.isEmpty() || selectedUrls.size > MAX_ITEMS) return null
        val result = review.candidates.filter { it.url in selectedUrls }
        return result.takeIf { it.size == selectedUrls.size && it.sumOf { candidate -> candidate.knownBytes ?: 0L } <= MAX_KNOWN_BYTES }
    }

    fun isCurrent(review: Review, page: String, profile: String, expectedProfile: String,
        epoch: Int, expectedEpoch: Int, resumed: Boolean, privateMode: Boolean): Boolean =
        resumed && !privateMode && page == review.page && profile == expectedProfile && epoch == expectedEpoch
}
