package com.reivex.browser.offline

import java.net.URI

internal object OfflineBatchPolicy {
    const val MAX_SELECTION = 3
    private const val MAX_OPEN_TABS = 24

    data class Tab(
        val id: String,
        val title: String,
        val url: String,
        val committed: Boolean,
        val sensitive: Boolean,
    )

    data class Entry(val tabId: String, val title: String, val url: String)
    data class Plan(val profile: String, val entries: List<Entry>)

    fun eligible(tabs: List<Tab>, normalProfile: Boolean): List<Entry> {
        if (!normalProfile || tabs.size > MAX_OPEN_TABS || tabs.map(Tab::id).toSet().size != tabs.size) {
            return emptyList()
        }
        return tabs.mapNotNull(::eligible)
    }

    private fun eligible(tab: Tab): Entry? {
        if (!tab.committed || tab.sensitive || tab.id.isBlank()) return null
        val source = OfflinePageVersionPolicy.validatedSourceUrl(tab.url) ?: return null
        // Only reopen the actual address shown in review. Do not remove query data or rewrite a path.
        if (source != tab.url) return null
        val host = URI(source).host ?: return null
        if ('.' !in host || ':' in host || host.endsWith('.') || host.all { it.isDigit() || it == '.' } ||
            host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal") ||
            host.endsWith(".lan") || host.endsWith(".home.arpa")
        ) return null
        val title = tab.title.take(160).filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }
            .ifBlank { host }
        return Entry(tab.id, title, source)
    }

    fun confirm(profile: String, reviewed: List<Entry>, selected: Set<String>): Plan? {
        if (profile.isBlank() || selected.size !in 1..MAX_SELECTION ||
            reviewed.size > MAX_OPEN_TABS || reviewed.map(Entry::tabId).toSet().size != reviewed.size
        ) return null
        val entries = reviewed.filter { it.tabId in selected }
        return if (entries.size == selected.size) Plan(profile, entries) else null
    }

    fun stillOpen(plan: Plan, entry: Entry, currentProfile: String?, eligibleTabs: List<Entry>): Boolean =
        currentProfile == plan.profile && entry in plan.entries &&
            eligibleTabs.any { it.tabId == entry.tabId && it.url == entry.url }
}

/** One intentional top-level navigation in a fresh WebView. The first start supplies its epoch. */
internal class OfflineBatchDocument(private val url: String) {
    private var epoch = 0
    private var committedEpoch = 0
    private var finishedEpoch = 0
    private var invalid = false

    fun start(loadedUrl: String): Boolean {
        if (invalid || epoch != 0 || loadedUrl != url) {
            invalidate()
            return false
        }
        epoch++
        return true
    }

    fun commit(loadedUrl: String) {
        if (!invalid && epoch != 0 && loadedUrl == url) committedEpoch = epoch
    }

    fun finish(loadedUrl: String) {
        if (!invalid && epoch != 0 && loadedUrl == url) finishedEpoch = epoch
    }

    fun captureEpoch(loadedUrl: String?): Int? =
        epoch.takeIf { !invalid && it != 0 && committedEpoch == it && finishedEpoch == it && loadedUrl == url }

    fun invalidate() { invalid = true }
}
