package com.reivex.browser.downloads

internal data class TransferCatalogEntry(val created: Long, val bytes: Long, val complete: Boolean, val category: DownloadCategory)
internal data class TransferCatalogTotals(val items: Int, val complete: Int, val bytes: Long, val byCategory: Map<DownloadCategory, Long>)

internal fun transferCatalogTotals(rows: List<TransferCatalogEntry>, since: Long?, now: Long): TransferCatalogTotals {
    var total = 0L
    var completed = 0
    var items = 0
    val categories = linkedMapOf<DownloadCategory, Long>()
    fun Long.safeAdd(bytes: Long) = this + minOf(bytes, Long.MAX_VALUE - this)
    for (row in rows) {
        if (since != null && (row.created <= 0L || row.created !in since..now)) continue
        items++
        if (row.complete) completed++
        val bytes = row.bytes.coerceAtLeast(0)
        if (bytes > 0) categories[row.category] = (categories[row.category] ?: 0L).safeAdd(bytes)
        total = total.safeAdd(bytes)
    }
    return TransferCatalogTotals(items, completed, total, categories.toMap())
}
