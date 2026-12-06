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

private fun torrentContentUri(uri: Uri): Boolean = uri.scheme == "content" &&
    uri.isHierarchical && !uri.encodedAuthority.isNullOrBlank() && uri.toString().length <= MAX_TORRENT_MAGNET_CHARS

@Suppress("DEPRECATION")
private fun torrentStreamUri(intent: Intent): Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
else intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
