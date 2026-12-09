package com.reivex.browser.torrent

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** Numeric, local-only IP ranges. Parsing never uses a socket, URI resolver, or DNS. */
internal object TorrentIpBlocklist {
    const val MAX_BYTES = 512 * 1024
    const val MAX_LINES = 8192
    const val MAX_RULES = 4096
    private const val MAX_LINE_CHARS = 256
    private val one = BigInteger.ONE

    class Invalid(message: String) : IOException(message)

    data class Address(val width: Int, val value: BigInteger) {
        init { require((width == 32 || width == 128) && value.signum() >= 0 && value.bitLength() <= width) }

        fun numeric(): String = if (width == 32) {
            (3 downTo 0).joinToString(".") { ((value.toLong() shr (it * 8)) and 255).toString() }
        } else {
            val mask = BigInteger.valueOf(65535)
            (7 downTo 0).joinToString(":") { value.shiftRight(it * 16).and(mask).toString(16) }
        }
    }

    data class Rule(val first: Address, val last: Address) {
        init { require(first.width == last.width && first.value <= last.value) }

        internal fun encoded(): String = if (first == last) first.numeric() else "${first.numeric()}-${last.numeric()}"
    }

    class Review internal constructor(val linesWithRules: Int, val rules: List<Rule>) {
        val ipv4Count: Int get() = rules.count { it.first.width == 32 }
        val ipv6Count: Int get() = rules.size - ipv4Count
        val coversEntireFamily: Boolean get() = rules.any {
            it.first.value.signum() == 0 && it.last.value == one.shiftLeft(it.first.width) - one
        }
    }

    /** Reads but does not close the caller's document stream. */
    fun readDocument(input: InputStream, checkActive: () -> Unit = {}): Review =
        parse(readBounded(input, MAX_BYTES, checkActive), allowEmpty = false, checkActive = checkActive)

    internal fun readBounded(input: InputStream, limit: Int, checkActive: () -> Unit = {}): ByteArray {
        val buffer = ByteArray(4096)
        val contents = ByteArrayOutputStream()
        while (true) {
            checkActive()
            val count = input.read(buffer, 0, minOf(buffer.size, limit - contents.size() + 1))
            if (count < 0) return contents.toByteArray()
            if (count == 0) {
                val next = input.read()
                if (next < 0) return contents.toByteArray()
                contents.write(next)
            } else contents.write(buffer, 0, count)
            if (contents.size() > limit) throw Invalid("O arquivo ultrapassa o limite de leitura desta lista.")
        }
    }

    internal fun parse(bytes: ByteArray, allowEmpty: Boolean, checkActive: () -> Unit = {}): Review {
        if (bytes.size > MAX_BYTES) throw Invalid("O arquivo ultrapassa 512 KiB.")
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            throw Invalid("Escolha uma lista de texto UTF-8.")
        }
        val rules = ArrayList<Rule>()
        text.removePrefix("\uFEFF").lineSequence().forEachIndexed { index, raw ->
            checkActive()
            if (index >= MAX_LINES) throw Invalid("A lista ultrapassa $MAX_LINES linhas.")
            val number = index + 1
            if (raw.length > MAX_LINE_CHARS || raw.any { it.isISOControl() && it != '\t' }) {
                throw Invalid("A linha $number é inválida ou longa demais.")
            }
            val line = raw.substringBefore('#').trimSpace()
            if (line.isEmpty()) return@forEachIndexed
            if (rules.size >= MAX_RULES) throw Invalid("A lista ultrapassa $MAX_RULES regras.")
            rules += parseRule(line) ?: throw Invalid("A linha $number não contém um IP, faixa ou CIDR válido.")
        }
        if (!allowEmpty && rules.isEmpty()) throw Invalid("A lista não contém regras para importar.")
        return Review(rules.size, merge(rules))
    }

    private fun String.trimSpace() = trim(' ', '\t')

    private fun parseRule(line: String): Rule? {
        val dash = line.indexOf('-')
        val slash = line.indexOf('/')
        if (dash >= 0) {
            if (slash >= 0 || line.indexOf('-', dash + 1) >= 0) return null
            val first = address(line.substring(0, dash).trimSpace()) ?: return null
            val last = address(line.substring(dash + 1).trimSpace()) ?: return null
            return if (first.width == last.width && first.value <= last.value) Rule(first, last) else null
        }
        if (slash >= 0) {
            val match = address(line.substring(0, slash)) ?: return null
            val prefix = decimal(line.substring(slash + 1), digits = 3) ?: return null
            if (prefix > match.width) return null
            val hostBits = match.width - prefix
            val first = match.value.shiftRight(hostBits).shiftLeft(hostBits)
            val last = first + one.shiftLeft(hostBits) - one
            return Rule(Address(match.width, first), Address(match.width, last))
        }
        return address(line)?.let { Rule(it, it) }
    }

    private fun address(raw: String): Address? = if (':' in raw) ipv6(raw) else ipv4(raw)

    private fun decimal(raw: String, digits: Int): Int? {
        if (raw.length !in 1..digits || raw.any { it !in '0'..'9' } ||
            raw.length > 1 && raw.startsWith('0')) return null
        return raw.toIntOrNull()
    }

    private fun ipv4(raw: String): Address? {
        if (raw.length !in 7..15) return null
        val parts = raw.split('.')
        if (parts.size != 4) return null
        var value = 0L
        for (part in parts) {
            val octet = decimal(part, 3)?.takeIf { it <= 255 } ?: return null
            value = (value shl 8) or octet.toLong()
        }
        return Address(32, BigInteger.valueOf(value))
    }

    private fun ipv6(input: String): Address? {
        if (input.length !in 2..45) return null
        val raw = if ('.' in input) {
            val finalColon = input.lastIndexOf(':')
            val tail = ipv4(input.substring(finalColon + 1))?.value?.toLong() ?: return null
            input.substring(0, finalColon + 1) + (tail shr 16).toString(16) + ":" + (tail and 65535).toString(16)
        } else input
        fun groups(text: String): List<Int>? {
            if (text.isEmpty()) return emptyList()
            return text.split(':').map {
                if (it.length !in 1..4 || it.any { c -> c !in '0'..'9' && c !in 'a'..'f' && c !in 'A'..'F' }) return null
                it.toInt(16)
            }
        }
        val compress = raw.indexOf("::")
        val values = if (compress >= 0) {
            val left = groups(raw.substring(0, compress)) ?: return null
            val right = groups(raw.substring(compress + 2)) ?: return null
            val missing = 8 - left.size - right.size
            if (missing < 1) return null
            left + List(missing) { 0 } + right
        } else groups(raw)?.takeIf { it.size == 8 } ?: return null
        val bytes = ByteArray(16)
        values.forEachIndexed { index, part ->
            bytes[index * 2] = (part ushr 8).toByte()
            bytes[index * 2 + 1] = part.toByte()
        }
        return Address(128, BigInteger(1, bytes))
    }

    private fun merge(values: List<Rule>): List<Rule> = buildList {
        for (rule in values.sortedWith(compareBy({ it.first.width }, { it.first.value }, { it.last.value }))) {
            val previous = lastOrNull()
            if (previous != null && rule.first.width == previous.first.width &&
                rule.first.value <= previous.last.value + one) {
                if (rule.last.value > previous.last.value) set(lastIndex, Rule(previous.first, rule.last))
            } else add(rule)
        }
    }
}
