package com.reivex.browser.downloads

import com.reivex.browser.downloads.BrowserCaptureDismissals.HideResult
import org.junit.Assert.*
import org.junit.Test

class BrowserCaptureDismissalsTest {
    private val webViewIdentity = Identity(1)
    private val state = BrowserCaptureDismissals()
    private val first = "https://cdn.example.test/a.mp4?token=example%2Fvalue&part=1"
    private val second = "https://cdn.example.test/a.mp4?token=example%2fvalue&part=1"
    private val third = "https://cdn.example.test/b.mp4"

    private data class Identity(val value: Int)

    private fun fixtureScope(
        tab: String = "tab-a",
        profile: String = "profile-a",
        page: String = "https://site.example.test/watch?id=1#time-1",
        epoch: Long = 4L,
        webView: Any = webViewIdentity,
    ) = BrowserCaptureDismissals.Scope(tab, profile, page, epoch, webView)

    private fun hide(token: BrowserCaptureDismissals.ScopeToken, url: String) =
        state.hide(token, url, userGesture = true, eligibleSelection = true)

    @Test fun hideNeedsBothAnExplicitGestureAndKnownEligibleSelection() {
        val scope = requireNotNull(state.bindScope(fixtureScope()))
        assertSame(HideResult.Ineligible, state.hide(scope, first, userGesture = false, eligibleSelection = true))
        assertSame(HideResult.Ineligible, state.hide(scope, first, userGesture = true, eligibleSelection = false))
        assertFalse(state.isHidden(scope, first))
        assertTrue(hide(scope, first) is HideResult.Hidden)
        assertTrue(state.isHidden(scope, first))
    }

    @Test fun ignoresOnlyTheFragmentAndNeverNormalizesSignedUrls() {
        val scope = requireNotNull(state.bindScope(fixtureScope()))
        assertTrue(hide(scope, "$first#preview") is HideResult.Hidden)
        assertTrue(state.isHidden(scope, "$first#playlist"))
        assertSame(HideResult.AlreadyHidden, hide(scope, first))
        assertFalse(state.isHidden(scope, second))
        assertFalse(state.isHidden(scope, first.replace("part=1", "part=2")))
        assertFalse(state.isHidden(scope, first.replace("?token=example%2Fvalue&part=1", "?part=1&token=example%2Fvalue")))
        assertFalse(state.isHidden(scope, first.substringBefore('?')))
        assertFalse(state.isHidden(scope, first.replace("cdn.example.test", "CDN.example.test")))
    }

    @Test fun encodedHashRemainsPartOfTheKey() {
        val scope = requireNotNull(state.bindScope(fixtureScope()))
        val url = "https://cdn.example.test/a%23b.mp4?q=x%23y"
        assertTrue(hide(scope, "$url#view") is HideResult.Hidden)
        assertTrue(state.isHidden(scope, url))
        assertFalse(state.isHidden(scope, url.replace("%23y", "")))
        assertFalse(state.isHidden(scope, url.replace("a%23b", "a")))
    }

    @Test fun parentAndVariantNeverCascade() {
        val scope = requireNotNull(state.bindScope(fixtureScope()))
        val parent = "https://cdn.example.test/video/master.m3u8"
        val variant = "https://cdn.example.test/video/720p/index.m3u8"
        val audio = "https://cdn.example.test/video/audio/index.m3u8"
        hide(scope, parent)
        assertFalse(state.isHidden(scope, variant))
        assertFalse(state.isHidden(scope, audio))
        assertTrue(state.reset(scope, userGesture = true))
        hide(scope, variant)
        assertFalse(state.isHidden(scope, parent))
        assertFalse(state.isHidden(scope, audio))
    }

    @Test fun identicalContextKeepsTokenRowsAndUndo() {
        val scope = requireNotNull(state.bindScope(fixtureScope()))
        val undo = (hide(scope, first) as HideResult.Hidden).undoToken
        assertSame(scope, state.bindScope(fixtureScope()))
        assertEquals(1, state.hiddenCount(scope))
        assertTrue(state.undoLast(scope, undo, userGesture = true))
        assertFalse(state.isHidden(scope, first))
    }

    @Test fun everyContextFieldUsesExactEqualityIncludingWebViewIdentity() {
        listOf(
            fixtureScope(tab = "tab-b"),
            fixtureScope(profile = "profile-b"),
            fixtureScope(page = "https://site.example.test/watch?id=1#time-2"),
            fixtureScope(page = "https://site.example.test/watch?id=2#time-1"),
            fixtureScope(epoch = 5L),
            fixtureScope(webView = Identity(1)), // Value-equal, but a new live WebView identity.
        ).forEach { changed ->
            val original = requireNotNull(state.bindScope(fixtureScope()))
            val undo = (hide(original, first) as HideResult.Hidden).undoToken
            val current = requireNotNull(state.bindScope(changed))
            assertNotSame(original, current)
            assertSame(HideResult.StaleScope, hide(original, second))
            assertFalse(state.undoLast(original, undo, userGesture = true))
            assertFalse(state.reset(original, userGesture = true))
            assertFalse(state.isHidden(current, first))
        }
    }

    @Test fun callbacksFromBeforeAnAwayAndBackCannotChangeTheNewActivation() {
        val initial = requireNotNull(state.bindScope(fixtureScope()))
        val oldUndo = (hide(initial, first) as HideResult.Hidden).undoToken
        state.bindScope(fixtureScope(tab = "tab-b"))
        val current = requireNotNull(state.bindScope(fixtureScope()))
        val undo = (hide(current, second) as HideResult.Hidden).undoToken
        assertNotSame(initial, current)
        assertFalse(state.isHidden(current, first))
        assertEquals(0, state.hiddenCount(initial))
        assertFalse(state.isHidden(initial, second))
        assertSame(HideResult.StaleScope, hide(initial, third))
        assertFalse(state.undoLast(initial, oldUndo, userGesture = true))
        assertFalse(state.undoLast(current, oldUndo, userGesture = true))
        assertFalse(state.reset(initial, userGesture = true))
        assertTrue(state.isHidden(current, second))
        assertTrue(state.undoLast(current, undo, userGesture = true))
    }

    @Test fun teardownAndInvalidScopeDiscardState() {
        val initial = requireNotNull(state.bindScope(fixtureScope()))
        val undo = (hide(initial, first) as HideResult.Hidden).undoToken
        assertNull(state.bindScope(null))
        assertSame(HideResult.StaleScope, hide(initial, second))
        val current = requireNotNull(state.bindScope(fixtureScope()))
        assertFalse(state.isHidden(current, first))
        assertFalse(state.undoLast(current, undo, userGesture = true))
        hide(current, third)
        listOf(fixtureScope(tab = ""), fixtureScope(profile = " "), fixtureScope(epoch = -1L), fixtureScope(page = "about:blank"),
            fixtureScope(profile = "a".repeat(129)), fixtureScope(page = "https://site.example.test/" + "a".repeat(16_384)),
        ).forEach { assertNull(state.bindScope(it)) }
        assertSame(HideResult.StaleScope, hide(current, third))
        assertFalse(state.isHidden(requireNotNull(state.bindScope(fixtureScope())), third))
    }

    @Test fun malformedUnsupportedAndOversizedRowsDoNotEnterThePolicy() {
        val scope = requireNotNull(state.bindScope(fixtureScope()))
        listOf("", "https://", "file:///test.mp4", "data:video/mp4;base64,YQ==", "javascript:alert(1)",
            "https://name@cdn.example.test/video", "https://cdn.example.test/a b", "https://cdn.example.test/a%2",
            "https://cdn.example.test:0/video", "https://cdn.example.test:65536/video",
            "https://cdn.example.test/" + "a".repeat(16_384),
        ).forEach { assertSame(HideResult.Ineligible, hide(scope, it)) }
        assertEquals(0, state.hiddenCount(scope))
        val http = "http://cdn.example.test/allowed.mp4"
        assertTrue(hide(scope, http) is HideResult.Hidden)
        assertTrue(state.isHidden(scope, http))
    }

    @Test fun undoOnlyRevealsTheLastSuccessfulHideAndCannotBeReplayed() {
        val scope = requireNotNull(state.bindScope(fixtureScope()))
        val firstUndo = (hide(scope, first) as HideResult.Hidden).undoToken
        val secondUndo = (hide(scope, second) as HideResult.Hidden).undoToken
        assertSame(HideResult.AlreadyHidden, hide(scope, first))
        assertFalse(state.undoLast(scope, firstUndo, userGesture = true))
        assertFalse(state.undoLast(scope, secondUndo, userGesture = false))
        assertTrue(state.undoLast(scope, secondUndo, userGesture = true))
        assertFalse(state.undoLast(scope, secondUndo, userGesture = true))
        assertFalse(state.undoLast(scope, firstUndo, userGesture = true))
        assertTrue(state.isHidden(scope, first))
        assertFalse(state.isHidden(scope, second))
    }

    @Test fun resetRequiresCurrentUserActionAndInvalidatesUndoWithoutChangingScope() {
        val scope = requireNotNull(state.bindScope(fixtureScope()))
        hide(scope, first)
        val undo = (hide(scope, second) as HideResult.Hidden).undoToken
        assertFalse(state.reset(scope, userGesture = false))
        assertEquals(2, state.hiddenCount(scope))
        assertTrue(state.reset(scope, userGesture = true))
        assertFalse(state.reset(scope, userGesture = true))
        assertFalse(state.undoLast(scope, undo, userGesture = true))
        assertEquals(0, state.hiddenCount(scope))
        assertSame(scope, state.bindScope(fixtureScope()))
        assertTrue(hide(scope, first) is HideResult.Hidden)
    }

    @Test fun fullCapacityRefusesNewRowsWithoutEvictingExistingRowsOrLosingUndo() {
        val scope = requireNotNull(state.bindScope(fixtureScope()))
        val rows = List(BrowserCaptureDismissals.MAX_HIDDEN_ROWS) { "https://cdn.example.test/video-$it.mp4" }
        val undo = rows.map { (hide(scope, it) as HideResult.Hidden).undoToken }.last()
        assertSame(HideResult.AlreadyHidden, hide(scope, rows.first()))
        assertSame(HideResult.AtCapacity, hide(scope, third))
        assertEquals(rows.size, state.hiddenCount(scope))
        assertTrue(rows.all { state.isHidden(scope, it) })
        assertFalse(state.isHidden(scope, third))
        assertTrue(state.undoLast(scope, undo, userGesture = true))
        assertTrue(hide(scope, third) is HideResult.Hidden)
    }
}
