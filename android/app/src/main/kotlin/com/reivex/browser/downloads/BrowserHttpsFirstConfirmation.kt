package com.reivex.browser.downloads

/**
 * Estado efêmero de autorização. A identidade do WebView é comparada por
 * referência; a concessão também está vinculada à guia, perfil e época.
 */
internal class BrowserHttpsFirstConfirmation(
    private val lifetimeMs: Long = 30_000L,
) {
    data class Scope(
        val webView: Any,
        val tabId: String,
        val profileId: String,
        val navigationEpoch: Int,
    )

    class Pending internal constructor(
        val url: String,
        internal val scope: Scope,
        internal val createdAtMs: Long,
        internal val nonce: Long,
    )

    private data class Grant(
        val url: String,
        val scope: Scope,
        val expiresAtMs: Long,
    )

    private var pending: Pending? = null
    private var grant: Grant? = null
    private var nextNonce = 0L

    @Synchronized
    fun requestRedirectConfirmation(
        url: String,
        scope: Scope,
        nowMs: Long,
    ): Pending? {
        grant = null
        if (!BrowserHttpsFirstPolicy.isValidHttpUrl(url) ||
            scope.tabId.isBlank() || scope.profileId.isBlank() ||
            nowMs < 0 || lifetimeMs <= 0 || nowMs > Long.MAX_VALUE - lifetimeMs
        ) {
            pending = null
            return null
        }
        return Pending(url, scope, nowMs, ++nextNonce).also { pending = it }
    }

    /** Chamado somente pelo botão de confirmação apresentado ao usuário. */
    @Synchronized
    fun approve(
        request: Pending,
        currentScope: Scope,
        nowMs: Long,
    ): String? {
        val active = pending
        pending = null
        if (active == null || active.nonce != request.nonce ||
            !sameScope(active.scope, request.scope) ||
            !sameScope(active.scope, currentScope) ||
            nowMs < active.createdAtMs ||
            nowMs >= active.createdAtMs + lifetimeMs
        ) return null

        grant = Grant(active.url, active.scope, active.createdAtMs + lifetimeMs)
        return active.url
    }

    /**
     * Se o WebView chamar shouldOverrideUrlLoading para o loadUrl aprovado,
     * consome a concessão ali. Caso não chame, onPageStarted a consome.
     */
    @Synchronized
    fun consumeCallback(
        url: String,
        method: String,
        isMainFrame: Boolean,
        currentScope: Scope,
        nowMs: Long,
    ): Boolean {
        val active = grant ?: return false
        if (!isMainFrame || !method.equals("GET", ignoreCase = true) ||
            url != active.url || !sameScope(active.scope, currentScope) ||
            nowMs < 0 || nowMs >= active.expiresAtMs
        ) {
            grant = null
            return false
        }
        grant = null
        return true
    }

    /**
     * Deve ser chamado após incrementar a época em onPageStarted. Este caminho
     * evita depender de shouldOverrideUrlLoading para loadUrl explícito.
     */
    @Synchronized
    fun onPageStarted(url: String, newScope: Scope, nowMs: Long) {
        pending = null
        val active = grant ?: return
        grant = null
        val expectedEpoch = active.scope.navigationEpoch + 1
        if (url == active.url &&
            active.scope.webView === newScope.webView &&
            active.scope.tabId == newScope.tabId &&
            active.scope.profileId == newScope.profileId &&
            expectedEpoch == newScope.navigationEpoch &&
            nowMs >= 0 && nowMs < active.expiresAtMs
        ) {
            // A navegação HTTP aprovada já começou; a concessão foi consumida.
            return
        }
    }

    @Synchronized
    fun clear() {
        pending = null
        grant = null
    }

    private fun sameScope(a: Scope, b: Scope): Boolean =
        a.webView === b.webView &&
            a.tabId == b.tabId &&
            a.profileId == b.profileId &&
            a.navigationEpoch == b.navigationEpoch
}
