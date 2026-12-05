package com.reivex.browser.nearby

import android.util.Base64
import java.net.Inet4Address
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom

internal object NearbySecurityPolicy {
    const val MAX_FILE_BYTES = 256L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024
    const val MAX_TEXT_BYTES = 16 * 1024
    const val MAX_FILE_NAME_CHARS = 160
    const val MAX_DEVICE_NAME_CHARS = 48
    const val MAX_ITEMS = 300
    const val PAIR_CODE_LIFETIME_MS = 5 * 60 * 1000L
    const val SESSION_LIFETIME_MS = 45 * 60 * 1000L

    fun newPairingCode(random: SecureRandom = SecureRandom()): String =
        random.nextInt(1_000_000).toString().padStart(6, '0')

    fun newSecret(random: SecureRandom = SecureRandom(), bytes: Int = 32): String {
        val value = ByteArray(bytes)
        random.nextBytes(value)
        return Base64.encodeToString(value, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    fun isPrivateLanAddress(address: Inet4Address): Boolean {
        val bytes = address.address.map { it.toInt() and 0xff }
        return when {
            bytes[0] == 10 -> true
            bytes[0] == 172 && bytes[1] in 16..31 -> true
            bytes[0] == 192 && bytes[1] == 168 -> true
            bytes[0] == 169 && bytes[1] == 254 -> true
            else -> false
        }
    }

    fun expectedHost(address: Inet4Address, port: Int): String = "${address.hostAddress}:$port"

    fun isSameIpv4Subnet(local: Inet4Address, remote: Inet4Address, prefixLength: Int): Boolean {
        if (prefixLength !in 1..32) return false
        var remaining = prefixLength
        val localBytes = local.address
        val remoteBytes = remote.address
        for (index in 0..3) {
            val bits = remaining.coerceIn(0, 8)
            val mask = if (bits == 0) 0 else (0xff shl (8 - bits)) and 0xff
            if (((localBytes[index].toInt() and 0xff) and mask) !=
                ((remoteBytes[index].toInt() and 0xff) and mask)) return false
            remaining -= bits
        }
        return true
    }


    fun validHost(received: String?, expected: String): Boolean =
        received != null && received.length <= 128 && received.equals(expected, ignoreCase = true)

    fun validOrigin(received: String?, expectedHost: String): Boolean =
        received != null && received.length <= 180 && received == "https://$expectedHost"

    fun matchesBearer(received: String?, expected: String): Boolean {
        if (received == null || received.length > 128) return false
        return MessageDigest.isEqual(
            received.toByteArray(StandardCharsets.UTF_8),
            expected.toByteArray(StandardCharsets.UTF_8),
        )
    }

    /** Decode a percent-encoded, header-safe file name; paths are reduced to the last component. */
    fun decodeAndSanitizeFileName(encoded: String?): String? {
        if (encoded == null || encoded.length > 1_024) return null
        val decoded = try {
            URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
        } catch (_: IllegalArgumentException) {
            return null
        }
        return sanitizeFileName(decoded)
    }

    fun sanitizeFileName(input: String): String? {
        if (input.length > 4_096) return null
        val leaf = input.replace('\\', '/').substringAfterLast('/')
        val clean = buildString {
            leaf.forEach { ch ->
                if (!ch.isISOControl() && ch !in listOf('/', '\\', ':')) append(ch)
            }
        }.trim().take(MAX_FILE_NAME_CHARS).trimEnd('.', ' ')
        return clean.takeIf { it.isNotBlank() && it != "." && it != ".." }
    }

    fun sanitizeDeviceName(input: String?): String {
        val clean = NearbyDeviceIdentityPolicy.sanitizeName(input)
        return clean.ifBlank { "Dispositivo" }
    }

    fun validTransferPath(path: String): Boolean =
        path == "/" || path == "/api/pair" || path == "/api/offers" ||
            path == "/api/v1/queue-status" ||
            path == "/api/upload" || path == "/api/text" || path == "/api/disconnect" ||
            path.startsWith("/api/offers/") || path.startsWith("/transfer/")

    fun validApiGetAccess(origin: String?, fetchSite: String?, expectedHost: String): Boolean {
        if (origin != null && !validOrigin(origin, expectedHost)) return false
        if (fetchSite != null && fetchSite.lowercase() != "same-origin") return false
        return true
    }

    fun validPairCode(input: String?): Boolean = input != null && input.length == 6 && input.all { it in '0'..'9' }

    fun validPairingToken(input: String?): Boolean =
        input != null && input.length == 43 && input.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }
}
