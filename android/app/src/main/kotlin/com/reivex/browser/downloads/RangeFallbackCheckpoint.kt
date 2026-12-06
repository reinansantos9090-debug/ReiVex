package com.reivex.browser.downloads

/** Never append a single-connection response to committed segments on a weak validator. */
internal object RangeFallbackCheckpoint {
    fun strong(tag: String?): Boolean = tag != null && tag.length >= 2 &&
        tag.first() == '"' && tag.last() == '"' &&
        (1 until tag.lastIndex).all { i ->
            val code = tag[i].code
            code == 0x21 || code in 0x23..0x7e || code in 0x80..0xff
        }

    fun canKeep(bytes: Long, total: Long, tag: String?, expectedTag: String): Boolean =
        bytes in 1..total && strong(tag) && tag == expectedTag

    fun matches(expectedTotal: Long, expectedTag: String?, expectedResource: String,
        responseTotal: Long?, responseTag: String?, responseResource: String): Boolean =
        expectedTotal > 0 && responseTotal == expectedTotal && strong(expectedTag) &&
            responseTag == expectedTag && responseResource == expectedResource
}
