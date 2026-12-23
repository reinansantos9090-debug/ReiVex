package com.reivex.browser.downloads

import java.security.MessageDigest
import kotlin.math.abs

/**
 * Structural identity of an HLS media playlist: everything that defines
 * the timeline, nothing that carries a token. Segment/key/init URIs are
 * excluded on purpose: a signed-URL rotation changes the playlist text
 * (and used to reset the whole download to zero through the old
 * whole-text fingerprint) without changing the episode. Durations,
 * sequence numbers, discontinuities, byte ranges and the encryption/init
 * pattern must match exactly before fresh URIs may replace dead ones.
 */
internal fun hlsStructuralFingerprint(playlist: DownloadHls.Playlist): String {
    val identity = StringBuilder()
    identity.append(playlist.segments.size).append('\n')
    var previousKeyEpoch = -1
    for (segment in playlist.segments) {
        identity.append((segment.durationSeconds * 1000).toLong()).append(',')
            .append(segment.sequence).append(',')
            .append(if (segment.discontinuityBefore) 1 else 0).append(',')
            .append(segment.byteSpan?.let { "${it.start}:${it.length}" } ?: "-").append(',')
            .append(if (segment.key != null) 1 else 0).append(',')
            .append(segment.iv ?: "-").append(',')
            .append(if (segment.keyEpoch != previousKeyEpoch) 1 else 0).append(',')
            .append(if (segment.init != null) 1 else 0).append(',')
            .append(segment.initByteSpan?.let { "${it.start}:${it.length}" } ?: "-")
            .append('\n')
        previousKeyEpoch = segment.keyEpoch
    }
    return MessageDigest.getInstance("SHA-256")
        .digest(identity.toString().toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

/**
 * Whether a freshly fetched playlist is the same timeline as the one the
 * committed segments came from, so its URIs may take over from the
 * current index without touching a single committed byte. Host changes
 * are allowed (CDN rotation is legitimate); the existing manifest-resource
 * validation and anti-SSRF policy still judge every fresh URI on fetch.
 */
internal fun hlsRenewalCompatible(
    old: DownloadHls.Playlist,
    fresh: DownloadHls.Playlist,
): Boolean {
    if (old.segments.size != fresh.segments.size) return false
    var oldEpoch = -1
    var freshEpoch = -1
    for (index in old.segments.indices) {
        val a = old.segments[index]
        val b = fresh.segments[index]
        if (a.sequence != b.sequence) return false
        if (abs(a.durationSeconds - b.durationSeconds) > 0.002) return false
        if (a.discontinuityBefore != b.discontinuityBefore) return false
        if (a.byteSpan != b.byteSpan) return false
        if ((a.key != null) != (b.key != null)) return false
        if (a.iv != b.iv) return false
        if ((a.keyEpoch != oldEpoch) != (b.keyEpoch != freshEpoch)) return false
        if ((a.init != null) != (b.init != null)) return false
        if (a.initByteSpan != b.initByteSpan) return false
        oldEpoch = a.keyEpoch
        freshEpoch = b.keyEpoch
    }
    return true
}
