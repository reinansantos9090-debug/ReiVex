package com.reivex.browser.torrent

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

internal const val MAX_TORRENT_MAGNET_CHARS = 16_384
internal const val MAX_TORRENT_METADATA_BYTES = 4 * 1024 * 1024
private const val MAX_TORRENT_FILES = 2048
internal const val MAX_TORRENT_BYTES = 4L * 1024 * 1024 * 1024 * 1024
private val sha1Hex = Regex("[a-fA-F0-9]{40}")
private val sha256Hex = Regex("[a-fA-F0-9]{64}")

internal data class TorrentIdentity(val algorithm: String, val hex: String) {
    fun storedValue() = "$algorithm:$hex"

    companion object {
        fun parse(value: String): TorrentIdentity? {
            val algorithm = value.substringBefore(':').lowercase(Locale.ROOT)
            val hex = value.substringAfter(':', "")
            val pattern = when (algorithm) {
                "btih" -> sha1Hex
                "btmh" -> sha256Hex
                else -> return null
            }
            return if (pattern.matches(hex)) TorrentIdentity(algorithm, hex.lowercase(Locale.ROOT)) else null
        }
    }
}

internal class TorrentMagnetInput(val identities: Set<TorrentIdentity>, val source: String, val trackers: List<String>) {
    // Trackers may carry credentials. Never include the original URL in logs.
    override fun toString(): String = "TorrentMagnetInput"
}

internal fun torrentMagnetInput(input: String): TorrentMagnetInput? = runCatching {
    val raw = input.trim()
    if (raw.length !in 1..MAX_TORRENT_MAGNET_CHARS || raw.any(Char::isISOControl)) return null
    val uri = URI(raw)
    if (!uri.scheme.equals("magnet",true) || uri.rawFragment != null || !uri.isOpaque) return null
    val query = uri.rawSchemeSpecificPart.takeIf { it.startsWith('?') }?.drop(1) ?: return null
    val fields = query.split('&', limit = 97)
    if (fields.size > 96) return null
    fun decode(value: String): String = URLDecoder.decode(value,StandardCharsets.UTF_8.name())
    val parameters = fields.map { decode(it.substringBefore('=')).lowercase(Locale.ROOT) to decode(it.substringAfter('=', "")) }
    if (parameters.any { (key, _) -> key in setOf("x.pe", "x.gt", "so") }) return null
    val trackers = parameters.filter { it.first == "tr" }.map { it.second }.distinct()
    if (trackers.size > 32 || trackers.any { !torrentTrackerAllowed(it) }) return null
    val hashes = parameters.mapNotNull { (key, xt) ->
        if (key != "xt") return@mapNotNull null
        when {
            xt.startsWith("urn:btih:",true) -> {
                val token = xt.drop(9)
                val hex = if (sha1Hex.matches(token)) token.lowercase(Locale.ROOT) else base32Sha1(token)
                TorrentIdentity("btih",hex ?: return null)
            }
            xt.startsWith("urn:btmh:",true) -> {
                val token = xt.drop(9)
                if (!token.startsWith("1220")) return null
                TorrentIdentity.parse("btmh:" + token.drop(4)) ?: return null
            }
            else -> null
        }
    }.toSet()
    if (hashes.isEmpty() || hashes.groupingBy { it.algorithm }.eachCount().values.any { it > 1 }) return null
    // Web-seed params (ws/as/xs) are common and harmless once stripped:
    // accept the magnet but never forward them to the native engine.
    val clean = "magnet:?" + fields.filterIndexed { i, _ -> parameters[i].first !in setOf("ws", "as", "xs") }.joinToString("&")
    TorrentMagnetInput(hashes,clean,trackers)
}.getOrNull()

/** Previews do not join LAN discovery or add other trackers before knowing privacy. */
internal fun canStartMagnetMetadataDiscovery(input: TorrentMagnetInput, dhtEnabled: Boolean): Boolean =
    dhtEnabled || input.trackers.isNotEmpty()

internal class TorrentMetadataDiscoveryUnavailable : java.io.IOException(
    "O link não inclui rastreadores e a descoberta DHT está desativada. Use um magnet com rastreador ou ative DHT nas configurações de torrent.",
)

internal fun torrentTrackerAllowed(url: String): Boolean = runCatching {
    val uri = URI(url)
    uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https", "udp") &&
        !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.rawFragment == null
}.getOrDefault(false)

private fun base32Sha1(token: String): String? {
    if (token.length != 32) return null
    var accumulator = 0
    var bits = 0
    val output = StringBuilder(40)
    val digits = "0123456789abcdef"
    for (char in token.uppercase(Locale.ROOT)) {
        val value = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(char)
        if (value < 0) return null
        accumulator = (accumulator shl 5) or value
        bits += 5
        if (bits >= 8) {
            bits -= 8
            val byte = (accumulator shr bits) and 255
            output.append(digits[byte shr 4]).append(digits[byte and 15])
        }
    }
    return output.toString().takeIf { it.length == 40 && bits == 0 }
}

internal data class TorrentMember(
    val path: String,
    val length: Long,
    val symbolicLink: Boolean = false,
    /** Original file_storage index (padding files can make this differ from display-list position). */
    val index: Int = -1,
    /** Offset in the validated torrent payload, including pieces shared with adjacent files. */
    val fileOffset: Long = 0L,
)

internal fun selectTorrentMembers(files: List<TorrentMember>, selectedIndices: Set<Int>?): List<TorrentMember> {
    require(torrentFilePlanIsSafe(files)) { "Arquivos do torrent inválidos." }
    if (selectedIndices == null) return files
    require(selectedIndices.isNotEmpty()) { "Selecione pelo menos um arquivo." }
    val available = files.mapTo(hashSetOf()) { it.index }
    require(selectedIndices.all { it in available }) { "A seleção de arquivos não corresponde ao torrent." }
    val selected = files.filter { it.index in selectedIndices }
    require(selected.any { it.length > 0L }) { "Selecione pelo menos um arquivo com dados." }
    return selected
}

internal fun torrentFilePlanIsSafe(members: List<TorrentMember>): Boolean {
    if (members.size !in 1..MAX_TORRENT_FILES) return false
    val files = hashSetOf<String>()
    val folders = hashSetOf<String>()
    var bytes = 0L
    for ((path,length,symbolicLink) in members) {
        if (symbolicLink || length !in 0..(MAX_TORRENT_BYTES - bytes) || path.length !in 1..1024) return false
        val parts = path.split('/')
        if (parts.size > 32 || parts.any { part ->
                part.length !in 1..180 || part in setOf(".","..") || part != part.trim() ||
                    part.any { char -> char == '\\' || char == ':' || char.isISOControl() }
            }) return false
        val canonical = path.lowercase(Locale.ROOT)
        if (canonical in folders || !files.add(canonical)) return false
        var slash = canonical.indexOf('/')
        while (slash >= 0) {
            val directory = canonical.substring(0,slash)
            if (directory in files) return false
            folders += directory
            slash = canonical.indexOf('/',slash+1)
        }
        bytes += length
    }
    return bytes > 0L
}

/** Binds descriptor trackers and file indices to the exact bytes the user reviewed. */
internal fun torrentDescriptorRevision(bytes: ByteArray): String = java.security.MessageDigest
    .getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
