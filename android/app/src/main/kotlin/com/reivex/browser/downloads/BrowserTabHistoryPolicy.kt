package com.reivex.browser.downloads

internal enum class BrowserTabHistoryDirection { BACK, FORWARD }

internal data class BrowserTabHistoryItem(val index: Int, val url: String, val title: String)
internal data class BrowserTabHistoryEntry(
    val index: Int,
    val direction: BrowserTabHistoryDirection,
    val expectedUrl: String,
    val expectedTitle: String,
    val title: String,
    val origin: String,
)

/** Small transient view of the active WebView history; never persisted or exported. */
internal object BrowserTabHistoryPolicy {
    private val adjacentWhitespace = Regex("\\s+")
    const val MAX_ENTRIES_PER_DIRECTION = 30

    fun entries(
        items: List<BrowserTabHistoryItem>, currentIndex: Int, direction: BrowserTabHistoryDirection, httpsOnly: Boolean = false,
    ): List<BrowserTabHistoryEntry> {
        if (currentIndex < 0 || items.none { it.index == currentIndex }) return emptyList()
        val candidates = when (direction) {
            BrowserTabHistoryDirection.BACK -> items.filter { it.index < currentIndex }.sortedByDescending { it.index }
            BrowserTabHistoryDirection.FORWARD -> items.filter { it.index > currentIndex }.sortedBy { it.index }
        }
        return candidates.asSequence().mapNotNull { item ->
            if (item.url.isBlank() || item.url.length > 8192) return@mapNotNull null
            val origin = BrowserConnectionDetailsPolicy.origin(item.url) ?: return@mapNotNull null
            if (httpsOnly && origin.startsWith("http://")) return@mapNotNull null
            val heading = item.title.take(160).clean()
            BrowserTabHistoryEntry(
                item.index, direction, item.url, heading,
                heading.takeUnless { it.isBlank() || it.startsWith("http://", true) || it.startsWith("https://", true) }
                    ?: origin, origin,
            )
        }.take(MAX_ENTRIES_PER_DIRECTION).toList()
    }

    /** Returns the relative delta only if the target entry and current index are still intact. */
    fun resolve(entry: BrowserTabHistoryEntry, latest: List<BrowserTabHistoryItem>, currentIndex: Int): Int? {
        if (currentIndex < 0 || latest.none { it.index == currentIndex } || entry.index == currentIndex) return null
        if (entry.direction == BrowserTabHistoryDirection.BACK && entry.index >= currentIndex) return null
        if (entry.direction == BrowserTabHistoryDirection.FORWARD && entry.index <= currentIndex) return null
        val item = latest.firstOrNull { it.index == entry.index } ?: return null
        if (item.index != entry.index || item.url != entry.expectedUrl || item.title.take(160).clean() != entry.expectedTitle) return null
        return entry.index - currentIndex
    }

    private fun String.clean(): String = map { c ->
        if (c.isISOControl() || Character.getType(c) == Character.FORMAT.toInt()) ' ' else c
    }.joinToString("").trim().replace(adjacentWhitespace, " ")
}
