package com.reivex.browser.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflinePageVersionPolicyTest {
    @Test fun canonicalizesSafeHttpsAddressesWithoutNetworkAccess() {
        assertEquals(
            "https://example.test/articles/story",
            OfflinePageVersionPolicy.validatedSourceUrl("https://EXAMPLE.test:443/articles/story"),
        )
        assertEquals("https://example.test/", OfflinePageVersionPolicy.validatedSourceUrl("https://example.test"))
    }

    @Test fun rejectsNonHttpsUserInfoQueryFragmentAndControlCharacters() {
        listOf(
            "http://example.test/story",
            "https://user:pw@example.test/story",
            "https://example.test/story?",
            "https://example.test/story#",
            "https://example.test/story\nnext",
            "https://example.test:0/story",
        ).forEach { assertNull("accepted $it", OfflinePageVersionPolicy.validatedSourceUrl(it)) }
    }

    @Test fun rejectsKnownCredentialRoutesEvenWhenPercentEncoded() {
        listOf(
            "https://example.test/login",
            "https://example.test/%6cogin",
            "https://example.test/%256cogin",
            "https://accounts.example.test/",
            "https://example.test/oauth/authorize",
            "https://example.test/logout",
            "https://example.test/show;key=abc",
            "https://example.test/show%253bkey=abc",
        ).forEach { assertNull(OfflinePageVersionPolicy.validatedSourceUrl(it)) }
    }

    @Test fun parentMustHaveSameValidatedUrlAndPageType() {
        val parent = OfflinePage(
            id = "a".repeat(32), title = "Old", site = "example.test", savedAt = 1, bytes = 10,
            isArticle = true, sourceUrl = "https://example.test/story",
        )
        assertTrue(OfflinePageVersionPolicy.matchesParent(parent, "https://example.test/story", true))
        assertFalse(OfflinePageVersionPolicy.matchesParent(parent, "https://example.test/other", true))
        assertFalse(OfflinePageVersionPolicy.matchesParent(parent, "https://example.test/story", false))
        assertFalse(OfflinePageVersionPolicy.matchesParent(parent.copy(sourceUrl = null), "https://example.test/story", true))
    }
}
