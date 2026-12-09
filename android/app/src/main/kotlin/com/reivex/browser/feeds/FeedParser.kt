package com.reivex.browser.feeds

import java.nio.charset.StandardCharsets
import com.reivex.browser.util.parseBoundedXml
import java.util.Locale
import org.xml.sax.Attributes
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/** Strict, bounded RSS 2.0 / Atom parser. DTDs and external entities are never accepted. */
object FeedParser {
    private const val MAX_TEXT_CHARS = 1_500_000
    private const val MAX_ITEMS = 500

    fun parse(xml: String): ParsedFeed = parse(xml.toByteArray(StandardCharsets.UTF_8))

    /** Keep the byte order mark and XML encoding declaration intact. */
    internal fun parse(bytes: ByteArray): ParsedFeed {
        require(bytes.size <= MAX_FEED_RESPONSE_BYTES) { "Feed excede 1 MiB." }
        val handler = Handler()
        parseBoundedXml(bytes, handler)
        return handler.result()
    }

    private class Handler : DefaultHandler() {
        private data class EntryBuilder(
            var title: String = "", var summary: String = "", var link: String? = null,
            var enclosureUrl: String? = null, var enclosureMime: String? = null, var published: String? = null,
        )

        private var feedTitle: String? = null
        private var inItem = false
        private var depth = 0
        private var itemDepth = -1
        private var totalChars = 0
        private var text: StringBuilder? = null
        private var textTag: String? = null
        private var current = EntryBuilder()
        private val entries = ArrayList<ParsedFeedEntry>()

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            depth++
            val name = (localName?.takeIf(String::isNotBlank) ?: qName.orEmpty().substringAfter(':')).lowercase(Locale.ROOT)
            if ((name == "item" || name == "entry") && !inItem) {
                inItem = true
                itemDepth = depth
                current = EntryBuilder()
            } else if (name == "enclosure" && inItem) {
                current.enclosureUrl = attributes.getValue("url")?.takeIf(String::isNotBlank)
                current.enclosureMime = attributes.getValue("type")?.takeIf(String::isNotBlank)
            } else if (name == "link") {
                val href = attributes.getValue("href")?.takeIf(String::isNotBlank)
                val rel = attributes.getValue("rel")
                if (inItem && href != null && (rel == null || rel == "alternate")) current.link = href
                else if (inItem && href != null && rel == "enclosure") {
                    current.enclosureUrl = href
                    current.enclosureMime = attributes.getValue("type")?.takeIf(String::isNotBlank)
                }
                if (inItem && href == null) beginText(name)
            } else if (name in setOf("title", "description", "summary", "content", "published", "updated", "pubdate", "date")) {
                beginText(name)
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            totalChars += length
            if (totalChars > MAX_TEXT_CHARS) throw SAXException("Feed contém texto demais.")
            text?.append(ch, start, length)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val name = (localName?.takeIf(String::isNotBlank) ?: qName.orEmpty().substringAfter(':')).lowercase(Locale.ROOT)
            if (name == textTag) {
                val value = clean(text?.toString().orEmpty())
                if (inItem) when (name) {
                    "title" -> if (current.title.isBlank()) current.title = value
                    "description", "summary", "content" -> if (current.summary.isBlank()) current.summary = value
                    "published", "updated", "pubdate", "date" -> if (current.published.isNullOrBlank()) current.published = value
                    "link" -> if (current.link.isNullOrBlank()) current.link = value
                } else if (name == "title" && feedTitle.isNullOrBlank()) feedTitle = value
                text = null
                textTag = null
            }
            if (inItem && depth == itemDepth && (name == "item" || name == "entry")) {
                if (entries.size < MAX_ITEMS && current.title.isNotBlank()) {
                    entries += ParsedFeedEntry(current.title.take(300), current.summary.take(2_000), current.link,
                        current.enclosureUrl, current.enclosureMime?.take(100), current.published?.take(100))
                }
                inItem = false
                itemDepth = -1
            }
            depth--
        }

        private fun beginText(tag: String) {
            textTag = tag
            text = StringBuilder()
        }

        private fun clean(value: String): String = value
            .replace(Regex("<[^>]{0,500}>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        fun result() = ParsedFeed(feedTitle?.take(200), entries.toList())
    }
}
