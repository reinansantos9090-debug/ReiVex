package com.reivex.browser.downloads

/** Bounded parsing for native, presentation-only hints. Does not drive quality or fetching. */
internal object BrowserHlsPresentationAttributes {
    private const val TAG = "#EXT-X-STREAM-INF:"
    private const val MAX_LINE = 4096
    private const val MAX_ATTRIBUTES = 64
    private const val MAX_CODEC_LIST_CHARS = 1024
    private const val MAX_CODECS = 16
    private const val MAX_MILLI_FPS = 1_000_000
    private val attribute = Regex("""([A-Z0-9-]+)=("[^"\r\n]*"|[^,"\r\n]+)(,|$)""")
    private val decimalRate = Regex("""([0-9]{1,4})(?:\.([0-9]{1,3}))?""")
    // Conservative ASCII subset of the RFC 6381 sample-format IDs, with dot-separated
    // nonempty elements. Keep unknown safe IDs rather than guessing a media type or codec family.
    private val codecId = Regex("""[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)*""")

    fun parseVariantLine(line: String): Map<String, String>? {
        if (line.length !in (TAG.length + 1)..MAX_LINE || !line.startsWith(TAG)) return null
        val values = LinkedHashMap<String, String>()
        var offset = TAG.length
        while (offset < line.length) {
            val match = attribute.matchAt(line, offset) ?: return null
            val (name, value, separator) = match.destructured
            if (values.putIfAbsent(name, value) != null || values.size > MAX_ATTRIBUTES) return null
            offset = match.range.last + 1
            if (separator == "," && offset == line.length) return null
        }
        return values
    }

    /** RFC 8216 maximum rate declared for the variant, not a measured current playback FPS. */
    fun maximumFrameRateMilliFps(attributes: Map<String, String>?): Int? {
        val rate = attributes?.get("FRAME-RATE") ?: return null
        val groups = decimalRate.matchEntire(rate)?.groupValues ?: return null
        val integral = groups[1].toInt()
        val fraction = groups[2].padEnd(3, '0').toInt()
        return (integral * 1000 + fraction).takeIf { it in 1..MAX_MILLI_FPS }
    }

    /** Quoted comma-separated sample-format names from the master; no percent decoding or inference. */
    fun codecIds(attributes: Map<String, String>?): List<String> {
        val raw = attributes?.get("CODECS") ?: return emptyList()
        if (raw.length !in 3..MAX_CODEC_LIST_CHARS || raw.first() != '"' || raw.last() != '"') return emptyList()
        val entries = raw.substring(1, raw.lastIndex).split(',', limit = MAX_CODECS + 1)
        if (entries.size > MAX_CODECS) return emptyList()
        val ids = entries.mapIndexed { index, entry -> if (index == 0) entry else entry.trimStart(' ', '\t') }
        if (ids.any { it.length !in 1..64 || !codecId.matches(it) }) return emptyList()
        // Order does not change the declared set of available formats.
        return ids.distinct().sorted()
    }
}
