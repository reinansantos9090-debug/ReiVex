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
     * Multi-label public suffixes (a curated subset of the Public Suffix
     * List: common ccTLD second levels plus private suffixes whose
     * subdomains are separate tenants, e.g. one CloudFront distribution
     * must not set cookies for, or receive credential-like headers meant
     * for, another). Unknown suffixes fall back to the last two labels,
     * which is the conservative direction for the callers here: it can
     * only split one site into two registrable domains, never merge two
     * tenants, except under a multi-label suffix missing from this table.
     */
    private val multiLabelPublicSuffixes = setOf(
        "com.br", "net.br", "org.br", "gov.br", "edu.br", "mil.br", "art.br",
        "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "net.uk",
        "com.au", "net.au", "org.au", "edu.au", "gov.au",
        "co.jp", "or.jp", "ne.jp", "ac.jp", "go.jp",
        "com.cn", "net.cn", "org.cn", "gov.cn", "com.tw", "org.tw", "net.tw",
        "co.kr", "or.kr", "ne.kr", "com.mx", "org.mx", "com.ar", "net.ar",
        "com.co", "net.co", "co.in", "com.in", "net.in", "org.in",
        "com.sg", "net.sg", "com.hk", "org.hk", "co.nz", "org.nz", "net.nz",
        "co.za", "org.za", "com.tr", "org.tr", "com.pl", "net.pl", "org.pl",
        "com.ru", "net.ru", "org.ru", "com.ua", "com.vn", "com.ph",
        "co.id", "or.id", "co.th", "ac.th", "com.my", "net.my",
        "com.pe", "com.ve", "com.cl", "com.ec", "com.py", "com.uy",
        "co.il", "org.il", "com.eg", "com.pk", "com.bd", "com.np",
        "github.io", "gitlab.io", "appspot.com", "firebaseapp.com",
        "cloudfront.net", "s3.amazonaws.com", "azurewebsites.net",
        "herokuapp.com", "netlify.app", "vercel.app", "pages.dev",
        "workers.dev", "blogspot.com", "wordpress.com",
    )

    /**
     * Registrable domain (eTLD+1) of [host], or null when [host] is a
     * single label or itself a known public suffix. IP literals are their
     * own registrable domain. Used to scope cookies and credential-like
     * custom headers to "the same site" without trusting sibling tenants.
     */
    fun registrableDomain(host: String): String? {
        val name = host.lowercase(Locale.ROOT).trim().trimEnd('.')
            .removeSurrounding("[", "]")
        if (name.isEmpty()) return null
        if (parseLooseIpv4(name) != null || name.contains(':')) return name
        val labels = name.split('.')
        if (labels.size < 2 || labels.any { it.isEmpty() }) return null
        val lastTwo = labels.takeLast(2).joinToString(".")
        if (lastTwo in multiLabelPublicSuffixes) {
            if (labels.size < 3) return null
            return labels.takeLast(3).joinToString(".")
        }
        return lastTwo
    }

    /** True when both hosts are the same host or share a registrable domain. */
    fun sameRegistrableDomain(a: String, b: String): Boolean {
        val left = a.lowercase(Locale.ROOT).trim().trimEnd('.')
        val right = b.lowercase(Locale.ROOT).trim().trimEnd('.')
        if (left == right) return left.isNotEmpty()
        val registrable = registrableDomain(left) ?: return false
        return registrable == registrableDomain(right)
    }

    /**
     * The public subset of a DNS answer, deduplicated, IPv4 first (a dead
     * IPv6 route otherwise burns the whole connect timeout before the
     * pinned connection tries the next address), capped so a hostile
     * answer cannot turn one connect into dozens of attempts.
     *
     * Mixed answers are filtered, not rejected whole: carrier/CGNAT,
     * fake-IP VPNs (198.18.0.0/15) and split-horizon DNS routinely add a
     * non-public address next to the real public one, and rejecting the
     * host broke legitimate CDNs. Filtering does not weaken anti-SSRF:
     * the connection is pinned to exactly this returned list, so a
     * non-public address from the answer is never connected to, and an
     * answer with no public address at all is still refused.
     */
    fun filterPublicAddresses(addresses: List<InetAddress>): List<InetAddress> =
        addresses.filter(::isPublicAddress)
            .distinctBy { it.address.toList() }
            .sortedBy { if (it.address.size == 4) 0 else 1 }
            .take(MAX_PINNED_ADDRESSES)

    private const val MAX_PINNED_ADDRESSES = 8

    /**
     * Resolves [host] and returns its validated public addresses so the
     * caller can pin the connection to them (OkHttp `Dns`), which is what
     * actually closes the rebinding race between check and connect.
     * Non-public answers in a mixed response are dropped (see
     * [filterPublicAddresses]); throws [IOException] when the host is a
     * non-public literal or no public address remains.
     */
    fun resolvePublicAddresses(host: String): List<InetAddress> {
        if (isNonPublicLiteral(host)) {
            throw IOException("Destino de rede local bloqueado para recurso indicado por documento remoto.")
        }
        parseLooseIpv4(host)?.let { return listOf(InetAddress.getByAddress(host, it)) }
        val addresses = filterPublicAddresses(InetAddress.getAllByName(host).toList())
        if (addresses.isEmpty()) {
            throw IOException(
                "O destino só resolve para endereços de rede privada/CGNAT e foi bloqueado. " +
                    "Se usa VPN ou DNS com fake-IP, verifique essa configuração."
            )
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

/**
 * Per-job cache of validated DNS pins. Without it every HLS segment
 * re-resolves its CDN host: slow, and a rotating GeoDNS answer can turn
 * mixed mid-download and kill the job. Only address lists that already
 * passed [DownloadNetworkPolicy.resolvePublicAddresses] are stored, so
 * the cache can never resurrect a non-public address; entries expire so a
 * long job still follows CDN rotation. Lives in memory for one job only.
 */
internal class DownloadDnsPinCache(
    private val ttlMillis: Long = 5 * 60_000L,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val entries = mutableMapOf<String, Pair<Long, List<java.net.InetAddress>>>()

    @Synchronized
    fun get(host: String): List<java.net.InetAddress>? {
        val key = host.lowercase(Locale.ROOT)
        val entry = entries[key] ?: return null
        if (nowMillis() - entry.first > ttlMillis) {
            entries.remove(key)
            return null
        }
        return entry.second
    }

    @Synchronized
    fun put(host: String, addresses: List<java.net.InetAddress>) {
        if (entries.size >= 64) entries.clear()
        entries[host.lowercase(Locale.ROOT)] = nowMillis() to addresses
    }
}
