package com.reivex.browser.downloads

import com.reivex.browser.downloads.BrowserToolbarCustomization.Action as ToolbarAction
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserToolbarCustomizationTest {
    private val policy = BrowserToolbarCustomization

    @Test fun unknownOnlyStorageDoesNotSilentlyHideTheDefaultActions() {
        assertEquals(BrowserToolbarCustomization.defaultLayout, BrowserToolbarCustomization.decode("1|unknown"))
        assertEquals(BrowserToolbarCustomization.defaultLayout, BrowserToolbarCustomization.decode("1|"))
        assertEquals(listOf(BrowserToolbarCustomization.Action.BACK),
            BrowserToolbarCustomization.decode("1|back").visible)
    }

    @Test
    fun defaultMatchesTheExistingNavigationBarExactly() {
        assertEquals(
            listOf(ToolbarAction.BACK, ToolbarAction.FORWARD, ToolbarAction.HOME, ToolbarAction.TABS, ToolbarAction.PRIMARY),
            policy.defaultLayout.visible,
        )
        assertEquals("1|back,forward,home,tabs,primary", policy.encode(policy.defaultLayout))
    }

    @Test
    fun hiddenActionsRemainDiscoverableAsHiddenIDsForMenuRouting() {
        val layout = policy.decode("1|back,tabs")
        assertEquals(listOf(ToolbarAction.BACK, ToolbarAction.TABS), layout.visible)
        assertEquals(listOf(ToolbarAction.FORWARD, ToolbarAction.HOME, ToolbarAction.PRIMARY), layout.hidden)
    }

    @Test
    fun optionalActionsCanBeReorderedButBackStaysFirst() {
        val layout = policy.layout(listOf(ToolbarAction.PRIMARY, ToolbarAction.HOME, ToolbarAction.TABS, ToolbarAction.FORWARD))
        assertEquals(listOf(ToolbarAction.BACK, ToolbarAction.PRIMARY, ToolbarAction.HOME, ToolbarAction.TABS, ToolbarAction.FORWARD), layout.visible)
    }

    @Test
    fun unknownDuplicateAndExcessIdsAreNormalized() {
        val layout = policy.decode("1|home,unknown,home,primary,forward,tabs,back,extra")
        assertEquals(listOf(ToolbarAction.BACK, ToolbarAction.HOME, ToolbarAction.PRIMARY, ToolbarAction.FORWARD, ToolbarAction.TABS), layout.visible)
    }

    @Test
    fun malformedOrUnknownVersionDataUsesDefault() {
        listOf(null, "", "x|home", "2|home", "1", "1|${"x".repeat(129)}").forEach { raw ->
            assertEquals(policy.defaultLayout, policy.decode(raw))
        }
    }

    @Test
    fun mandatoryBackCannotBeRemovedAndResetRestoresDefault() {
        assertEquals(listOf(ToolbarAction.BACK), policy.decode("1|back").visible)
        assertEquals(policy.defaultLayout, policy.reset())
        assertEquals(policy.defaultLayout, policy.decode(policy.encode(policy.reset())))
    }
}
