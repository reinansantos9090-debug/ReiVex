package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserTabOpenPolicyTest {
    private val context = BrowserTabOpenContext("selected", "normal-a", 7, listOf("selected", "other"))

    @Test fun explicitlyDefersAddressWithoutChangingCurrentContext() {
        val address = "https://example.org/article?view=full"
        val plan = BrowserTabOpenPolicy.backgroundLink(address, context, false, true)!!
        assertEquals(context, plan.context)
        assertEquals(address, BrowserTabOpenPolicy.resolve(plan, context, false, true))
    }

    @Test fun rejectsNonWebCredentialedPrivateAndNonGestureActions() {
        listOf("javascript:alert(1)", "file:///tmp/file", "https://user:secret@example.org/page", "https:///page")
            .forEach { assertNull(BrowserTabOpenPolicy.backgroundLink(it, context, false, true)) }
        assertNull(BrowserTabOpenPolicy.backgroundLink("https://example.org", context, true, true))
        assertNull(BrowserTabOpenPolicy.backgroundLink("https://example.org", context, false, false))
    }

    @Test fun rejectsStaleTabProfileEpochAndTabOrdering() {
        val plan = BrowserTabOpenPolicy.backgroundLink("https://example.org", context, false, true)!!
        listOf(context.copy(activeTabId = "other"), context.copy(profileId = "normal-b"),
            context.copy(navigationEpoch = 8), context.copy(tabIds = context.tabIds.reversed())).forEach {
            assertNull(BrowserTabOpenPolicy.resolve(plan, it, false, true))
        }
        assertNull(BrowserTabOpenPolicy.resolve(plan, context, true, true))
    }

    @Test fun enforcesCapacityAndRejectsMissingOrDuplicatedActiveIds() {
        val full = listOf("selected") + List(MAX_NORMAL_BROWSER_TABS - 1) { "tab-$it" }
        listOf(full, listOf("other"), listOf("selected", "selected")).forEach {
            assertNull(BrowserTabOpenPolicy.backgroundLink("https://example.org", context.copy(tabIds = it), false, true))
        }
    }
}
