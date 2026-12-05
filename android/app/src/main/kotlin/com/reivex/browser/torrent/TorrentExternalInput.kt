package com.reivex.browser.torrent

import java.util.Locale

/** Text is an entire torrent reference or it is not a torrent. Do not search for hashes inside URLs or prose. */
internal fun reviewableTorrentMagnet(input: String, allowBareInfoHash: Boolean): String? {
    if (input.length > MAX_TORRENT_MAGNET_CHARS || input.any(Char::isISOControl)) return null
    val value = input.trim()
    torrentMagnetInput(value)?.let {
        // Android's URI scheme matching is case-sensitive even though the BitTorrent parser is not.
        return "magnet:" + it.source.substringAfter(':')
    }
    if (!allowBareInfoHash) return null
    val xt = when {
        value.matches(Regex("[0-9A-Fa-f]{40}")) ->
            "urn:btih:" + value.lowercase(Locale.ROOT)
        value.matches(Regex("[A-Za-z2-7]{32}")) ->
            "urn:btih:" + value.uppercase(Locale.ROOT)
        value.matches(Regex("(?i)urn:btih:(?:[0-9a-f]{40}|[a-z2-7]{32})")) ||
            value.matches(Regex("(?i)urn:btmh:1220[0-9a-f]{64}")) -> value
        else -> return null
    }
    return torrentMagnetInput("magnet:?xt=$xt")?.source
}
