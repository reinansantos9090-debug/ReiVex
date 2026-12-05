package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserTabDuplicationPolicyTest {
    private val policy = BrowserTabDuplicationPolicy
    private val context = BrowserTabDuplicationPolicy.Context(
        activeTabId = "tab-current",
        profileId = "normal-profile-a",
        navigationEpoch = 8,
        tabIds = listOf("tab-current", "tab-other"),
    )

    private fun source(
        address: String = "https://example.org/article",
        tabId: String = context.activeTabId,
        profileId: String = context.profileId,
        epoch: Int = context.navigationEpoch,
        home: Boolean = false,
        headers: Boolean = false,
        desktop: Boolean = true,
        override: Boolean? = false,
    ) = BrowserTabDuplicationPolicy.Source(
        tabId, profileId, epoch, address, home, headers, desktop, override,
    )

    @Test
    fun explicitDuplicateKeepsSafeHttpsAndDisplayPreferencesWithoutWebViewState() {
        val plan = policy.prepare(source(), context, explicitUserChoice = true)!!
        assertEquals(BrowserTabDuplicationPolicy.Destination.SecurePage("https://example.org/article"), plan.destination)
        assertEquals(true, plan.desktop)
        assertEquals(false, plan.desktopOverride)
        assertEquals(context.activeTabId, plan.sourceTabId)
        assertEquals(plan, policy.resolve(plan, context, explicitUserChoice = true))
    }

    @Test
    fun blankLocalHomeCreatesOnlyTheBlankLocalDestination() {
        val plan = policy.prepare(source(address = "", home = true, headers = true), context, true)!!
        assertEquals(BrowserTabDuplicationPolicy.Destination.BlankLocalHome, plan.destination)
    }

    @Test
    fun requiresAnExplicitChoiceAndRefusesHeaderBackedOrInvalidHomeState() {
        assertNull(policy.prepare(source(), context, explicitUserChoice = false))
        assertNull(policy.prepare(source(headers = true), context, explicitUserChoice = true))
        assertNull(policy.prepare(source(address = "https://example.org", home = true), context, true))
        assertNull(policy.prepare(source(address = "", home = false), context, true))
    }

    @Test
    fun rejectsNonHttpsCredentialsQueriesFragmentsAndSensitiveOrOpaquePaths() {
        listOf(
            "http://example.org/page",
            "https://user:pass@example.org/page",
            "https://example.org/page?view=1",
            "https://example.org/page#section",
            "https://example.org/auth/continue",
            "https://example.org/session/abc",
            "https://example.org/eyJhbGciOiJIUzI1NiJ9abcdefghijklmnopqrstuvwxyz",
            "https://example.org/1234567890abcdef1234567890abcdef/page",
            "https://example.org/item;session=secret",
            "https://example.org/item%3Bsession%3Dsecret",
            "https://example.org/archive.zip",
        ).forEach { address -> assertNull(address, policy.prepare(source(address), context, true)) }
    }

    @Test
    fun requiresSameLiveActiveTabProfileAndNavigationEpoch() {
        assertNull(policy.prepare(source(tabId = "tab-other"), context, true))
        assertNull(policy.prepare(source(profileId = "normal-profile-b"), context, true))
        assertNull(policy.prepare(source(epoch = context.navigationEpoch + 1), context, true))
        assertNull(policy.prepare(source(tabId = "deleted-tab"), context, true))
    }

    @Test
    fun privateUnavailableFullOrAmbiguousContextsAreRejected() {
        assertNull(policy.prepare(source(), context.copy(privateMode = true), true))
        assertNull(policy.prepare(source(), context.copy(profileAvailable = false), true))
        val full = context.copy(tabIds = listOf("tab-current") +
            List(MAX_NORMAL_BROWSER_TABS - 1) { "tab-$it" })
        assertNull(policy.prepare(source(), full, true))
        assertNull(policy.prepare(source(), context.copy(tabIds = listOf("tab-current", "tab-current")), true))
        assertNull(policy.prepare(source(), context.copy(tabIds = listOf("tab-other")), true))
        assertNull(policy.prepare(source(), context.copy(activeTabId = ""), true))
    }

    @Test
    fun resolveRejectsStaleProfileTabEpochOrderCapacityAndConsent() {
        val plan = policy.prepare(source(), context, true)!!
        listOf(
            context.copy(profileId = "normal-profile-b"),
            context.copy(activeTabId = "tab-other"),
            context.copy(navigationEpoch = context.navigationEpoch + 1),
            context.copy(tabIds = context.tabIds.reversed()),
            context.copy(tabIds = context.tabIds + "tab-new"),
            context.copy(tabIds = listOf("tab-current") + List(MAX_NORMAL_BROWSER_TABS - 1) { "extra-$it" }),
        ).forEach { stale -> assertNull(policy.resolve(plan, stale, explicitUserChoice = true)) }
        assertNull(policy.resolve(plan, context, explicitUserChoice = false))
        assertNull(policy.resolve(plan, context.copy(privateMode = true), explicitUserChoice = true))
        val altered = plan.copy(destination = BrowserTabDuplicationPolicy.Destination.SecurePage(
            "https://example.org/article?token=secret",
        ))
        assertNull(policy.resolve(altered, context, explicitUserChoice = true))
    }
}
