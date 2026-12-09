package com.reivex.browser.torrent

import android.content.Intent
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

internal class TorrentHandoff(
    val magnet: String,
    val memberIndex: Int?,
    val displayTitle: String?,
)

/** Null marks an unavailable requested member. An empty set awaits a choice in the picker. */
internal fun initialTorrentReviewSelection(
    files: List<TorrentMember>, memberIndex: Int?, requireExplicitSelection: Boolean,
): Set<Int>? {
    if (memberIndex != null) {
        return files.firstOrNull { it.index == memberIndex && it.length > 0L }?.let { setOf(it.index) }
    }
    if (requireExplicitSelection) return emptySet()
    return files.filter { it.length > 0L }.mapTo(linkedSetOf()) { it.index }
}

internal fun torrentHandoffDisplayTitle(raw: String?): String? = raw?.take(160)
    ?.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
    ?.trim()?.takeIf { it.isNotEmpty() }

internal fun torrentHandoffReference(raw: String): IndexedTorrentReference? {
    nuvioTorrentReference(raw)?.let { return it }
    return runCatching {
        if (raw.length > MAX_TORRENT_MAGNET_CHARS || raw.any(Char::isISOControl)) return null
        val uri = URI(raw.trim())
        if (!uri.scheme.equals("magnet", true) || !uri.isOpaque || uri.rawFragment != null) return null
        val query = uri.rawSchemeSpecificPart.takeIf { it.startsWith('?') }?.drop(1) ?: return null
        val fields = query.split('&', limit = 97)
        if (fields.size > 96) return null
        var index: Int? = null
        val allowed = fields.filter { field ->
            if (!decodeHandoffField(field.substringBefore('=')).equals("so", true)) return@filter true
            // Interpret a singleton index only. Never forward so to the engine or
            // silently fall back to the entire torrent for a range/invalid selection.
            if (index != null) return null
            val value = decodeHandoffField(field.substringAfter('=', ""))
            index = value.takeIf { it.matches(Regex("[0-9]{1,5}")) }?.toIntOrNull()
                ?.takeIf { it in 0 until TorrentFilePriorityPolicy.MAX_FILES } ?: return null
            false
        }
        val magnet = reviewableTorrentMagnet("magnet:?" + allowed.joinToString("&"), false) ?: return null
        IndexedTorrentReference(magnet, index)
    }.getOrNull()
}

internal fun torrentHandoffFromIntent(intent: Intent): TorrentHandoff? = runCatching {
    if (intent.action != Intent.ACTION_VIEW || (intent.type != null && !intent.type.orEmpty().startsWith("video/"))) return null
    val reference = torrentHandoffReference(intent.dataString ?: return null) ?: return null
    val urlTitle = URI(reference.magnet).rawSchemeSpecificPart.removePrefix("?").split('&')
        .firstOrNull { decodeHandoffField(it.substringBefore('=')).equals("dn", true) }
        ?.let { decodeHandoffField(it.substringAfter('=', "")) }
    TorrentHandoff(reference.magnet, reference.memberIndex,
        torrentHandoffDisplayTitle(intent.getCharSequenceExtra(Intent.EXTRA_TITLE)?.toString())
            ?: torrentHandoffDisplayTitle(urlTitle))
}.getOrNull()

private fun decodeHandoffField(raw: String) = URLDecoder.decode(raw, StandardCharsets.UTF_8.name())
