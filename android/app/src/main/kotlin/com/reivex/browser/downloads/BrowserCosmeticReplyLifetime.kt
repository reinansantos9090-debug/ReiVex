package com.reivex.browser.downloads

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Owns pending cosmetic replies for one WebView. WebView callbacks and this scope
 * are confined to the UI thread; only rule resolution may switch dispatchers.
 */
internal class BrowserCosmeticReplyLifetime(scope: CoroutineScope) {
    private val lifetime = SupervisorJob(scope.coroutineContext[Job])
    private val replies = CoroutineScope(scope.coroutineContext + lifetime)
    private var document = Any()

    fun onPageStarted() {
        document = Any()
        lifetime.cancelChildren()
    }

    fun close() {
        lifetime.cancel()
    }

    fun request(resolve: suspend () -> String, reply: (String) -> Unit): Job? {
        if (!lifetime.isActive) return null
        val owner = document
        return replies.launch {
            val payload = resolve()
            // IO may finish after a navigation (including a reload of the same URL),
            // after a renderer exit, or after the owning view was disposed.
            if (isActive && owner === document) reply(payload)
        }
    }
}
