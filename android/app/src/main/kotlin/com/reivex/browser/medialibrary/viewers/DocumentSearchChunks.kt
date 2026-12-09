package com.reivex.browser.medialibrary.viewers

/** Keep normal chunking when not searching, but don't hide a match split across two rows. */
internal fun documentSearchChunks(text: String, query: String, chunkSize: Int = 1800): List<String> {
    require(chunkSize > 0)
    val chunks = text.chunked(chunkSize)
    if (query.isBlank() || chunks.isEmpty()) return chunks
    val matchEnds = IntArray(chunks.size)
    var start = text.indexOf(query, ignoreCase = true)
    while (start >= 0) {
        matchEnds[start / chunkSize] = start + query.length
        start = text.indexOf(query, startIndex = start + 1, ignoreCase = true)
    }
    return chunks.mapIndexedNotNull { index, chunk ->
        val end = matchEnds[index]
        val begin = index * chunkSize
        if (end == 0) null else text.substring(begin, maxOf(begin + chunk.length, end))
    }
}
