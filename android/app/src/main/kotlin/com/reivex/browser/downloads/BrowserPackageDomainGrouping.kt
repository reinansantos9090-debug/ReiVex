package com.reivex.browser.downloads

/** Presentation only. The result retains the original rows and their exact URL keys. */
internal object BrowserPackageDomainGrouping {
    data class Group(
        val host: String?,
        val candidates: List<BrowserMediaPackagePolicy.Candidate>,
    ) {
        // A non-URL prefix keeps LazyColumn header keys disjoint from HTTPS/HTTP item keys.
        val headerKey: String get() = "package-domain-header:" + (host ?: "")
    }

    /** Hosts appear in first-visible-row order; the selected sort remains intact inside each group. */
    fun group(orderedVisible: List<BrowserMediaPackagePolicy.Candidate>): List<Group> =
        orderedVisible.groupBy { BrowserPackageAdvancedFilters.host(it.url) }
            .map { (host, candidates) -> Group(host, candidates) }
}
