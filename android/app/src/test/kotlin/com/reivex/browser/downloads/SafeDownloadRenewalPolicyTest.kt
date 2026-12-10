package com.reivex.browser.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeDownloadRenewalPolicyTest {
    @Test fun canHoldPrefixForLaterVerificationOnlyWithinSameAuthorizedOrigin() {
        assertTrue(canHoldRenewalPrefix("https://files.example/old", "https://files.example:443/new",
            true, 128L, 1024L, "\"stable\"", "a".repeat(64)))
        assertFalse(canHoldRenewalPrefix("https://files.example/old", "https://cdn.example/new",
            true, 128L, 1024L, "\"stable\"", "a".repeat(64)))
        assertFalse(canHoldRenewalPrefix("https://files.example/old", "https://files.example/new",
            false, 128L, 1024L, "\"stable\"", "a".repeat(64)))
    }

    @Test fun rejectsWeakMissingCompletedAndMalformedCheckpoints() {
        for (checkpoint in listOf(
            Triple(1024L, "\"stable\"", "a".repeat(64)),
            Triple(128L, "W/\"stable\"", "a".repeat(64)),
            Triple(128L, "\"stable\"", "unverified"),
        )) {
            assertFalse(canHoldRenewalPrefix("https://files.example/old", "https://files.example/new",
                true, checkpoint.first, 1024L, checkpoint.second, checkpoint.third))
        }
    }
}
