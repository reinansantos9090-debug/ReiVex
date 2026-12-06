package com.reivex.browser.downloads

/**
 * Single anticipated document, armed only before an explicit native load. The two WebView
 * signals can arrive in either order; both must agree. URL equality alone is never a grant.
 */
internal class GeneratedBlobNavigationGate(
    private val target: String,
    private val epoch: Long,
) {
    internal class Commit private constructor() {
        companion object { fun create() = Commit() }
    }

    private var navigation: Any? = null
    private var completed = false
    private var startedPage = false
    private var invalid = false
    private val commit = Commit.create()

    fun navigationStarted(identity: Any, url: String, directAppLoad: Boolean): Boolean {
        if (invalid || navigation != null || url != target || !directAppLoad) return revoke()
        navigation = identity
        return true
    }

    fun pageStarted(url: String, currentEpoch: Long): Boolean {
        if (invalid || startedPage || url != target || currentEpoch != epoch) return revoke()
        startedPage = true
        return true
    }

    fun navigationCompleted(identity: Any, url: String, committedSuccess: Boolean): Boolean {
        if (invalid || completed || navigation !== identity || url != target || !committedSuccess) return revoke()
        completed = true
        return true
    }

    fun committed(url: String, currentEpoch: Long): Commit? =
        commit.takeIf { !invalid && startedPage && completed && url == target && currentEpoch == epoch }

    fun revoke(): Boolean {
        invalid = true
        return false
    }
}
