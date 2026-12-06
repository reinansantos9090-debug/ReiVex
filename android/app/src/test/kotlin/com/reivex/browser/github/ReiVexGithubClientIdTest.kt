package com.reivex.browser.github

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReiVexGithubClientIdTest {
    @Test fun acceptsLegacyDottedPublicAppIdsAndModernPublicIds() {
        assertTrue(isGithubPublicClientId("Iv1.ab1112223334445c"))
        assertTrue(isGithubPublicClientId("Ov23liSomePublicId"))
    }

    @Test fun doesNotTreatTokensOrEmbeddedCredentialsAsClientIds() {
        listOf("", "https://github.com", "Id with spaces", "Iv1..invalid", "github_pat_ExampleNoSecret",
            "ghp_ExampleNotAToken", "ghs_ExampleNotAToken", "a".repeat(40)).forEach {
            assertFalse(isGithubPublicClientId(it))
        }
    }
}
