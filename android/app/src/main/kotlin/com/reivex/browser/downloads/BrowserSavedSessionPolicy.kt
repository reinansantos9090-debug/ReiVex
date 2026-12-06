package com.reivex.browser.downloads

import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.encodeUtf8

internal data class BrowserSavedSession(
    val name: String,
    val addresses: List<String>,
)

internal data class BrowserSavedSessionPage(
    val url: String,
    val hasExternalHeaders: Boolean = false,
)

internal data class BrowserSavedSessionSavePreview(
    val session: BrowserSavedSession,
    val excludedCount: Int,
)

internal data class BrowserSavedSessionRestorePreview(
    val addressesToAppend: List<String>,
    val excludedUnsafeCount: Int,
    val omittedForCapacityCount: Int,
    val existingTabCount: Int,
    val maxTabCount: Int,
) {
    val canRestore: Boolean get() = addressesToAppend.isNotEmpty()
}

internal object BrowserSavedSessionPolicy {
    const val MAX_SESSIONS = 8
    const val MAX_TABS_PER_SESSION = MAX_NORMAL_BROWSER_TABS
    const val MAX_NAME_LENGTH = 40
    const val MAX_URL_LENGTH = 4096
    const val PREF = "browser_saved_sessions_v1"

    private val credentialPath = Regex("(?i)(?:^|/)(?:token|auth|session|signed|signature|access[_-]?token)(?:/|$)")

    fun prepareSave(
        name: String,
        pages: List<BrowserSavedSessionPage>,
    ): BrowserSavedSessionSavePreview? {
        if (name.any(Char::isISOControl)) return null
        val cleanName = name.trim().replace(Regex("\\s+"), " ")
        if (!isValidName(cleanName)) return null

        val safe = pages.take(MAX_TABS_PER_SESSION)
            .mapNotNull(::safeAddress)
        if (safe.isEmpty()) return null
        return BrowserSavedSessionSavePreview(
            BrowserSavedSession(cleanName, safe),
            excludedCount = pages.size - safe.size,
        )
    }

    /** Returns null for duplicates unless the UI explicitly confirms replacement. */
    fun upsert(
        existing: List<BrowserSavedSession>,
        replacement: BrowserSavedSession,
        replaceSameName: Boolean,
    ): List<BrowserSavedSession>? {
        if (existing.size > MAX_SESSIONS || !isValidSession(replacement)) return null
        val index = existing.indexOfFirst { it.name.equals(replacement.name, ignoreCase = true) }
        if (index >= 0 && !replaceSameName) return null
        if (index < 0 && existing.size >= MAX_SESSIONS) return null
        return existing.toMutableList().apply {
            if (index >= 0) set(index, replacement) else add(replacement)
        }
    }

    /** Preview is append-only. The caller must recheck capacity before confirmation. */
    fun previewRestore(
        session: BrowserSavedSession,
        existingTabCount: Int,
        maxTabCount: Int = MAX_NORMAL_BROWSER_TABS,
    ): BrowserSavedSessionRestorePreview {
        val safe = session.addresses.mapNotNull {
            safeAddress(BrowserSavedSessionPage(it))
        }
        val capacity = (maxTabCount - existingTabCount).coerceAtLeast(0)
        val append = safe.takeIf { it.size == session.addresses.size && it.size <= capacity }.orEmpty()
        return BrowserSavedSessionRestorePreview(
            addressesToAppend = append,
            excludedUnsafeCount = session.addresses.size - safe.size,
            omittedForCapacityCount = (safe.size - capacity).coerceAtLeast(0),
            existingTabCount = existingTabCount,
            maxTabCount = maxTabCount,
        )
    }

    private fun safeAddress(page: BrowserSavedSessionPage): String? {
        if (page.url.length !in 1..MAX_URL_LENGTH) return null
        // Reuse the current closed-tab policy: it rejects headers, credentials,
        // query/fragment state, semicolon session routes, and non-page downloads.
        return BrowserNavigationUxPolicy.closedNormalTabTarget(
            committedAddress = page.url,
            homeAddress = null,
            hasExternalHeaders = page.hasExternalHeaders,
            desktop = false,
        )?.address?.takeIf {
            val uri = URI(it)
            uri.scheme.equals("https", true) && !credentialPath.containsMatchIn(uri.path.orEmpty())
        }
    }

    private fun isValidSession(session: BrowserSavedSession): Boolean {
        if (!isValidName(session.name) ||
            session.addresses.isEmpty() ||
            session.addresses.size > MAX_TABS_PER_SESSION
        ) return false
        if (session.addresses.any { safeAddress(BrowserSavedSessionPage(it)) != it }) return false
        return true
    }

    private fun isValidName(name: String): Boolean =
        name.length in 1..MAX_NAME_LENGTH &&
            name == name.trim() &&
            name.none(Char::isISOControl) &&
            name.isNotBlank()

    internal fun validForCodec(session: BrowserSavedSession): Boolean = isValidSession(session)
}

internal object BrowserSavedSessionCodec {
    private const val HEADER = "REIVEX-SAVED-SESSIONS/1\n"
    private const val MAX_ENCODED_CHARS = 1_100_000

    fun encode(sessions: List<BrowserSavedSession>): String? {
        if (sessions.size > BrowserSavedSessionPolicy.MAX_SESSIONS ||
            sessions.any { !BrowserSavedSessionPolicy.validForCodec(it) } ||
            sessions.map { it.name.lowercase(Locale.ROOT) }.distinct().size != sessions.size
        ) return null

        val output = StringBuilder(HEADER)
        sessions.forEach { session ->
            output.append("S\t")
                .append(encodeText(session.name))
                .append('\t')
                .append(session.addresses.size)
                .append('\n')
            session.addresses.forEach { address ->
                output.append("U\t").append(encodeText(address)).append('\n')
            }
        }
        return output.toString().takeIf { it.length <= MAX_ENCODED_CHARS }
    }

    /** Corrupt or over-limit input is rejected as a whole; no partial sessions are returned. */
    fun decode(raw: String?): List<BrowserSavedSession> {
        if (raw == null || raw.length > MAX_ENCODED_CHARS ||
            !raw.startsWith(HEADER) || !raw.endsWith('\n')
        ) return emptyList()

        if (raw == HEADER) return emptyList()
        val rows = raw.removePrefix(HEADER).dropLast(1).split('\n')
        val parsed = mutableListOf<BrowserSavedSession>()
        var cursor = 0
        while (cursor < rows.size) {
            val sessionFields = rows[cursor++].split('\t')
            if (sessionFields.size != 3 || sessionFields[0] != "S") return emptyList()
            val name = decodeText(sessionFields[1], BrowserSavedSessionPolicy.MAX_NAME_LENGTH) ?: return emptyList()
            val count = sessionFields[2].toIntOrNull()
                ?.takeIf { it in 1..BrowserSavedSessionPolicy.MAX_TABS_PER_SESSION }
                ?: return emptyList()
            val addresses = ArrayList<String>(count)
            repeat(count) {
                if (cursor >= rows.size) return emptyList()
                val fields = rows[cursor++].split('\t')
                if (fields.size != 2 || fields[0] != "U") return emptyList()
                val address = decodeText(fields[1], BrowserSavedSessionPolicy.MAX_URL_LENGTH)
                    ?: return emptyList()
                addresses += address
            }
            val session = BrowserSavedSession(name, addresses)
            if (!BrowserSavedSessionPolicy.validForCodec(session)) return emptyList()
            parsed += session
            if (parsed.size > BrowserSavedSessionPolicy.MAX_SESSIONS) return emptyList()
        }
        if (parsed.map { it.name.lowercase(Locale.ROOT) }.distinct().size != parsed.size) return emptyList()
        return parsed
    }

    private fun encodeText(value: String): String =
        value.encodeUtf8().base64Url().trimEnd('=')

    private fun decodeText(encoded: String, maxChars: Int): String? = runCatching {
        val decoded = encoded.decodeBase64() ?: return null
        if (decoded.base64Url().trimEnd('=') != encoded) return null
        val bytes = decoded.toByteArray()
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
            .takeIf { it.length <= maxChars && it.none(Char::isISOControl) }
    }.getOrNull()
}
