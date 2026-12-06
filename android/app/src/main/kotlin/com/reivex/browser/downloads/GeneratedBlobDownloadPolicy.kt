package com.reivex.browser.downloads

import java.net.URI
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

/** Validation for a native picker of explicit, local Blob download links. Does not read the DOM,
 * fetch a URL, authenticate a frame, write a document or authorize saving without user review.
 * Transport integration must attest the main-frame isolated world and current view separately.
 */
internal object GeneratedBlobDownloadPolicy {
    const val MAX_MANIFEST_CHARS = 24 * 1024
    const val MAX_LINKS = 32
    const val MAX_CHUNK_BYTES = 64 * 1024
    private const val MAX_URL_CHARS = 16_384
    private const val MAX_LINK_CHARS = 512
    private const val MAX_LABEL_CHARS = 160

    class Scope private constructor(
        private val viewIdentity: Any,
        private val tabId: String,
        private val profileId: String,
        private val epoch: Long,
        private val pageUrl: String,
        val origin: String,
    ) {
        fun matches(current: Scope): Boolean = viewIdentity === current.viewIdentity &&
            tabId == current.tabId && profileId == current.profileId && epoch == current.epoch &&
            pageUrl == current.pageUrl && origin == current.origin

        companion object {
            /** The caller grants eligibility only for a foreground committed normal HTTPS page. */
            fun create(
                viewIdentity: Any, tabId: String, profileId: String, epoch: Long,
                pageUrl: String, eligible: Boolean,
            ): Scope? {
                if (!eligible || tabId.isBlank() || profileId.isBlank() || epoch < 0L) return null
                val origin = httpsOrigin(pageUrl) ?: return null
                return Scope(viewIdentity, tabId, profileId, epoch, pageUrl, origin)
            }
        }
    }

    class Binding private constructor(private val scope: Scope, private val channelIdentity: Any) {
        val origin: String get() = scope.origin

        fun matches(other: Binding): Boolean =
            channelIdentity === other.channelIdentity && scope.matches(other.scope)

        companion object {
            /** Use a registration/frame token owned by native code, never a page-supplied token. */
            fun create(scope: Scope, channelIdentity: Any, sourceOrigin: String, isMainFrame: Boolean): Binding? {
                if (!isMainFrame || httpsOrigin(sourceOrigin, originOnly = true) != scope.origin) return null
                return Binding(scope, channelIdentity)
            }
        }
    }

    class Offer(val id: Int, val href: String, val label: String, val suggestedName: String?)
    class Link internal constructor(
        val id: Int, internal val href: String, val label: String, internal val suggestedName: String?,
    )

    class Chooser private constructor(private val binding: Binding, val links: List<Link>) {
        private var consumed = false

        /** Invoke only from a native UI choice. Use a fresh app-generated random 128-bit nonce. */
        fun choose(current: Binding, id: Int, nonce: String): Transfer? {
            if (consumed) return null
            consumed = true
            if (!binding.matches(current) || !validNonce(nonce)) return null
            val link = links.firstOrNull { it.id == id } ?: return null
            return Transfer(binding, link, nonce)
        }

        companion object {
            /** A malformed, oversized or ambiguous manifest is rejected as a whole. The transport
             * must check MAX_MANIFEST_CHARS before parsing the message or constructing offers.
             */
            fun review(binding: Binding, offers: List<Offer>): Chooser? {
                if (offers.size !in 1..MAX_LINKS) return null
                val ids = HashSet<Int>(offers.size)
                val hrefs = HashSet<String>(offers.size)
                val links = offers.map { offer ->
                    if (offer.id !in 1..MAX_LINKS || !ids.add(offer.id) ||
                        !isSameOriginBlob(offer.href, binding.origin) || !hrefs.add(offer.href) ||
                        offer.label.length > MAX_LABEL_CHARS ||
                        (offer.suggestedName?.length ?: 0) > MAX_LABEL_CHARS) return null
                    Link(offer.id, offer.href, plainLabel(offer.label), offer.suggestedName)
                }
                return Chooser(binding, links)
            }
        }
    }

    /** Single assembler scoped to one native selection. Call serially, not from multiple threads.
     * A transport can associate otherwise headerless ArrayBuffer chunks with the active nonce and
     * offset from its fixed control envelope (never multiplex independent transfers in one sink).
     */
    class Transfer internal constructor(private val binding: Binding, val link: Link, val nonce: String) {
        private var closed = false
        private var metadata: GeneratedDataDownloadPolicy.DecodedFile? = null
        private var bytes: ByteArray? = null
        private var offset = 0

        fun start(current: Binding, token: String, href: String, contentType: String, size: Int): Boolean {
            if (!accepts(current, token)) return false
            if (bytes != null || href != link.href || size !in 1..GeneratedDataDownloadPolicy.MAX_DECODED_BYTES ||
                !plainMimeType(contentType)) return reject()
            // Reuse the data-file allowlist and display-name sanitization without re-encoding the
            // actual Blob. A single ASCII byte is valid for all declared types in that policy.
            metadata = try {
                GeneratedDataDownloadPolicy.decode("data:$contentType,A", link.suggestedName, explicitSave = true)
            } catch (_: IllegalArgumentException) {
                return reject()
            }
            bytes = ByteArray(size)
            return true
        }

        fun append(current: Binding, token: String, at: Int, chunk: ByteArray): Boolean {
            if (!accepts(current, token)) return false
            val payload = bytes ?: return reject()
            if (at != offset || chunk.size !in 1..MAX_CHUNK_BYTES ||
                chunk.size > payload.size - offset) return reject()
            chunk.copyInto(payload, destinationOffset = offset)
            offset += chunk.size
            return true
        }

        /** Returning bytes only authorizes a native review; SAF must still check lifecycle and consent. */
        fun finish(current: Binding, token: String): GeneratedDataDownloadPolicy.DecodedFile? {
            if (!accepts(current, token)) return null
            val payload = bytes
            val descriptor = metadata
            cancel()
            if (payload == null || descriptor == null || offset != payload.size) return null
            if (descriptor.mimeType == "text/plain" && !validGeneratedText(payload)) return null
            return descriptor.copy(bytes = payload)
        }

        fun cancel() {
            closed = true
            bytes = null
            metadata = null
        }

        private fun accepts(current: Binding, token: String): Boolean =
            !closed && nonce == token && binding.matches(current)

        private fun reject(): Boolean {
            cancel()
            return false
        }
    }

    private fun isSameOriginBlob(href: String, origin: String): Boolean {
        if (href.length !in 1..MAX_LINK_CHARS || !href.startsWith("blob:")) return false
        val inner = href.substring(5)
        if (httpsOrigin(inner) != origin) return false
        val path = runCatching { URI(inner).rawPath }.getOrNull() ?: return false
        if (inner.indexOf('?', 0) >= 0 || inner.indexOf('#', 0) >= 0 ||
            path.length !in 2..129 || path[0] != '/') return false
        return (1 until path.length).all { path[it].isAsciiAlphaNumeric() || path[it] in "-_" }
    }

    /** Only anticipates conventional HTTPS URL serialization, not redirects or document changes. */
    fun browserCommitUrl(raw: String): String? {
        val origin = httpsOrigin(raw) ?: return null
        val parsed = runCatching { URI(raw) }.getOrNull() ?: return null
        if (parsed.rawFragment != null) return null
        return origin + parsed.rawPath.orEmpty().ifEmpty { "/" } +
            (parsed.rawQuery?.let { "?$it" } ?: "")
    }

    private fun httpsOrigin(raw: String, originOnly: Boolean = false): String? {
        if (raw.length !in 1..MAX_URL_CHARS ||
            raw.any { it.isISOControl() || it.isWhitespace() || it == '\\' }) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (uri.isOpaque || !uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null ||
            uri.port !in -1..65535 || uri.port == 0) return null
        if (originOnly && (!uri.rawPath.isNullOrEmpty() && uri.rawPath != "/" ||
                uri.rawQuery != null || uri.rawFragment != null)) return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val originalAuthority = host + if (uri.port == -1) "" else ":${uri.port}"
        if (!uri.rawAuthority.equals(originalAuthority, ignoreCase = true)) return null
        return "https://$host" + if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
    }

    private fun validNonce(nonce: String): Boolean = nonce.length == 32 &&
        nonce.all { it in '0'..'9' || it in 'a'..'f' }

    private fun plainMimeType(type: String): Boolean {
        if (type.length !in 3..GeneratedDataDownloadPolicy.MAX_HEADER_CHARS) return false
        val slash = type.indexOf('/')
        return slash > 0 && slash < type.lastIndex && type.withIndex().all { (index, ch) ->
            index == slash || ch.isAsciiAlphaNumeric() || ch in ".+-"
        }
    }

    private fun Char.isAsciiAlphaNumeric() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

    private fun plainLabel(label: String): String = buildString(label.length) {
        label.forEach { ch ->
            append(if (ch.isISOControl() || Character.getType(ch) == Character.FORMAT.toInt()) ' ' else ch)
        }
    }.trim().ifBlank { "Arquivo da página" }

    private fun validGeneratedText(bytes: ByteArray): Boolean {
        // Same UTF-8/control policy as bare data:text/plain. No MIME parameters are accepted here.
        if (bytes.any {
                val ch = it.toInt() and 255
                ch == 127 || (ch < 32 && ch != 9 && ch != 10 && ch != 13)
            }) return false
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val input = ByteBuffer.wrap(bytes)
        val output = CharBuffer.allocate(1024)
        while (true) {
            val result = decoder.decode(input, output, true)
            if (result.isError) return false
            if (result.isUnderflow) return !input.hasRemaining()
            output.clear()
        }
    }
}
