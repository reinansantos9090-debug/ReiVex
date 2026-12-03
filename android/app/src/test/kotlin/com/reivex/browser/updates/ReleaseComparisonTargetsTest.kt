package com.reivex.browser.updates

import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseComparisonTargetsTest {
    @Test fun requestBudgetAcceptsOnlyUniqueFullCommitIds() {
        val candidates = ('a'..'f').map { it.toString().repeat(40) }
        val input = listOf(null, "", "../pulls", "a".repeat(39), "z".repeat(40), candidates[0]) + candidates
        assertEquals(candidates.take(5), releasePrTargets(input))
    }
}
