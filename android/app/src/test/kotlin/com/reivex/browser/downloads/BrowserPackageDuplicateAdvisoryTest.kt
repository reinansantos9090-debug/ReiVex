package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPackageDuplicateAdvisoryTest {
    @Test fun identityPassesTheExactAddressAndRequiresBrowserBindingForEveryProfile() {
        val addresses = listOf(
            "https://example.test/movie.mp4?token=a&quality=1#cue",
            "https://example.test/movie.mp4?quality=1&token=a#cue",
            "https://example.test/movie.mp4?token=a&quality=1#other",
        )
        val calls = mutableListOf<Triple<String, String, Boolean>>()
        fun plan(profile: String) = BrowserPackageDuplicateAdvisory.plan(addresses, profile) { url, workspace, bound ->
            calls += Triple(url, workspace, bound)
            "$workspace:$url"
        }
        val normal = plan("default")
        val otherProfile = plan("another-profile")
        assertFalse(normal.limited)
        assertEquals(addresses.map { Triple(it, "default", true) } +
            addresses.map { Triple(it, "another-profile", true) }, calls)
        assertEquals(setOf(addresses.first()), BrowserPackageDuplicateAdvisory.exactMatches(
            normal, setOf(normal.bySignature.keys.first(), otherProfile.bySignature.keys.last()),
        ))
        assertTrue(BrowserPackageDuplicateAdvisory.exactMatches(normal, otherProfile.bySignature.keys).isEmpty())
    }

    @Test fun limitNeverTurnsAnUncheckedLinkIntoAnExactMatch() {
        val addresses = List(300) { "https://example.test/media?part=$it" }
        val plan = BrowserPackageDuplicateAdvisory.plan(addresses, "default") { url, _, _ -> url }
        assertTrue(plan.limited)
        assertEquals(BrowserPackageDuplicateAdvisory.MAX_LINKS, plan.bySignature.size)
        assertTrue(BrowserPackageDuplicateAdvisory.exactMatches(plan, setOf(addresses.last())).isEmpty())
    }

    @Test fun duplicateInputsCoalesceButAmbiguousSignaturesDoNotReturnAnyLink() {
        val urls = listOf("https://example.test/a", "https://example.test/a", "https://example.test/b")
        val matching = BrowserPackageDuplicateAdvisory.plan(urls, "default") { url, _, _ -> url }
        assertEquals(setOf(urls[0], urls[2]), BrowserPackageDuplicateAdvisory.exactMatches(matching, urls.toSet()))
        val collision = BrowserPackageDuplicateAdvisory.plan(urls, "default") { _, _, _ -> "same" }
        assertTrue(BrowserPackageDuplicateAdvisory.exactMatches(collision, setOf("same")).isEmpty())
    }

    @Test fun completedAndQueuedMayMatchButRetryableTerminalStatesDoNot() {
        listOf("COMPLETE", "QUEUED", "PAUSED", "WAITING", "DOWNLOADING", "SAVING").forEach {
            assertTrue(BrowserPackageDuplicateAdvisory.queueStateCanBeReused(it))
        }
        listOf("CANCELLED", "CORRUPT", "ERROR").forEach {
            assertFalse(BrowserPackageDuplicateAdvisory.queueStateCanBeReused(it))
        }
    }
}
