package com.reivex.browser.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserRendererLifetimeTest {
    @Test fun lossIsHandledOnlyOncePerView() {
        val original = BrowserRendererLifetime()
        assertFalse(original.gone)
        assertTrue(original.onGone())
        assertTrue(original.gone)
        assertFalse(original.onGone())
    }

    @Test fun replacementKeepsItsOwnRendererLifetime() {
        val original = BrowserRendererLifetime()
        val replacement = BrowserRendererLifetime()
        original.onGone()

        assertFalse(replacement.gone)
        assertTrue(replacement.onGone())
        assertTrue(original.gone)
    }
}
