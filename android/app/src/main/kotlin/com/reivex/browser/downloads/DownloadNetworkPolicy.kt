package com.reivex.browser.downloads

import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.util.Locale

/**
 * Destination policy for URLs the user did not type themselves.
 *
 * Compatibility decision (documented on purpose): a URL the user explicitly
 * chose as the job origin may point at the LAN (NAS, home server, router UI
 * download, `http://192.168.x.x/...`) and may use cleartext HTTP. What a
 * remote document may NOT do is steer the phone somewhere else on the LAN:
 * playlist segments/keys, DASH parts, Metalink mirrors, probes of derived
 * resources and cross-host redirects must resolve exclusively to public
 * addresses. That closes the SSRF / DNS-rebinding hole (a public playlist or
 * redirect naming `127.0.0.1`, `192.168.1.1` or a hostname that resolves
 * there) without breaking the owner's local-network downloads.
 *
 * The range table extends the anti-SSRF check the RSS feeds already had
 * (`FeedRepository`): CGNAT, documentation/benchmarking ranges, NAT64/6to4/
 * Teredo embeddings of private IPv4, unique-local/link-local IPv6 and the
 * encoded IPv4 spellings (`2130706433`, `0x7f000001`, `0177.0.0.1`, `127.1`)
 * that URL parsers and resolvers happily accept for loopback.
 */
internal object DownloadNetworkPolicy {

    /** Hostnames that are local by definition, whatever DNS claims. */
    fun isLocalHostname(host: String): Boolean {
        val name = host.lowercase(Locale.ROOT).trim().trimEnd('.').removeSurrounding("[", "]")
        return name == "localhost" || name.endsWith(".localhost") ||
            name.endsWith(".local") || name.endsWith(".internal") ||
            name.endsWith(".home.arpa") || name.endsWith(".lan") || name.endsWith(".home")
    }

    /**
     * Parses every IPv4 spelling inet_aton accepts: dotted decimal, fewer
     * than four parts (`127.1`), a single 32-bit number, hex (`0x7f000001`)
     * and octal (`0177.0.0.1`). Returns null when [host] is not numeric.
     */
    fun parseLooseIpv4(host: String): ByteArray? {
        val name = host.trim().trimEnd('.')
        if (name.isEmpty() || name.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' && it != '.' && it != 'x' && it != 'X' }) return null
        val parts = name.split('.')
        if (parts.size > 4 || parts.any { it.isEmpty() }) return null
        val values = parts.map { part ->
            val parsed = when {
                part.startsWith("0x", true) -> part.drop(2).takeIf { it.isNotEmpty() }?.toLongOrNull(16)
                part.length > 1 && part.startsWith("0") -> part.toLongOrNull(8)
                else -> part.toLongOrNull(10)
            } ?: return null
            if (parsed < 0) return null
            parsed
        }
        // inet_aton semantics: all but the last part are single bytes; the
        // last part fills the remaining bytes big-endian.
        val bytes = ByteArray(4)
        for (index in 0 until values.lastIndex) {
            if (values[index] > 255) return null
            bytes[index] = values[index].toByte()
        }
        val remaining = 4 - values.lastIndex
        var last = values.last()
        if (last >= (1L shl (8 * remaining))) return null
        for (index in 3 downTo values.lastIndex) {
            bytes[index] = (last and 0xff).toByte()
            last = last ushr 8
        }
        return bytes
    }

    /** True when [host] is an IP literal (any spelling) or local name that is not public. */
    fun isNonPublicLiteral(host: String): Boolean {
        if (isLocalHostname(host)) return true
        parseLooseIpv4(host)?.let { return !isPublicIpv4(it) }
        val name = host.trim().removeSurrounding("[", "]")
        if (name.contains(':')) {
            val address = runCatching { InetAddress.getByName(name) }.getOrNull() ?: return true
            return !isPublicAddress(address)
        }
        return false
    }

    fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress ||
            address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress
        ) return false
        val bytes = address.address
        return when (bytes.size) {
            4 -> isPublicIpv4(bytes)
            16 -> isPublicIpv6(bytes)
            else -> false
        }
    }

    private fun isPublicIpv4(bytes: ByteArray): Boolean {
        val a = bytes[0].toInt() and 0xff
        val b = bytes[1].toInt() and 0xff
        val c = bytes[2].toInt() and 0xff
        return when {
            a == 0 || a == 10 || a == 127 || a >= 224 -> false // this-net, private, loopback, multicast/reserved
            a == 100 && b in 64..127 -> false // CGNAT 100.64.0.0/10
            a == 169 && b == 254 -> false // link-local
            a == 172 && b in 16..31 -> false // private
            a == 192 && b == 0 && c == 0 -> false // 192.0.0.0/24 IETF special registry
            a == 192 && b == 0 && c == 2 -> false // TEST-NET-1
            a == 192 && b == 88 && c == 99 -> false // 6to4 relay anycast (deprecated)
            a == 192 && b == 168 -> false // private
            a == 198 && b in 18..19 -> false // benchmarking 198.18.0.0/15
            a == 198 && b == 51 && c == 100 -> false // TEST-NET-2
            a == 203 && b == 0 && c == 113 -> false // TEST-NET-3
            else -> true
        }
    }

    private fun isPublicIpv6(bytes: ByteArray): Boolean {
        val u = IntArray(16) { bytes[it].toInt() and 0xff }
        // IPv4-mapped ::ffff:a.b.c.d and IPv4-compatible ::a.b.c.d.
        if (u.take(10).all { it == 0 } && ((u[10] == 0xff && u[11] == 0xff) || (u[10] == 0 && u[11] == 0))) {
            return isPublicIpv4(bytes.copyOfRange(12, 16))
        }
        if ((u[0] and 0xfe) == 0xfc) return false // unique-local fc00::/7
        if (u[0] == 0xfe && (u[1] and 0xc0) == 0x80) return false // link-local fe80::/10
        if (u[0] == 0xff) return false // multicast
        if (u[0] == 0x20 && u[1] == 0x01 && u[2] == 0x0d && u[3] == 0xb8) return false // documentation 2001:db8::/32
        if (u[0] == 0x20 && u[1] == 0x01 && u[2] == 0x00 && u[3] == 0x02) return false // benchmarking 2001:2::/48
        // NAT64 well-known/local-use prefixes embed the IPv4 destination.
        if (u[0] == 0x00 && u[1] == 0x64 && u[2] == 0xff && u[3] == 0x9b) {
            return isPublicIpv4(bytes.copyOfRange(12, 16))
        }
        // 6to4 2002::/16 embeds the IPv4 relay in bytes 2..5.
        if (u[0] == 0x20 && u[1] == 0x02) return isPublicIpv4(bytes.copyOfRange(2, 6))
        // Teredo 2001:0000::/32 tunnels to an obfuscated IPv4; never a media CDN.
        if (u[0] == 0x20 && u[1] == 0x01 && u[2] == 0x00 && u[3] == 0x00) return false
        return true
    }

    /**
     * Resolves [host] and requires every answer to be public. Returns the
     * validated addresses so the caller can pin the connection to them
     * (OkHttp `Dns`), which is what actually closes the rebinding race
     * between check and connect. Throws [IOException] on any non-public
     * answer, so a mixed public+private answer set is rejected whole.
     */
    fun resolvePublicAddresses(host: String): List<InetAddress> {
        if (isNonPublicLiteral(host)) {
            throw IOException("Destino de rede local bloqueado para recurso indicado por documento remoto.")
        }
        parseLooseIpv4(host)?.let { return listOf(InetAddress.getByAddress(host, it)) }
        val addresses = InetAddress.getAllByName(host).toList()
        if (addresses.isEmpty() || !addresses.all(::isPublicAddress)) {
            throw IOException("O destino resolve para um endereço de rede privada e foi bloqueado.")
        }
        return addresses
    }

    /**
     * Owner decision (2026-12-20): media resources named by an HTTPS
     * manifest (HLS segments/variants/init, DASH segments/init) MAY use
     * cleartext HTTP, because many CDNs serve an HTTPS playlist pointing at
     * HTTP segments and refusing them broke legitimate downloads. This only
     * validates that both URLs are well-formed HTTP/HTTPS. Encryption keys
     * are NOT covered here: they go through
     * [DownloadHttp.validateSensitiveResourceUrl] and an HTTPS playlist's
     * AES key is still never fetched over cleartext, redirect included.
     * Anti-SSRF/public-address checks for derived resources are unchanged.
     */
    fun validateManifestResourceUrl(effectiveManifestUrl: String, resourceUrl: String) {
        DownloadHttp.validateUrl(effectiveManifestUrl)
        DownloadHttp.validateUrl(resourceUrl)
    }

    fun isHttps(url: String): Boolean =
        runCatching { URI(url.trim()).scheme.equals("https", true) }.getOrDefault(false)
}
