package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class BrowserTabOrganizationTest {
    private val group = BrowserTabGroup("83ab4750-31a1-4a28-8aa8-de23db1300cf", "Leitura", 2)

    @Test fun organizationFollowsItsSlotEvenWhenTheAddressCannotBeRestored() {
        val organization = BrowserTabOrganization(listOf(group), listOf(
            BrowserTabPlacement(true, group.id), BrowserTabPlacement(false, group.id),
        ))
        val raw = organization.encode()
        val restored = restoreNormalBrowserTabs(listOf("https://example.org/?token=hidden", "https://example.org/review"), "01")
        assertEquals("", restored.first().address)
        assertEquals("https://example.org/review", restored.last().address)
        assertFalse(raw.contains("https://"))
        assertEquals(organization, decodeBrowserTabOrganization(raw, restored.size))
    }

    @Test fun mismatchedOrMissingMetadataDoesNotAssignPinsToWrongTabs() {
        val organization = BrowserTabOrganization(listOf(group), listOf(BrowserTabPlacement(true, group.id)))
        val restored = decodeBrowserTabOrganization(organization.encode(), 2)
        assertEquals(group, restored.groups.single())
        assertEquals(BrowserTabPlacement(), restored.placementAt(0))
        assertEquals(BrowserTabPlacement(), decodeBrowserTabOrganization(null, 2).placementAt(1))
    }

    @Test fun missingGroupIsDroppedWithoutLosingPin() {
        val raw = BrowserTabOrganization(emptyList(), listOf(BrowserTabPlacement(true, group.id))).encode()
        assertEquals(BrowserTabPlacement(true), decodeBrowserTabOrganization(raw, 1).placementAt(0))
    }

    @Test fun matchesTermsAcrossTitleAndAddress() {
        assertTrue(normalTabMatchesQuery("Notícias de hoje", "https://example.org", " notÍcias EXAMPLE "))
        assertFalse(normalTabMatchesQuery("Notícias", "https://example.org", "notícias semresultado"))
        assertTrue(normalTabMatchesQuery("Nova guia", "", " "))
    }
}
