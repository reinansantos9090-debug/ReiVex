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

internal data class IndexedTorrentReference(val magnet: String, val memberIndex: Int?)

/**
 * The local Nuvio P2P source is a reference, not an HTTP endpoint. Accept only the
 * observed engine hash forms and optional index syntax; do not interpret arbitrary hosts,
 * credentials, additional query fields, nested URLs or temporary playback URLs.
 */
internal fun nuvioTorrentReference(input: String): IndexedTorrentReference? {
    if (input.length > 128 || input.any(Char::isISOControl)) return null
    val uri = runCatching { java.net.URI(input.trim()) }.getOrNull() ?: return null
    if (!uri.scheme.equals("torrent", true) || uri.isOpaque || uri.rawFragment != null) return null
    val hash = uri.rawAuthority?.takeIf { it.matches(Regex("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}")) } ?: return null
    val rawPath = uri.rawPath.orEmpty()
    val query = uri.rawQuery
    val indexText = when {
        query != null && rawPath.isEmpty() -> query.takeIf { it.matches(Regex("index=[0-9]{1,5}")) }
            ?.substringAfter('=') ?: return null
        query == null && rawPath.matches(Regex("/[0-9]{1,5}")) -> rawPath.drop(1)
        query == null && rawPath.isEmpty() -> null
        else -> return null
    }
    val index = indexText?.let { it.toIntOrNull()?.takeIf { v -> v in 0 until TorrentFilePriorityPolicy.MAX_FILES } ?: return null }
    // The explicit Nuvio scheme and engine define the algorithm; unlike a
    // free-form hash field here a 64-digit value unambiguously means BT v2.
    val token = if (hash.length == 64) "urn:btmh:1220" + hash.lowercase(Locale.ROOT) else hash
    val magnet = reviewableTorrentMagnet(token, allowBareInfoHash = true) ?: return null
    return IndexedTorrentReference(magnet, index)
}
