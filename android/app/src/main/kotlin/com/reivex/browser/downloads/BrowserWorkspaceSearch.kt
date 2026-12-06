package com.reivex.browser.downloads

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale

/** Minimal normal-profile snapshots. These intentionally contain no headers or profile identifiers. */
internal data class WorkspaceTabSearchInput(val id: String, val title: String, val url: String)
internal data class WorkspaceLinkSearchInput(val title: String, val url: String)
internal data class WorkspaceOfflineSearchInput(val id: String, val title: String, val site: String)

/** Typed actions keep equal URLs in different stores distinct and offline pages local. */
internal sealed interface BrowserWorkspaceSearchTarget {
    val stableKey: String

    data class ExistingTab(val tabId: String) : BrowserWorkspaceSearchTarget {
        override val stableKey: String get() = "tab:$tabId"
    }

    data class Favorite(val url: String) : BrowserWorkspaceSearchTarget {
        override val stableKey: String get() = "favorite:$url"
    }

    data class Recent(val url: String) : BrowserWorkspaceSearchTarget {
        override val stableKey: String get() = "recent:$url"
    }

    data class OfflinePage(val pageId: String) : BrowserWorkspaceSearchTarget {
        override val stableKey: String get() = "offline:$pageId"
    }
}

internal enum class BrowserWorkspaceSearchSource(val label: String) {
    TAB("Guia aberta"),
    FAVORITE("Favorito"),
    RECENT("Recente"),
    OFFLINE("Salvo offline"),
}

internal data class BrowserWorkspaceSearchResult(
    val target: BrowserWorkspaceSearchTarget,
    val source: BrowserWorkspaceSearchSource,
    val title: String,
    /** Safe host/path label only. Query parameters, fragments and userinfo are never displayed or searched. */
    val address: String,
)

internal object BrowserWorkspaceSearch {
    const val MAX_QUERY_CHARACTERS = 120
    const val MAX_RESULTS = 40
    const val MAX_SOURCE_ITEMS = 500
    private const val MAX_TITLE_CHARACTERS = 512
    private const val MAX_ADDRESS_CHARACTERS = 2_048

    fun search(
        query: String,
        tabs: List<WorkspaceTabSearchInput>,
        favorites: List<WorkspaceLinkSearchInput>,
        recents: List<WorkspaceLinkSearchInput>,
        offlinePages: List<WorkspaceOfflineSearchInput>,
        privateMode: Boolean,
    ): List<BrowserWorkspaceSearchResult> {
        if (privateMode) return emptyList()
        val terms = normalize(query.take(MAX_QUERY_CHARACTERS)).split(WHITESPACE).filter(String::isNotBlank)
        if (terms.isEmpty()) return emptyList()

        val bySource = BrowserWorkspaceSearchSource.entries.associateWith {
            ArrayList<BrowserWorkspaceSearchResult>()
        }
        fun add(
            target: BrowserWorkspaceSearchTarget,
            source: BrowserWorkspaceSearchSource,
            title: String,
            rawAddress: String,
        ) {
            val bucket = bySource.getValue(source)
            if (bucket.size >= MAX_RESULTS) return
            val safeTitle = title.take(MAX_TITLE_CHARACTERS).ifBlank { "Página" }
            val address = addressParts(rawAddress).take(MAX_ADDRESS_CHARACTERS)
            val searchable = normalize("$safeTitle $address")
            if (terms.all(searchable::contains)) {
                bucket += BrowserWorkspaceSearchResult(target, source, safeTitle, address)
            }
        }

        tabs.take(MAX_SOURCE_ITEMS).forEach { tab ->
            if (tab.id.isNotBlank()) add(
                BrowserWorkspaceSearchTarget.ExistingTab(tab.id), BrowserWorkspaceSearchSource.TAB,
                tab.title, tab.url,
            )
        }
        favorites.take(MAX_SOURCE_ITEMS).forEach { link ->
            if (link.url.isNotBlank()) add(
                BrowserWorkspaceSearchTarget.Favorite(link.url), BrowserWorkspaceSearchSource.FAVORITE,
                link.title, link.url,
            )
        }
        recents.take(MAX_SOURCE_ITEMS).forEach { link ->
            if (link.url.isNotBlank()) add(
                BrowserWorkspaceSearchTarget.Recent(link.url), BrowserWorkspaceSearchSource.RECENT,
                link.title, link.url,
            )
        }
        offlinePages.take(MAX_SOURCE_ITEMS).forEach { page ->
            if (page.id.isNotBlank()) add(
                BrowserWorkspaceSearchTarget.OfflinePage(page.id), BrowserWorkspaceSearchSource.OFFLINE,
                page.title, page.site,
            )
        }
        val results = ArrayList<BrowserWorkspaceSearchResult>(MAX_RESULTS)
        for (index in 0 until MAX_RESULTS) {
            for (source in BrowserWorkspaceSearchSource.entries) {
                bySource.getValue(source).getOrNull(index)?.let(results::add)
                if (results.size == MAX_RESULTS) return results
            }
        }
        return results
    }

    private fun addressParts(value: String): String {
        if (value.isBlank()) return ""
        val uri = runCatching { URI(value.take(MAX_ADDRESS_CHARACTERS)) }.getOrNull()
        val host = uri?.host?.takeIf(String::isNotBlank)
        val path = uri?.rawPath.orEmpty().take(MAX_ADDRESS_CHARACTERS)
        if (host != null) return "$host ${decodePath(path)}".trim()
        // OfflinePage.site is currently only the saved host; accept that host-shaped value as-is.
        if (!value.any { it == '@' || it == '/' || it == '\\' || it == '?' || it == '#' || it.isISOControl() } &&
            (':' !in value || value.startsWith("[") && value.endsWith("]"))) {
            return value.take(MAX_ADDRESS_CHARACTERS)
        }
        return ""
    }

    private fun decodePath(path: String): String = runCatching {
        URLDecoder.decode(path.replace("+", "%2B"), StandardCharsets.UTF_8.name())
    }.getOrDefault(path)

    private fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD)
        .filterNot { Character.getType(it) in MARK_CATEGORIES }
        .lowercase(Locale.ROOT)
        .trim()

    private val WHITESPACE = Regex("\\s+")
    private val MARK_CATEGORIES = setOf(
        Character.NON_SPACING_MARK.toInt(),
        Character.COMBINING_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt(),
    )
}
