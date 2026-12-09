package com.reivex.browser.downloads

import java.net.URI

/** Transient display state for detected results. Never modifies the capture store or queue. */
internal class BrowserCaptureDismissals {
    /** Use an opaque identity belonging to the live WebView, not the WebView itself. */
    class Scope(
        val tabId: String,
        val profileId: String,
        val topPageUrl: String,
        val navigationEpoch: Long,
        val webViewIdentity: Any,
    )

    // These tokens deliberately expose no URLs or other context to UI callbacks or logs.
    class ScopeToken internal constructor()
    class UndoToken internal constructor()

    sealed interface HideResult {
        class Hidden(val undoToken: UndoToken) : HideResult
        data object StaleScope : HideResult
        data object Ineligible : HideResult
        data object AlreadyHidden : HideResult
        data object AtCapacity : HideResult
    }

    private class Binding(val scope: Scope, val token: ScopeToken)
    private class PendingUndo(val key: String, val token: UndoToken)
    private var binding: Binding? = null
    private var lastUndo: PendingUndo? = null
    private val hidden = HashSet<String>()

    /**
     * Call only with the authoritative current browser context, never a delayed callback's copy.
     * Bind null on teardown. Switching context discards all rows and issues a new activation
     * token, even if the old tab and exact page are revisited later.
     */
    @Synchronized
    fun bindScope(scope: Scope?): ScopeToken? {
        val current = binding
        if (scope != null && current != null && sameScope(current.scope, scope)) return current.token
        clearDismissals()
        binding = null
        if (scope == null || !validScope(scope)) return null
        return ScopeToken().also { binding = Binding(scope, it) }
    }

    /**
     * The caller must verify a current direct user gesture and that this exact URL is an eligible
     * known row of the scope before invoking. This does not make a URL eligible for downloading.
     */
    @Synchronized
    fun hide(scope: ScopeToken, url: String, userGesture: Boolean, eligibleSelection: Boolean): HideResult {
        if (binding?.token !== scope) return HideResult.StaleScope
        if (!userGesture || !eligibleSelection) return HideResult.Ineligible
        val key = rowKey(url) ?: return HideResult.Ineligible
        if (!validHttpUrl(key)) return HideResult.Ineligible
        if (key in hidden) return HideResult.AlreadyHidden
        if (hidden.size >= MAX_HIDDEN_ROWS) return HideResult.AtCapacity
        hidden.add(key)
        return HideResult.Hidden(UndoToken().also { lastUndo = PendingUndo(key, it) })
    }

    @Synchronized
    fun isHidden(scope: ScopeToken, url: String): Boolean =
        binding?.token === scope && hidden.isNotEmpty() && rowKey(url)?.let(hidden::contains) == true

    @Synchronized
    fun hiddenCount(scope: ScopeToken): Int = if (binding?.token === scope) hidden.size else 0

    /** One-shot; older actions cannot undo a newer hide, nor is there an undo stack. */
    @Synchronized
    fun undoLast(scope: ScopeToken, undo: UndoToken, userGesture: Boolean): Boolean {
        if (binding?.token !== scope || !userGesture) return false
        val pending = lastUndo?.takeIf { it.token === undo } ?: return false
        lastUndo = null
        return hidden.remove(pending.key)
    }

    /** Reveal dismissed rows in the current scope only; does not clear or rescan detections. */
    @Synchronized
    fun reset(scope: ScopeToken, userGesture: Boolean): Boolean {
        if (binding?.token !== scope || !userGesture || hidden.isEmpty()) return false
        clearDismissals()
        return true
    }

    private fun clearDismissals() {
        hidden.clear()
        lastUndo = null
    }

    private fun rowKey(url: String): String? = url.takeIf { it.length in 8..MAX_URL_LENGTH }?.substringBefore('#')

    private fun sameScope(a: Scope, b: Scope): Boolean = a.tabId == b.tabId && a.profileId == b.profileId &&
        a.topPageUrl == b.topPageUrl && a.navigationEpoch == b.navigationEpoch && a.webViewIdentity === b.webViewIdentity

    private fun validScope(scope: Scope): Boolean = validId(scope.tabId) && validId(scope.profileId) &&
        scope.navigationEpoch >= 0 && validHttpUrl(scope.topPageUrl)

    private fun validId(id: String): Boolean = id.length in 1..128 && id.isNotBlank() && id.none(Char::isISOControl)

    private fun validHttpUrl(value: String): Boolean {
        if (value.length !in 8..MAX_URL_LENGTH || value.any { it.isISOControl() || it.isWhitespace() }) return false
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        return !uri.isOpaque && (uri.scheme.equals("http", ignoreCase = true) ||
            uri.scheme.equals("https", ignoreCase = true)) && !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
            (uri.port == -1 || uri.port in 1..65535)
    }

    companion object {
        // Match package URL width and limit retained references; do not silently unhide old rows.
        const val MAX_HIDDEN_ROWS = 128
        private const val MAX_URL_LENGTH = 16_384
    }
}
