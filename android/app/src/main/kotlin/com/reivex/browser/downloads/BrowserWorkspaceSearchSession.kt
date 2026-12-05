package com.reivex.browser.downloads

internal data class BrowserWorkspaceSearchSession(val profile: String) {
    fun isCurrent(activeProfile: String, selectedProfile: String?, privateMode: Boolean): Boolean =
        !privateMode && profile.isNotBlank() && profile == activeProfile && profile == selectedProfile

    fun search(
        query: String,
        tabs: List<WorkspaceTabSearchInput>,
        sources: Sources,
    ): List<Section> {
        if (sources.profile != profile) return emptyList()
        val results = BrowserWorkspaceSearch.search(
            query,
            boundedUnique(tabs, WorkspaceTabSearchInput::id).filter { webAddress(it.url) != null },
            links(sources.favorites),
            links(sources.recents),
            boundedUnique(sources.offlinePages, WorkspaceOfflineSearchInput::id),
            privateMode = false,
        ).groupBy(BrowserWorkspaceSearchResult::source)
        return BrowserWorkspaceSearchSource.entries.mapNotNull { source ->
            results[source]?.let { Section(source, it) }
        }
    }

    private fun links(entries: List<WorkspaceLinkSearchInput>) =
        entries.asSequence().take(BrowserWorkspaceSearch.MAX_SOURCE_ITEMS).mapNotNull { link ->
            webAddress(link.url)?.let { link.copy(url = it) }
        }.distinctBy(WorkspaceLinkSearchInput::url).toList()

    data class Sources(
        val profile: String,
        val favorites: List<WorkspaceLinkSearchInput>,
        val recents: List<WorkspaceLinkSearchInput>,
        val offlinePages: List<WorkspaceOfflineSearchInput>,
    )

    data class Section(val source: BrowserWorkspaceSearchSource, val results: List<BrowserWorkspaceSearchResult>)

    companion object {
        internal fun webAddress(url: String): String? =
            url.takeIf { it.length in 1..8192 }?.let(::validatedBrowserPage)

        private fun <T, K> boundedUnique(items: List<T>, key: (T) -> K): List<T> =
            items.asSequence().take(BrowserWorkspaceSearch.MAX_SOURCE_ITEMS).distinctBy(key).toList()
    }
}
