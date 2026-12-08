package com.reivex.browser.filehub.ftps

import java.net.IDN
import java.net.URI
import java.util.Locale

internal enum class FtpsProblem {
    SETTINGS, TLS, AUTH, DIRECTORY, LISTING, CHANGED, TRANSFER, STORAGE, TIMEOUT,
}

internal class FtpsReadException(val problem: FtpsProblem) : java.io.IOException()

internal data class FtpsEndpoint private constructor(val host: String, val port: Int, val directory: String) {
    companion object {
        fun parse(hostText: String, portText: String, directory: String): FtpsEndpoint? {
            val rawHost = hostText.trim()
            if (rawHost.length !in 1..253 || rawHost.any { it.isISOControl() || it in "/\\@?#% " }) return null
            val host = if (':' in rawHost) {
                val literal = rawHost.removePrefix("[").removeSuffix("]")
                if (!literal.matches(Regex("[0-9a-fA-F:.]+"))) return null
                if (runCatching { URI("https://[$literal]/").host }.getOrNull() == null) return null
                literal.lowercase(Locale.ROOT)
            } else {
                val ascii = runCatching { IDN.toASCII(rawHost, IDN.USE_STD3_ASCII_RULES) }.getOrNull()
                    ?.lowercase(Locale.ROOT)?.removeSuffix(".") ?: return null
                if (ascii.length !in 1..253 || ascii.split('.').any { it.length !in 1..63 }) return null
                ascii
            }
            val port = portText.trim().takeIf { it.matches(Regex("[0-9]{1,5}")) }?.toIntOrNull()
                ?.takeIf { it in 1..65_535 } ?: return null
            if (directory.toByteArray(Charsets.UTF_8).size !in 1..4096 || !directory.startsWith('/')) return null
            if (directory.endsWith("//")) return null
            val path = if (directory == "/") directory else directory.removeSuffix("/")
            if (path != "/" && path.drop(1).split('/').let { it.size > 32 || !it.all(::ftpsLiteralName) }) return null
            return FtpsEndpoint(host, port, path)
        }
    }
}

internal const val FTPS_MAX_FILE = 256L * 1024 * 1024
internal const val FTPS_MAX_LISTING_BYTES = 256 * 1024
internal const val FTPS_MAX_LISTING_RECORDS = 1500

internal fun ftpsLiteralName(value: String): Boolean =
    value.isNotBlank() && value == value.trim() && !value.startsWith('-') &&
        value !in setOf(".", "..") && value.toByteArray(Charsets.UTF_8).size <= 240 &&
        value.none { it.isISOControl() || it.category == CharCategory.FORMAT || it in "/\\[]:<>\"|?*" }

internal fun ftpsCredential(value: String): Boolean =
    value.isNotBlank() && value.toByteArray(Charsets.UTF_8).size <= 256 && value.none(Char::isISOControl)

internal fun ftpsPassivePort(port: Int, controlPort: Int): Boolean = port in 1024..65_535 && port != controlPort

/** Only typed direct children; no untyped LIST fallback. */
internal sealed interface FtpsEntry { val name: String }
internal data class FtpsFile(override val name: String, val size: Long, val modified: String?) : FtpsEntry
internal data class FtpsFolder(override val name: String) : FtpsEntry

internal fun ftpsEntryFromMlsd(line: String): FtpsEntry? {
    val space = line.indexOf(' ')
    if (space !in 1..1024) return null
    val name = line.substring(space + 1)
    if (!ftpsLiteralName(name)) return null
    val factsText = line.substring(0, space)
    if (!factsText.endsWith(';')) return null
    val pairs = factsText.dropLast(1).split(';', limit = 41)
    if (pairs.size > 40) return null
    val facts = linkedMapOf<String, String>()
    for (segment in pairs) {
        val position = segment.indexOf('=')
        if (position <= 0 || segment.any(Char::isISOControl)) return null
        val key = segment.substring(0, position).lowercase(Locale.ROOT)
        if (facts.put(key, segment.substring(position + 1)) != null) return null
    }
    // Reject listed link indicators instead of assuming the server exposes link targets as safe.
    if (facts.keys.any { it.contains("slink") || it.contains("symlink") }) return null
    if (facts["type"].equals("dir", ignoreCase = true)) return FtpsFolder(name)
    if (!facts["type"].equals("file", ignoreCase = true)) return null
    val size = facts["size"]?.takeIf { it.matches(Regex("[0-9]{1,18}")) }?.toLongOrNull()
        ?.takeIf { it in 0..FTPS_MAX_FILE } ?: return null
    val modified = facts["modify"]?.takeIf { it.matches(Regex("[0-9]{14}(\\.[0-9]{1,9})?")) }
    return FtpsFile(name, size, modified)
}

/** FTP paths are POSIX-like. Only reviewed names can add a child to the explicit root. */
internal fun ftpsDirectoryPath(endpoint: FtpsEndpoint, children: List<String>): String? {
    if (children.size > 32 || !children.all(::ftpsLiteralName)) return null
    if (children.isEmpty()) return endpoint.directory
    return (endpoint.directory.trimEnd('/') + "/" + children.joinToString("/"))
        .takeIf { it.toByteArray(Charsets.UTF_8).size <= 4096 }
}
