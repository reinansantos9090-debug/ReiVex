package com.reivex.browser.downloads

import org.json.JSONObject
import org.json.JSONTokener

/** Finite message vocabulary for the isolated, read-only Blob byte sink. */
internal object GeneratedBlobProtocol {
    private const val MAX_CONTROL_CHARS = 1_024
    private const val MAX_HREF_CHARS = 512
    private const val MAX_LABEL_CHARS = 160
    private const val RECEIVE_MILLIS = 16_000L
    private const val HEX = "0123456789abcdef"

    sealed interface Event {
        val token: String
        class Start(override val token: String, val href: String, val mime: String, val size: Int) : Event
        class Chunk(override val token: String, val offset: Int, val bytes: ByteArray) : Event
        class Finish(override val token: String) : Event
        class Abort(override val token: String) : Event
    }

    fun offers(raw: String?): List<GeneratedBlobDownloadPolicy.Offer>? {
        val manifest = objectValue(raw, GeneratedBlobDownloadPolicy.MAX_MANIFEST_CHARS, 3) ?: return null
        if (!manifest.exactFields("offers")) return null
        val rows = manifest.optJSONArray("offers") ?: return null
        if (rows.length() !in 1..GeneratedBlobDownloadPolicy.MAX_LINKS) return null
        return (0 until rows.length()).map { i ->
            val row = rows.optJSONObject(i) ?: return null
            if (!row.exactFields("id", "href", "label", "suggestedName")) return null
            val id = row.opt("id") as? Int ?: return null
            if (id !in 1..GeneratedBlobDownloadPolicy.MAX_LINKS) return null
            val href = row.field("href", MAX_HREF_CHARS) ?: return null
            val label = row.field("label", MAX_LABEL_CHARS) ?: return null
            val name = if (row.isNull("suggestedName")) null
                else row.field("suggestedName", MAX_LABEL_CHARS) ?: return null
            GeneratedBlobDownloadPolicy.Offer(id, href, label, name)
        }
    }

    fun control(raw: String?): Event? {
        val obj = objectValue(raw, MAX_CONTROL_CHARS, 1) ?: return null
        val token = obj.field("token", 32)?.takeIf(::validToken) ?: return null
        return when (obj.opt("type")) {
            "start" -> {
                if (!obj.exactFields("type", "token", "href", "contentType", "size")) return null
                val size = obj.opt("size") as? Int ?: return null
                if (size !in 1..GeneratedDataDownloadPolicy.MAX_DECODED_BYTES) return null
                val href = obj.field("href", MAX_HREF_CHARS) ?: return null
                val mime = obj.field("contentType", GeneratedDataDownloadPolicy.MAX_HEADER_CHARS) ?: return null
                Event.Start(token, href, mime, size)
            }
            "finish" -> if (obj.exactFields("type", "token")) Event.Finish(token) else null
            "abort" -> if (obj.exactFields("type", "token")) Event.Abort(token) else null
            else -> null
        }
    }

    fun chunk(packet: ByteArray): Event.Chunk? {
        val header = GeneratedBlobJavaScript.BINARY_HEADER_BYTES
        if (packet.size !in (header + 1)..(header + GeneratedBlobDownloadPolicy.MAX_CHUNK_BYTES) ||
            packet[0] != GeneratedBlobJavaScript.BINARY_VERSION) return null
        var offset = 0L
        for (i in 17..20) offset = (offset shl 8) or (packet[i].toLong() and 255L)
        if (offset >= GeneratedDataDownloadPolicy.MAX_DECODED_BYTES ||
            offset + packet.size - header > GeneratedDataDownloadPolicy.MAX_DECODED_BYTES) return null
        val token = buildString(32) {
            for (i in 1..16) {
                val value = packet[i].toInt() and 255
                append(HEX[value ushr 4]).append(HEX[value and 15])
            }
        }
        return Event.Chunk(token, offset.toInt(), packet.copyOfRange(header, packet.size))
    }

    sealed interface Reply {
        data object Ignore : Reply
        data object AcceptBody : Reply
        data object Continue : Reply
        data object Failed : Reply
        class Complete(val file: GeneratedDataDownloadPolicy.DecodedFile) : Reply
    }

    /** An independent elapsed-time check prevents late callbacks winning a coroutine timeout race. */
    class ReceiveLease(
        private val transfer: GeneratedBlobDownloadPolicy.Transfer,
        private val startedAt: Long,
        private val now: () -> Long,
    ) {
        private var closed = false

        fun receive(binding: GeneratedBlobDownloadPolicy.Binding, message: Event?): Reply {
            if (closed) return Reply.Ignore
            if (!withinTime() || message == null) return fail()
            if (message.token != transfer.nonce) return Reply.Ignore
            return when (message) {
                is Event.Start -> if (transfer.start(binding, message.token, message.href, message.mime, message.size))
                    Reply.AcceptBody else fail()
                is Event.Chunk -> if (transfer.append(binding, message.token, message.offset, message.bytes))
                    Reply.Continue else fail()
                is Event.Finish -> {
                    val file = transfer.finish(binding, message.token)
                    cancel()
                    if (file == null || !withinTime()) Reply.Failed else Reply.Complete(file)
                }
                is Event.Abort -> fail()
            }
        }

        fun cancel() {
            closed = true
            transfer.cancel()
        }

        private fun withinTime(): Boolean = now() - startedAt in 0 until RECEIVE_MILLIS

        private fun fail(): Reply {
            cancel()
            return Reply.Failed
        }
    }

    private fun validToken(value: String) = value.length == 32 && value.all { it in HEX }

    private fun JSONObject.field(key: String, limit: Int): String? =
        (opt(key) as? String)?.takeIf { it.length <= limit }

    private fun JSONObject.exactFields(vararg keys: String): Boolean =
        length() == keys.size && keys.all(::has)

    private fun objectValue(raw: String?, max: Int, maxDepth: Int): JSONObject? {
        if (raw == null || raw.length !in 2..max || raw.first() != '{' || raw.last() != '}' ||
            !boundedNesting(raw, maxDepth)) return null
        return try {
            val parser = JSONTokener(raw)
            val result = parser.nextValue() as? JSONObject ?: return null
            result.takeIf { parser.nextClean() == '\u0000' && !parser.more() }
        } catch (_: Exception) {
            null
        }
    }

    /** Android JSONTokener is lenient and recursive. Accept only the bounded, strict JSON
     * subset written by the isolated asset before passing the message to Android's value parser.
     */
    private fun boundedNesting(raw: String, maxDepth: Int): Boolean =
        Syntax(raw, maxDepth).complete()

    private class Syntax(private val raw: String, private val maxDepth: Int) {
        private var pos = 0
        private val here get() = raw.getOrNull(pos) ?: '\u0000'

        fun complete() = value(0) && pos == raw.length

        private fun value(depth: Int): Boolean = when (here) {
            '{' -> depth < maxDepth && objectSyntax(depth + 1)
            '[' -> depth < maxDepth && arraySyntax(depth + 1)
            '"' -> string()
            in '0'..'9' -> number()
            'n' -> raw.startsWith("null", pos).also { if (it) pos += 4 }
            else -> false
        }

        private fun objectSyntax(depth: Int): Boolean {
            pos++
            if (consume('}')) return true
            val seen = HashSet<String>(5)
            do {
                if (!consume('"')) return false
                val begin = pos
                while (here in 'a'..'z' || here in 'A'..'Z') pos++
                val key = raw.substring(begin, pos)
                if (key.isEmpty() || key.length > 16 || !seen.add(key) || seen.size > 5 ||
                    !consume('"') || !consume(':') || !value(depth)) return false
            } while (consume(','))
            return consume('}')
        }

        private fun arraySyntax(depth: Int): Boolean {
            pos++
            if (consume(']')) return true
            var count = 0
            do {
                if (++count > GeneratedBlobDownloadPolicy.MAX_LINKS || !value(depth)) return false
            } while (consume(','))
            return consume(']')
        }

        private fun string(): Boolean {
            pos++
            while (pos < raw.length) {
                val c = raw[pos++]
                if (c == '"') return true
                if (c < ' ') return false
                if (c != '\\') continue
                val escape = raw.getOrNull(pos++) ?: return false
                if (escape == 'u') {
                    repeat(4) {
                        val hex = raw.getOrNull(pos++) ?: return false
                        if (hex !in HEX && hex !in 'A'..'F') return false
                    }
                } else if (escape !in "\"\\/bfnrt") return false
            }
            return false
        }

        private fun number(): Boolean {
            if (consume('0')) return here !in '0'..'9'
            var digits = 0
            while (here in '0'..'9') {
                if (++digits > 8) return false
                pos++
            }
            return digits > 0
        }

        private fun consume(ch: Char): Boolean = (here == ch).also { if (it) pos++ }
    }
}
