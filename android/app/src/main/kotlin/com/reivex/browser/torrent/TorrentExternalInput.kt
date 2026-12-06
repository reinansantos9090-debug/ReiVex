package com.reivex.browser.torrent

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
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

internal data class IndexedTorrentReference(val magnet: String, val memberIndex: Int?) {
    override fun toString(): String = "IndexedTorrentReference(redacted)"
}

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
    val index = indexText?.let { singleExternalMemberIndex(it) ?: return null }
    // The explicit Nuvio scheme and engine define the algorithm; unlike a
    // free-form hash field here a 64-digit value unambiguously means BT v2.
    val token = if (hash.length == 64) "urn:btmh:1220" + hash.lowercase(Locale.ROOT) else hash
    val magnet = reviewableTorrentMagnet(token, allowBareInfoHash = true) ?: return null
    return IndexedTorrentReference(magnet, index)
}


/** The fork uses a single BEP 53 member. Never turn an unsupported selection into “all”. */
internal fun indexedExternalMagnet(input: String, hints: List<String>): IndexedTorrentReference? = runCatching {
    if (input.length !in 1..MAX_TORRENT_MAGNET_CHARS || input.any(Char::isISOControl)) return null
    val uri = URI(input)
    if (!uri.scheme.equals("magnet", true) || !uri.isOpaque || uri.rawFragment != null) return null
    val query = uri.rawSchemeSpecificPart.takeIf { it.startsWith('?') }?.drop(1) ?: return null
    val fields = query.split('&', limit = 97).also { if (it.size > 96) return null }
    fun decode(value: String) = URLDecoder.decode(value, Charsets.UTF_8.name())
    val names = fields.map { decode(it.substringBefore('=')).lowercase(Locale.ROOT) }
    val selection = fields.filterIndexed { i, _ -> names[i] == "so" }.singleOrNull() ?: return null
    val memberIndex = singleExternalMemberIndex(decode(selection.substringAfter('=', ""))) ?: return null
    val source = "magnet:?" + fields.filterIndexed { i, _ -> names[i] != "so" && names[i] != "tr" }.joinToString("&")
    val base = reviewableTorrentMagnet(source, allowBareInfoHash = false) ?: return null
    val trackers = fields.filterIndexed { i, _ -> names[i] == "tr" }.mapNotNull {
        runCatching { decode(it.substringAfter('=', "")) }.getOrNull()
    }
    withExternalTrackerHints(IndexedTorrentReference(base, memberIndex), trackers + hints)
}.getOrNull()

internal fun withExternalTrackerHints(reference: IndexedTorrentReference, hints: List<String>): IndexedTorrentReference {
    if (hints.isEmpty()) return reference
    val source = torrentMagnetInput(reference.magnet) ?: return reference
    var result = source.source
    val accepted = source.trackers.toMutableSet()
    for (tracker in hints.take(64)) {
        if (accepted.size >= 32) break
        if (!externalTrackerAllowed(tracker) || !accepted.add(tracker)) continue
        val parameter = "&tr=" + URLEncoder.encode(tracker, Charsets.UTF_8.name())
        if (parameter.length > MAX_TORRENT_MAGNET_CHARS - result.length) continue
        val candidate = result + parameter
        if (torrentMagnetInput(candidate) != null) result = candidate
    }
    return reference.copy(magnet = result)
}

internal fun identityOnlyMagnet(magnet: String): String? =
    torrentMagnetInput(magnet)?.identities?.joinToString("&", prefix = "magnet:?") { identity ->
        val prefix = if (identity.algorithm == "btmh") "1220" else ""
        "xt=urn:${identity.algorithm}:$prefix${identity.hex}"
    }

private fun singleExternalMemberIndex(value: String): Int? =
    value.takeIf { it.matches(Regex("[0-9]{1,5}")) }?.toIntOrNull()
        ?.takeIf { it in 0 until TorrentFilePriorityPolicy.MAX_FILES }

/** Imported hints are optional: no literal local hosts, passkeys or opaque paths to persist. */
private fun externalTrackerAllowed(value: String): Boolean {
    if (value.length !in 1..512 || value.any { it.isISOControl() || it.isWhitespace() } || !torrentTrackerAllowed(value)) return false
    val uri = runCatching { URI(value) }.getOrNull() ?: return false
    val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
    return uri.port in -1..65535 && uri.port != 0 && uri.rawQuery == null &&
        uri.rawPath.orEmpty() in setOf("", "/", "/announce", "/announce/", "/announce.php") &&
        host.contains('.') && host.substringAfterLast('.').any { it in 'a'..'z' } &&
        host.substringAfterLast('.') !in setOf("localhost", "local", "lan", "internal", "home", "arpa", "onion")
}


internal fun incomingTorrentMembers(files: List<TorrentMember>, index: Int?): List<TorrentMember> {
    val meaningful = files.filter { it.length > 0 && !it.symbolicLink }
    return if (index == null) meaningful else listOfNotNull(meaningful.singleOrNull { it.index == index })
}

/** Only reviewed public-looking hints are passed into an automatic metadata lookup. */
internal class TorrentHandoffReference(
    val magnet: String,
    val identityMagnet: String,
    val memberIndex: Int?,
    val nameHint: String?,
    val trackerHosts: List<String>,
) {
    override fun toString() = "TorrentHandoffReference(redacted)"
}

internal fun handoffTorrentReference(reference: IndexedTorrentReference): TorrentHandoffReference? {
    val parsed = torrentMagnetInput(reference.magnet) ?: return null
    val identity = identityOnlyMagnet(reference.magnet) ?: return null
    val nameHints = URI(parsed.source).rawSchemeSpecificPart.drop(1).split('&', limit = 97).mapNotNull { field ->
        val key = URLDecoder.decode(field.substringBefore('='), Charsets.UTF_8.name())
        if (!key.equals("dn", true)) null else
            URLDecoder.decode(field.substringAfter('=', ""), Charsets.UTF_8.name())
    }
    val source = withExternalTrackerHints(IndexedTorrentReference(identity, reference.memberIndex), parsed.trackers)
    val allowed = torrentMagnetInput(source.magnet) ?: return null
    return TorrentHandoffReference(source.magnet, identity, reference.memberIndex,
        nameHints.singleOrNull()?.let(::safeTorrentHandoffLabel)?.takeIf(String::isNotBlank),
        allowed.trackers.mapNotNull { URI(it).host }.distinct())
}

internal fun safeTorrentHandoffLabel(value: String): String = value.filterNot {
    it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt()
}.trim().take(160)

internal fun handoffTorrentMembers(manifest: TorrentManifest, memberIndex: Int?): List<TorrentMember> =
    incomingTorrentMembers(manifest.files, memberIndex).takeIf { list -> memberIndex == null ||
        list.singleOrNull()?.index == memberIndex }.orEmpty()
