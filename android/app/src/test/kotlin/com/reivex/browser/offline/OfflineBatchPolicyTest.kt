package com.reivex.browser.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineBatchPolicyTest {
    private val url = "https://example.org/article"
    private val tab = OfflineBatchPolicy.Tab("one", "Article", url, committed = true, sensitive = false)

    @Test fun reviewRequiresCommittedNormalTabsWithoutSensitiveSources() {
        val rejected = listOf(
            tab.copy(id = "loading", committed = false),
            tab.copy(id = "header", sensitive = true),
            tab.copy(id = "query", url = "$url?private=yes"),
            tab.copy(id = "fragment", url = "$url#section"),
            tab.copy(id = "auth", url = "https://example.org/login"),
            tab.copy(id = "lan", url = "https://192.168.1.1/article"),
            tab.copy(id = "userinfo", url = "https://user@example.org/article"),
            tab.copy(id = "nonExact", url = "https://example.org/a/../article"),
        )
        assertEquals(listOf("one"), OfflineBatchPolicy.eligible(listOf(tab) + rejected, true).map { it.tabId })
        assertTrue(OfflineBatchPolicy.eligible(listOf(tab), false).isEmpty())
        assertTrue(OfflineBatchPolicy.eligible(listOf(tab, tab), true).isEmpty())
    }

    @Test fun confirmationHasNoImplicitSelectionAndRevalidatesTabAndProfile() {
        val tabs = listOf(tab, tab.copy(id = "two"), tab.copy(id = "three"), tab.copy(id = "four"))
        val review = OfflineBatchPolicy.eligible(tabs, true)
        assertNull(OfflineBatchPolicy.confirm("profile", review, emptySet()))
        assertNull(OfflineBatchPolicy.confirm("profile", review, setOf("one", "two", "three", "four")))
        assertNull(OfflineBatchPolicy.confirm("profile", review, setOf("closed")))
        val plan = requireNotNull(OfflineBatchPolicy.confirm("profile", review, setOf("one", "three")))
        assertEquals(listOf("one", "three"), plan.entries.map { it.tabId })
        val entry = plan.entries.first()
        assertTrue(OfflineBatchPolicy.stillOpen(plan, entry, "profile", review))
        assertFalse(OfflineBatchPolicy.stillOpen(plan, entry, "other", review))
        assertFalse(OfflineBatchPolicy.stillOpen(plan, entry, "profile", review.drop(1)))
        val changed = OfflineBatchPolicy.eligible(listOf(tab.copy(url = "$url/changed")), true)
        assertFalse(OfflineBatchPolicy.stillOpen(plan, entry, "profile", changed))
    }

    @Test fun archiveRequiresOneCommittedFinishedDocumentAndCancellationIsPermanent() {
        val document = OfflineBatchDocument(url)
        assertTrue(document.start(url))
        document.finish(url)
        assertNull(document.captureEpoch(url))
        document.commit(url)
        assertEquals(1, document.captureEpoch(url))
        assertNull(document.captureEpoch("$url#different"))
        document.invalidate()
        document.commit(url)
        document.finish(url)
        assertNull(document.captureEpoch(url))
    }

    @Test fun repeatedStartOrRedirectRejectsTheCaptureEvenWhenOriginalUrlReturns() {
        for (next in listOf(url, "$url/redirect")) {
            val document = OfflineBatchDocument(url)
            assertTrue(document.start(url))
            document.commit(url)
            document.finish(url)
            assertFalse(document.start(next))
            assertNull(document.captureEpoch(url))
        }
    }
}
