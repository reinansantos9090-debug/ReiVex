package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserHttpsFirstConfirmationTest {
    private fun scope(view: Any = Any(), tab: String = "tab", profile: String = "p", epoch: Int = 4) =
        BrowserHttpsFirstConfirmation.Scope(view, tab, profile, epoch)

    @Test fun approvalIsScopedAndConsumedByCallbackAtMostOnce() {
        val state = BrowserHttpsFirstConfirmation()
        val view = Any()
        val current = scope(view)
        val pending = state.requestRedirectConfirmation(
            "http://target.example/path", current, 100,
        )!!
        assertEquals("http://target.example/path", state.approve(pending, current, 101))
        assertTrue(
            state.consumeCallback(
                "http://target.example/path", "GET", true, current, 102,
            ),
        )
        assertFalse(
            state.consumeCallback(
                "http://target.example/path", "GET", true, current, 103,
            ),
        )
    }

    @Test fun changedWebViewTabProfileOrEpochInvalidatesApproval() {
        val wrongScopes = listOf(
            scope(Any(), "tab", "p", 4),
            scope(Any(), "other-tab", "p", 4),
            scope(Any(), "tab", "other-profile", 4),
            scope(Any(), "tab", "p", 5),
        )
        wrongScopes.forEach { changed ->
            val state = BrowserHttpsFirstConfirmation()
            val originalView = Any()
            val original = scope(originalView)
            val pending = state.requestRedirectConfirmation(
                "http://target.example/", original, 10,
            )!!
            assertNull(state.approve(pending, changed, 11))
        }
    }

    @Test fun approvedDirectLoadIsConsumedAtPageStartWithoutCallback() {
        val state = BrowserHttpsFirstConfirmation()
        val view = Any()
        val original = scope(view, epoch = 4)
        val pending = state.requestRedirectConfirmation(
            "http://target.example/", original, 10,
        )!!
        assertEquals("http://target.example/", state.approve(pending, original, 11))

        state.onPageStarted(
            "http://target.example/",
            scope(view, epoch = 5),
            12,
        )
        assertFalse(
            state.consumeCallback(
                "http://target.example/", "GET", true, original, 13,
            ),
        )
    }

    @Test fun postWrongTargetExpiredAndClearedApprovalsFail() {
        val state = BrowserHttpsFirstConfirmation(lifetimeMs = 30)
        val current = scope()
        val pending = state.requestRedirectConfirmation(
            "http://target.example/", current, 10,
        )!!
        assertEquals("http://target.example/", state.approve(pending, current, 11))
        assertFalse(state.consumeCallback("http://target.example/", "POST", true, current, 12))

        val expired = BrowserHttpsFirstConfirmation(lifetimeMs = 30)
        val expiredPending = expired.requestRedirectConfirmation(
            "http://target.example/", current, 10,
        )!!
        assertNull(expired.approve(expiredPending, current, 40))

        val cleared = BrowserHttpsFirstConfirmation()
        val clearedPending = cleared.requestRedirectConfirmation(
            "http://target.example/", current, 10,
        )!!
        cleared.clear()
        assertNull(cleared.approve(clearedPending, current, 11))
        assertFalse(cleared.consumeCallback("http://target.example/", "GET", true, current, 12))
    }
}
