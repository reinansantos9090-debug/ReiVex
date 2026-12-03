package com.reivex.browser.downloads

/** A range probe must start at byte zero; don't parse a URL cut by a partial response. */
internal fun browserPlaylistText(text: String, status: Int, contentRange: String?): String? {
    if (status == 200) return text
    if (status != 206) return null
    val range = DownloadHttp.range(contentRange) ?: return null
    if (range.start != 0L) return null
    return if (range.end == range.total - 1 || text.endsWith('\n')) text
    else text.substringBeforeLast('\n', "").let { if (it.isEmpty()) null else "$it\n" }
}
