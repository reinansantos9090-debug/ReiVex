package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserMediaDecisionTest {
    @Test fun allowThenDismissAnswersOnlyOnce() {
        val answers = mutableListOf<Boolean>()
        val decision = BrowserMediaDecision { answers.add(it) }
        decision.finish(true)
        decision.finish(false)
        assertEquals(listOf(true), answers)
    }

    @Test fun aLateAndroidResultCannotReverseNavigationDenial() {
        val answers = mutableListOf<Boolean>()
        val decision = BrowserMediaDecision { answers.add(it) }
        decision.finish(false)
        decision.finish(true)
        assertEquals(listOf(false), answers)
    }

    @Test fun aRequestCancelledByItsWebViewCannotBeAnswered() {
        val answers = mutableListOf<Boolean>()
        val decision = BrowserMediaDecision { answers.add(it) }
        decision.cancel()
        decision.finish(true)
        decision.finish(false)
        assertEquals(emptyList<Boolean>(), answers)
    }
}
