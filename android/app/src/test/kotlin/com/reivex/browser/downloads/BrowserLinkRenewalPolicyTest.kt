package com.reivex.browser.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserLinkRenewalPolicyTest {
    @Test fun onlyRowsBetweenAttemptsCanBeReused() {
        assertTrue(BrowserLinkRenewalPolicy.canReplace("PAUSED"))
        assertTrue(BrowserLinkRenewalPolicy.canReplace("ERROR"))
        // WAITING is between attempts: a dead link can be replaced without
        // pausing first; the store revalidates before swapping the source.
        assertTrue(BrowserLinkRenewalPolicy.canReplace("WAITING"))
        listOf("QUEUED", "DOWNLOADING", "VERIFYING", "SAVING", "COMPLETE", "CORRUPT", "CANCELLED", "")
            .forEach { assertFalse(it, BrowserLinkRenewalPolicy.canReplace(it)) }
    }

    @Test fun aStaleChoiceCannotOverwriteAnUpdatedTask() {
        assertTrue(BrowserLinkRenewalPolicy.hasSameSourceAndGeneration("a", 12, "a", 12))
        assertFalse(BrowserLinkRenewalPolicy.hasSameSourceAndGeneration("b", 12, "a", 12))
        assertFalse(BrowserLinkRenewalPolicy.hasSameSourceAndGeneration("a", 13, "a", 12))
    }
}
