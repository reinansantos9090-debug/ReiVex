package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class RangeFallbackCheckpointTest {
    private val tag = "\"stable\""
    @Test fun keepsOnlyACommittedPrefixWithAValidatedTag() {
        assertTrue(RangeFallbackCheckpoint.canKeep(4_194_304,9_000_000,tag,tag))
        assertFalse(RangeFallbackCheckpoint.canKeep(0,9_000_000,tag,tag))
        assertFalse(RangeFallbackCheckpoint.canKeep(9_000_001,9_000_000,tag,tag))
        assertFalse(RangeFallbackCheckpoint.canKeep(4_194_304,9_000_000,"W/$tag",tag))
        assertFalse(RangeFallbackCheckpoint.canKeep(4_194_304,9_000_000,"\"other\"",tag))
    }

    @Test fun resumingRequiresSameResourceTotalAndStrongETag() {
        fun matches(total:Long?, etag:String?, resource:String="resource-a") =
            RangeFallbackCheckpoint.matches(9_000_000,tag,"resource-a",total,etag,resource)
        assertTrue(matches(9_000_000,tag))
        assertFalse(matches(9_000_001,tag))
        assertFalse(matches(null,tag))
        assertFalse(matches(9_000_000,null))
        assertFalse(matches(9_000_000,"W/$tag"))
        assertFalse(matches(9_000_000,tag,"resource-b"))
    }
}
