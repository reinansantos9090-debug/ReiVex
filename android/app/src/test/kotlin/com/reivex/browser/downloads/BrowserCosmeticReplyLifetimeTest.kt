package com.reivex.browser.downloads

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserCosmeticReplyLifetimeTest {
    @Test
    fun pendingReplyCannotCrossMainDocumentNavigationOrReload() = runBlocking {
        val lifetime = BrowserCosmeticReplyLifetime(this)
        val entered = CompletableDeferred<Unit>()
        val delayedRules = CompletableDeferred<String>()
        val sent = mutableListOf<String>()
        try {
            val stale = checkNotNull(lifetime.request(resolve = {
                entered.complete(Unit)
                // A rules lookup can finish after cancellation was requested.
                withContext(NonCancellable) { delayedRules.await() }
            }, reply = { sent.add(it) }))
            entered.await()
            lifetime.onPageStarted()
            delayedRules.complete("old-document")
            stale.join()
            assertTrue(stale.isCancelled)
            checkNotNull(lifetime.request({ "new-document" }, { sent.add(it) })).join()
            assertEquals(listOf("new-document"), sent)
        } finally {
            delayedRules.cancel()
            lifetime.close()
        }
    }

    @Test
    fun closingOneViewPreventsLateRepliesWithoutChangingAnotherView() = runBlocking {
        val closing = BrowserCosmeticReplyLifetime(this)
        val stillOpen = BrowserCosmeticReplyLifetime(this)
        val started = CompletableDeferred<Unit>()
        val rules = CompletableDeferred<String>()
        val sent = mutableListOf<String>()
        try {
            val retired = checkNotNull(closing.request({
                started.complete(Unit)
                withContext(NonCancellable) { rules.await() }
            }, { sent.add(it) }))
            started.await()
            closing.close()
            closing.close()
            assertNull(closing.request({ error("Closed view made a lookup") }, { error("Closed view received a reply") }))
            rules.complete("closed-view")
            retired.join()
            assertTrue(retired.isCancelled)
            checkNotNull(stillOpen.request({ "live-view" }, { sent.add(it) })).join()
            assertEquals(listOf("live-view"), sent)
        } finally {
            rules.cancel()
            closing.close()
            stillOpen.close()
        }
    }
}
