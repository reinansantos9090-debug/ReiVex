package com.reivex.browser.offline

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** Pure, profile- and article-bound policy for exact UTF-16 ranges in saved reader text. */
internal object OfflineArticleHighlightPolicy {
    const val MAX_HIGHLIGHTS = 100
    const val MAX_SNIPPET_CHARS = 160
    const val STORED_MARK_LIMIT = 24
    const val STORED_LENGTH_LIMIT = 400
    const val STORED_TEXT_LIMIT = 32_000
    private val archiveHashPattern = Regex("[0-9a-f]{64}")
    private const val MAX_ID_CHARS = 256
    private const val DOMAIN = "reivex-offline-article-highlight-v1"

    data class PageKey(val profileId: String, val pageId: String)

    /** Offsets are half-open Kotlin String indices (UTF-16 code units), never normalized. */
    data class Highlight(
        val page: PageKey,
        val articleFingerprint: String,
        val start: Int,
        val endExclusive: Int,
        val rangeFingerprint: String,
        val snippet: String,
    )

    enum class Rejection { INVALID_PAGE, INVALID_RANGE, EMPTY_SELECTION, STALE_PAGE, INVALID_HIGHLIGHT, OVERLAP, TOO_MANY }

    data class Check(val accepted: Boolean, val rejection: Rejection? = null)

    /** Captures the exact selection. Whitespace and article text are intentionally not rewritten. */
    fun create(page: PageKey, articleText: String, start: Int, endExclusive: Int): Highlight? {
        if (!validPage(page)) return null
        if (!validRange(articleText, start, endExclusive)) return null
        val selected = articleText.substring(start, endExclusive)
        if (selected.isBlank()) return null
        return Highlight(
            page = page,
            articleFingerprint = articleFingerprint(page, articleText),
            start = start,
            endExclusive = endExclusive,
            rangeFingerprint = rangeFingerprint(page, articleText, start, endExclusive),
            snippet = boundedSnippet(selected),
        )
    }

    fun validate(highlight: Highlight, page: PageKey, articleText: String): Check {
        if (!validPage(page) || !validPage(highlight.page)) return Check(false, Rejection.INVALID_PAGE)
        if (highlight.page != page || highlight.articleFingerprint != articleFingerprint(page, articleText)) {
            return Check(false, Rejection.STALE_PAGE)
        }
        if (!validRange(articleText, highlight.start, highlight.endExclusive)) return Check(false, Rejection.INVALID_RANGE)
        val selection = articleText.substring(highlight.start, highlight.endExclusive)
        if (selection.isBlank()) return Check(false, Rejection.EMPTY_SELECTION)
        if (highlight.rangeFingerprint != rangeFingerprint(page, articleText, highlight.start, highlight.endExclusive) ||
            highlight.snippet != boundedSnippet(selection)) {
            return Check(false, Rejection.INVALID_HIGHLIGHT)
        }
        return Check(true)
    }

    /** Rejects the whole set on stale, duplicate, overlapping, or excessive annotations. */
    fun validateSet(highlights: List<Highlight>, page: PageKey, articleText: String): Check {
        if (highlights.size > MAX_HIGHLIGHTS) return Check(false, Rejection.TOO_MANY)
        val sorted = highlights.sortedWith(compareBy<Highlight> { it.start }.thenBy { it.endExclusive })
        var previousEnd = -1
        for (highlight in sorted) {
            val valid = validate(highlight, page, articleText)
            if (!valid.accepted) return valid
            if (highlight.start < previousEnd) return Check(false, Rejection.OVERLAP)
            previousEnd = highlight.endExclusive
        }
        return Check(true)
    }

    data class PortableRange(val start: Int, val endExclusive: Int)
    data class PortableMarks(val binding: String, val ranges: List<PortableRange>)

    /** Bind the exact archive and extractor text, not the exporting profile or page ID. */
    fun portableBinding(archiveHash: String, text: String, ranges: List<PortableRange>): String? {
        if (!archiveHashPattern.matches(archiveHash) || ranges.size !in 1..STORED_MARK_LIMIT ||
            text.length !in 1..STORED_TEXT_LIMIT) return null
        var previousEnd = 0
        for ((start, end) in ranges) {
            if (start < previousEnd || !validRange(text, start, end) || end - start > STORED_LENGTH_LIMIT ||
                text.substring(start, end).isBlank()) return null
            previousEnd = end
        }
        return digest {
            field("reivex-offline-transfer-article-extractor-v1")
            field(archiveHash); field(text); number(ranges.size)
            for ((start, end) in ranges) {
                number(start); number(end); field(text.substring(start, end))
            }
        }
    }

    fun articleFingerprint(page: PageKey, articleText: String): String = digest {
        field(DOMAIN); field("article"); field(page.profileId); field(page.pageId); field(articleText)
    }

    private fun rangeFingerprint(page: PageKey, articleText: String, start: Int, end: Int): String = digest {
        field(DOMAIN); field("range"); field(page.profileId); field(page.pageId)
        field(articleFingerprint(page, articleText)); number(start); number(end); field(articleText.substring(start, end))
    }

    private fun validPage(page: PageKey): Boolean = page.profileId.isNotBlank() && page.pageId.isNotBlank() &&
        page.profileId.length <= MAX_ID_CHARS && page.pageId.length <= MAX_ID_CHARS &&
        page.profileId.none(Char::isISOControl) && page.pageId.none(Char::isISOControl)

    private fun validRange(text: String, start: Int, end: Int): Boolean =
        start >= 0 && end > start && end <= text.length && !splitsSurrogate(text, start) && !splitsSurrogate(text, end)

    private fun splitsSurrogate(text: String, offset: Int): Boolean = offset in 1 until text.length &&
        Character.isHighSurrogate(text[offset - 1]) && Character.isLowSurrogate(text[offset])

    private fun boundedSnippet(value: String): String {
        if (value.length <= MAX_SNIPPET_CHARS) return value
        var end = MAX_SNIPPET_CHARS
        if (splitsSurrogate(value, end)) end--
        return value.substring(0, end)
    }

    private fun digest(write: DigestWriter.() -> Unit): String {
        val writer = DigestWriter(MessageDigest.getInstance("SHA-256"))
        writer.write()
        return writer.digest.digest().joinToString("") { "%02x".format(it) }
    }

    private class DigestWriter(val digest: MessageDigest) {
        fun field(value: String) {
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            number(bytes.size)
            digest.update(bytes)
        }
        fun number(value: Int) { digest.update(ByteBuffer.allocate(4).putInt(value).array()) }
    }
}
