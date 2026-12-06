package com.reivex.browser.torrent

import android.content.Intent
import android.net.Uri
import android.os.Build

internal const val TORRENT_DOCUMENT_MIME = "application/x-bittorrent"

internal fun torrentIncomingIntent(intent: Intent): Uri? = runCatching {
    val action = intent.action
    val type = intent.type
    val data = intent.data
    if (action == Intent.ACTION_VIEW && data?.scheme.equals("magnet", true)) {
        return@runCatching reviewableTorrentMagnet(data.toString(), false)?.let(Uri::parse)
    }
    if (action == Intent.ACTION_VIEW && data?.scheme.equals("torrent", true) &&
        (type == null || type.startsWith("video/"))) {
        return@runCatching data?.takeIf { nuvioTorrentReference(it.toString()) != null }
    }
    if (type == TORRENT_DOCUMENT_MIME && action == Intent.ACTION_VIEW) {
        return@runCatching data?.takeIf(::torrentContentUri)
    }
    if (action != Intent.ACTION_SEND) return@runCatching null
    val clip = intent.clipData
    if (clip != null && clip.itemCount != 1) return@runCatching null
    val item = clip?.getItemAt(0)
    if (type == TORRENT_DOCUMENT_MIME) {
        val stream = torrentStreamUri(intent)
        if (intent.hasExtra(Intent.EXTRA_STREAM) && stream == null) return@runCatching null
        val candidates = listOfNotNull(data, stream, item?.uri).distinct()
        return@runCatching candidates.singleOrNull()?.takeIf(::torrentContentUri)
    }
    if (type != "text/plain" || data != null || item?.uri != null || intent.hasExtra(Intent.EXTRA_STREAM)) {
        return@runCatching null
    }
    val texts = listOfNotNull(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString(), item?.text?.toString())
        .filter { it.isNotBlank() }.distinct()
    texts.singleOrNull()?.let { reviewableTorrentMagnet(it, false) }?.let(Uri::parse)
}.getOrNull()

internal sealed interface TorrentIncomingRequest {
    class Reference(val value: IndexedTorrentReference, val titleHint: String? = null) : TorrentIncomingRequest
    class Document(val uri: Uri) : TorrentIncomingRequest
    data object Rejected : TorrentIncomingRequest
}

internal const val EXTRA_TORRENT_TRACKERS = "torrent_trackers"

internal fun torrentIncomingRequest(intent: Intent): TorrentIncomingRequest? {
    val data = intent.data
    val titleHint = runCatching {
        intent.getCharSequenceExtra(Intent.EXTRA_TITLE)?.take(320)?.toString()
            ?.let(::safeTorrentHandoffLabel)?.takeIf(String::isNotBlank)
    }.getOrNull()
    if (intent.action == Intent.ACTION_VIEW && data?.scheme.equals("magnet", true)) {
        val address = data?.toString().orEmpty()
        // The magnet-first fork sends so=<member> and may repeat trackers in an extra.
        val indexed = indexedExternalMagnet(address, externalTrackerHints(intent))
        if (indexed != null) return TorrentIncomingRequest.Reference(indexed, titleHint)
        // The ordinary parser rejects any so parameter, including malformed selections.
    }
    val uri = torrentIncomingIntent(intent) ?: return if (intent.action == Intent.ACTION_VIEW &&
        (data?.scheme.equals("torrent", true) || data?.scheme.equals("magnet", true) ||
            intent.type == TORRENT_DOCUMENT_MIME)) TorrentIncomingRequest.Rejected else null
    return when {
        uri.scheme.equals("torrent", true) -> {
            val reference = nuvioTorrentReference(uri.toString()) ?: return TorrentIncomingRequest.Rejected
            TorrentIncomingRequest.Reference(withExternalTrackerHints(reference, externalTrackerHints(intent)), titleHint)
        }
        uri.scheme.equals("magnet", true) -> TorrentIncomingRequest.Reference(
            withExternalTrackerHints(IndexedTorrentReference(uri.toString(), null), externalTrackerHints(intent)), titleHint)
        uri.scheme == "content" -> TorrentIncomingRequest.Document(uri)
        else -> TorrentIncomingRequest.Rejected
    }
}

private fun externalTrackerHints(intent: Intent): List<String> =
    runCatching { intent.getStringArrayExtra(EXTRA_TORRENT_TRACKERS)?.asSequence()?.take(32)
        ?.filterNotNull()?.toList().orEmpty() }.getOrDefault(emptyList())

private fun torrentContentUri(uri: Uri): Boolean = uri.scheme == "content" &&
    uri.isHierarchical && !uri.encodedAuthority.isNullOrBlank() && uri.toString().length <= MAX_TORRENT_MAGNET_CHARS

@Suppress("DEPRECATION")
private fun torrentStreamUri(intent: Intent): Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
else intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
