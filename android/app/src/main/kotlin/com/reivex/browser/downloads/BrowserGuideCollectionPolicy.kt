package com.reivex.browser.downloads

import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import java.net.URI
import java.util.Locale

/**
 * An in-memory draft of links explicitly read from previously active documents. A URL
 * here is a local anchor observation, not proof of public access, format or availability.
 * This policy cannot navigate, resolve DNS, probe a URL, read a session or enqueue.
 */
internal class BrowserGuideCollectionPolicy(private val elapsedMillis: () -> Long) {
    data class Audience(
        val profileId: String?,
        val profileAvailable: Boolean,
        val privateMode: Boolean,
        val resumed: Boolean,
    )

    /** Create a fresh token on each committed document, including a same-URL reload. */
    class DocumentToken

    data class Scope(
        val profileId: String,
        val tabId: String,
        val pageUrl: String,
        val documentToken: DocumentToken,
    )

    class Request internal constructor(internal val scope: Scope, internal val startedAt: Long)

    data class Candidate(
        val anchor: BrowserPackageLinkPaging.Link,
        val observedCredential: Boolean,
        val hidden: Boolean,
    )

    data class Link(val url: String, val format: String)
    data class Origin(val tabId: String, val host: String)
    data class Page(val origin: Origin, val linkCount: Int, val omittedCount: Int, val hasMoreAnchors: Boolean)
    data class Found(val link: Link, val origins: List<Origin>)
    data class Review(val pages: List<Page>, val links: List<Found>)

    sealed interface Publish {
        data class Stored(val page: Page) : Publish
        data object Capacity : Publish
        data object Stale : Publish
    }

    private data class Draft(val scope: Scope, val page: Page, val links: List<Link>, val storedAt: Long, val bytes: Int)

    private val drafts = LinkedHashMap<String, Draft>()
    private var pending: Request? = null
    private var lastTime: Long? = null

    @Synchronized
    fun begin(audience: Audience, active: Scope?, userGesture: Boolean): Request? {
        val now = currentTime(audience) ?: return null
        if (active == null || !userGesture || !supportsDocument(active)) return null
        return Request(active, now).also { pending = it }
    }

    @Synchronized
    fun publish(
        request: Request, audience: Audience, active: Scope?, candidates: List<Candidate>, hasMoreAnchors: Boolean,
    ): Publish {
        val now = currentTime(audience) ?: return Publish.Stale
        if (pending !== request) return Publish.Stale
        pending = null
        val expected = request.scope
        if (active == null || !sameDocument(expected, active) || !supportsDocument(active) ||
            now - request.startedAt >= REQUEST_TTL_MS || candidates.size > MAX_LINKS_PER_PAGE
        ) return Publish.Stale

        val source = requireNotNull(acceptedUrl(expected.pageUrl))
        val links = LinkedHashMap<String, Link>()
        for ((anchor, credential, hidden) in candidates) {
            if (credential || hidden) continue
            val target = acceptedUrl(anchor.url) ?: continue
            val format = directFormat(target.path) ?: continue
            if (format != anchor.format) continue
            links.putIfAbsent(anchor.url, Link(anchor.url, format))
        }
        val bytes = expected.pageUrl.toByteArray(Charsets.UTF_8).size +
            links.keys.sumOf { it.toByteArray(Charsets.UTF_8).size }
        val retainedBytes = drafts.values.sumOf(Draft::bytes) - (drafts[expected.tabId]?.bytes ?: 0)
        if ((expected.tabId !in drafts && drafts.size >= MAX_DRAFTS) || retainedBytes + bytes > MAX_DRAFT_BYTES) {
            return Publish.Capacity
        }
        val page = Page(Origin(expected.tabId, source.host.lowercase(Locale.ROOT)), links.size,
            candidates.size - links.size, hasMoreAnchors)
        drafts[expected.tabId] = Draft(expected, page, links.values.toList(), now, bytes)
        return Publish.Stored(page)
    }

    /** Supply every eligible open-tab scope, not only the overview's visible or selected tabs. */
    @Synchronized
    fun availablePages(audience: Audience, currentDocuments: List<Scope>): List<Page> =
        if (prune(audience, currentDocuments)) drafts.values.map(Draft::page) else emptyList()

    /**
     * A review can outlive a WebView but never an open tab or its recorded document identity.
     * Re-run with current scopes before each use; a returned value is not a persisted authority.
     */
    @Synchronized
    fun review(audience: Audience, currentDocuments: List<Scope>, selectedTabIds: List<String>): Review? {
        if (!prune(audience, currentDocuments) || selectedTabIds.size > MAX_DRAFTS ||
            selectedTabIds.any { !validTabId(it) } || selectedTabIds.toSet().size != selectedTabIds.size
        ) return null
        val selected = selectedTabIds.map { drafts[it] ?: return null }
        val unique = LinkedHashMap<Link, MutableList<Origin>>()
        for (draft in selected) for (link in draft.links) {
            unique.getOrPut(link) { mutableListOf() }.add(draft.page.origin)
        }
        return Review(selected.map(Draft::page), unique.map { (link, origins) -> Found(link, origins.toList()) })
    }

    @Synchronized
    fun invalidateTab(tabId: String) {
        if (pending?.scope?.tabId == tabId) pending = null
        drafts.remove(tabId)
    }

    @Synchronized
    fun cancel(request: Request) {
        if (pending === request) pending = null
    }

    @Synchronized
    fun cancelPending() {
        pending = null
    }

    @Synchronized
    fun clear() {
        pending = null
        drafts.clear()
    }

    private fun prune(audience: Audience, currentDocuments: List<Scope>): Boolean {
        currentTime(audience) ?: return false
        if (currentDocuments.size > MAX_OPEN_TABS ||
            currentDocuments.any { it.profileId != DEFAULT_BROWSER_PROFILE_ID || !validTabId(it.tabId) }
        ) return false
        val current = currentDocuments.associateBy(Scope::tabId)
        if (current.size != currentDocuments.size) return false
        drafts.entries.removeAll { (tabId, draft) ->
            current[tabId]?.let { !sameDocument(it, draft.scope) } != false
        }
        return true
    }

    private fun currentTime(audience: Audience): Long? {
        if (audience.profileId != DEFAULT_BROWSER_PROFILE_ID || audience.privateMode || !audience.profileAvailable) {
            clear()
            return null
        }
        if (!audience.resumed) {
            pending = null
            return null
        }
        val now = elapsedMillis()
        if (now < 0 || lastTime?.let { now < it } == true) {
            clear()
            lastTime = null
            return null
        }
        lastTime = now
        drafts.entries.removeAll { (_, draft) -> now - draft.storedAt >= DRAFT_TTL_MS }
        return now
    }

    fun supportsDocument(scope: Scope): Boolean = scope.profileId == DEFAULT_BROWSER_PROFILE_ID &&
        validTabId(scope.tabId) && acceptedUrl(scope.pageUrl) != null

    private fun sameDocument(a: Scope, b: Scope): Boolean =
        a.profileId == b.profileId && a.tabId == b.tabId && a.pageUrl == b.pageUrl &&
            a.documentToken === b.documentToken

    private fun acceptedUrl(raw: String): URI? {
        if (raw.length !in 8..MAX_URL_LENGTH || raw.any { it.category == CharCategory.FORMAT } ||
            !DetectedLinkExport.canExport(DetectedLinkExportCandidate(raw))
        ) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val path = uri.path.orEmpty()
        if (uri.port !in listOf(-1, 443) || '.' !in host || ':' in host || host.endsWith('.') ||
            host.all { it.isDigit() || it == '.' } || host.substringAfterLast('.').none(Char::isLetter) ||
            localHostSuffixes.any(host::endsWith) ||
            path.any { it.isISOControl() || it.category == CharCategory.FORMAT || it == '\\' } ||
            PlayerMediaCandidate.advertisementUrl(raw)
        ) return null
        return uri
    }

    private fun directFormat(path: String): String? {
        if (path.split('/').any { it == "." || it == ".." } || segmentName.containsMatchIn(path)) return null
        return when (path.substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "mp4", "mkv", "webm", "m4v", "mov" -> "video"
            "mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac" -> "audio"
            "pdf", "epub", "zip" -> "file"
            "vtt", "srt", "ass", "ssa", "ttml" -> "subtitle"
            else -> null
        }
    }

    companion object {
        const val MAX_DRAFTS = 8
        const val MAX_LINKS_PER_PAGE = 48
        // Bounds the exact retained URL payload, separately from draft and link counts.
        const val MAX_DRAFT_BYTES = 256 * 1024
        const val MAX_URL_LENGTH = 2_048
        const val DRAFT_TTL_MS = 10 * 60 * 1_000L
        private const val REQUEST_TTL_MS = 5_000L
        private const val MAX_OPEN_TABS = MAX_NORMAL_BROWSER_TABS

        private val localHostSuffixes = setOf(".localhost", ".local", ".lan", ".internal", ".home.arpa")
        private val segmentName = Regex("(?i)(?:^|[/_.-])(?:seg(?:ment)?|chunk|frag(?:ment)?|init)(?:[-_.]?\\d+)?(?=[/_.-]|$)")
        private val tabIdPattern = Regex("[A-Za-z0-9_-]{1,96}")

        private fun validTabId(value: String): Boolean = value.length <= 96 && tabIdPattern.matches(value)
    }
}
