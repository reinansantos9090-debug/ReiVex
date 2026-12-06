package com.reivex.browser.torrent

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.CancellationException

/** Creates a trackerless, single-file BitTorrent v1 metainfo file from an owner-selected stream. */
internal object TorrentCreateMetainfo {
    const val PIECE_LENGTH_BYTES: Int = 256 * 1024
    // Stay within the engine's existing 4 MiB metainfo bound, including the info dictionary keys.
    const val MAX_PIECE_COUNT: Long = ((MAX_TORRENT_METADATA_BYTES - 1024) / 20).toLong()
    const val MAX_FILE_SIZE_BYTES: Long = MAX_PIECE_COUNT * PIECE_LENGTH_BYTES
    private const val MAX_FILENAME_BYTES = 255

    internal data class Created(
        val infoHashHex: String,
        val magnetUri: String,
        val fileSize: Long,
        val pieceCount: Long,
    )

    /**
     * Hash exactly [expectedSize] bytes, then emit a canonical single-file v1 metainfo dictionary.
     * The source is read once with a fixed-size piece buffer. Hashes and encoded info are bounded
     * by [MAX_PIECE_COUNT]. The output is not touched until the source has passed exact-length checks.
     *
     * On any failure, including cancellation, no success value is returned. Callers writing to a
     * document provider should delete the partial destination if an output write itself fails.
     */
    @Throws(IOException::class, CancellationException::class)
    fun create(
        input: InputStream,
        expectedSize: Long,
        requestedName: String,
        output: OutputStream,
        isCancelled: () -> Boolean = { false },
    ): Created {
        require(expectedSize > 0 && expectedSize <= MAX_FILE_SIZE_BYTES) { "Unsupported file size." }
        val name = sanitizeFilename(requestedName)
        val pieceCount = (expectedSize + PIECE_LENGTH_BYTES - 1L) / PIECE_LENGTH_BYTES
        require(pieceCount in 1..MAX_PIECE_COUNT) { "Unsupported piece count." }

        val pieceBuffer = ByteArray(PIECE_LENGTH_BYTES)
        val pieces = ByteArrayOutputStream(Math.toIntExact(pieceCount * 20L))
        val sha1 = MessageDigest.getInstance("SHA-1")
        var remaining = expectedSize
        while (remaining > 0) {
            checkCancellation(isCancelled)
            val pieceBytes = minOf(PIECE_LENGTH_BYTES.toLong(), remaining).toInt()
            var filled = 0
            while (filled < pieceBytes) {
                checkCancellation(isCancelled)
                val read = input.read(pieceBuffer, filled, pieceBytes - filled)
                when {
                    read < 0 -> throw EOFException("Selected file ended before its reported size.")
                    read == 0 -> {
                        val one = input.read()
                        if (one < 0) throw EOFException("Selected file ended before its reported size.")
                        pieceBuffer[filled++] = one.toByte()
                        sha1.update(one.toByte())
                    }
                    else -> {
                        sha1.update(pieceBuffer, filled, read)
                        filled += read
                    }
                }
            }
            pieces.write(sha1.digest())
            remaining -= pieceBytes
        }
        checkCancellation(isCancelled)
        if (input.read() != -1) throw IOException("Selected file is longer than its reported size.")
        checkCancellation(isCancelled)

        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val infoBytes = encodeInfo(expectedSize, nameBytes, pieces.toByteArray())
        val infoHash = MessageDigest.getInstance("SHA-1").digest(infoBytes)
        val hashHex = infoHash.toHex()
        checkCancellation(isCancelled)

        // A metainfo root with only `info` is valid and avoids silently adding a tracker.
        output.write("d4:info".toByteArray(Charsets.US_ASCII))
        output.write(infoBytes)
        output.write('e'.code)
        output.flush()

        return Created(hashHex, magnetUri(hashHex, name), expectedSize, pieceCount)
    }

    const val MAX_MULTI_FILES = 128

    data class MultiInput(val name: String, val size: Long, val open: () -> InputStream)

    /** Hash a trackerless v1 flat collection in canonical, stable order. */
    fun createMultiple(
        inputs: List<MultiInput>,
        requestedName: String,
        output: OutputStream,
        isCancelled: () -> Boolean = { false },
    ): Created {
        require(inputs.size in 2..MAX_MULTI_FILES) { "Invalid file count." }
        return createTree(inputs.map { TreeInput(listOf(it.name), it.size, it.open) }, requestedName, output, isCancelled)
    }

    const val MAX_PATH_COMPONENTS = 16
    const val MAX_RELATIVE_PATH_BYTES = 1024
    data class TreeInput(val path: List<String>, val size: Long, val open: () -> InputStream)
    private data class PathNode(
        val original: String,
        var file: Boolean = false,
        val children: MutableMap<String, PathNode> = mutableMapOf(),
    )

    /** File order is deterministic and is the exact byte stream order used for piece hashes. */
    fun createTree(
        inputs: List<TreeInput>,
        requestedName: String,
        output: OutputStream,
        isCancelled: () -> Boolean = { false },
    ): Created {
        require(inputs.size in 1..MAX_MULTI_FILES) { "Invalid file count." }
        val name = portableLeaf(requestedName)
        val rootNode = PathNode("")
        val files = inputs.map { input ->
            checkCancellation(isCancelled)
            val path = validatedPath(input.path)
            var parent = rootNode
            path.forEachIndexed { index, component ->
                require(!parent.file) { "A file occupies a directory path." }
                val folded = Normalizer.normalize(component.uppercase(Locale.ROOT), Normalizer.Form.NFC)
                val node = parent.children.getOrPut(folded) { PathNode(component) }
                require(node.original == component) { "Ambiguous file or directory name." }
                if (index == path.lastIndex) {
                    require(!node.file && node.children.isEmpty()) { "Duplicate or conflicting file path." }
                    node.file = true
                }
                parent = node
            }
            input.copy(path = path)
        }.sortedWith { left, right ->
            val shared = minOf(left.path.size, right.path.size)
            val diff = (0 until shared).firstNotNullOfOrNull { index ->
                left.path[index].compareTo(right.path[index]).takeIf { it != 0 }
            }
            diff ?: left.path.size.compareTo(right.path.size)
        }
        var total = 0L
        for (file in files) {
            require(file.size in 1..(MAX_FILE_SIZE_BYTES - total)) { "Unsupported file size." }
            total += file.size
        }
        val pieceCount = (total + PIECE_LENGTH_BYTES - 1) / PIECE_LENGTH_BYTES
        val piecesLength = Math.toIntExact(pieceCount * 20)
        val root = "d4:info".toByteArray(Charsets.US_ASCII)
        val info = ByteArrayOutputStream()
        fun ascii(value: String) = info.write(value.toByteArray(Charsets.US_ASCII))
        ascii("d5:filesl")
        for (file in files) {
            ascii("d6:lengthi${file.size}e4:pathl")
            file.path.forEach { writeBencodedBytes(info, it.toByteArray(Charsets.UTF_8)) }
            ascii("ee")
        }
        ascii("e4:name")
        writeBencodedBytes(info, name.toByteArray(Charsets.UTF_8))
        ascii("12:piece lengthi${PIECE_LENGTH_BYTES}e6:pieces${piecesLength}:")
        require(root.size + info.size() + piecesLength + 2 <= MAX_TORRENT_METADATA_BYTES) {
            "Metainfo exceeds the supported size."
        }

        val sha1 = MessageDigest.getInstance("SHA-1")
        val readBuffer = ByteArray(64 * 1024)
        var inPiece = 0
        for (file in files) {
            checkCancellation(isCancelled)
            file.open().use { input ->
                var fileRemaining = file.size
                while (fileRemaining > 0) {
                    checkCancellation(isCancelled)
                    val maxRead = minOf(fileRemaining, readBuffer.size.toLong(), (PIECE_LENGTH_BYTES - inPiece).toLong()).toInt()
                    val read = input.read(readBuffer, 0, maxRead)
                    if (read < 0) throw EOFException("Selected file ended before its reported size.")
                    val consumed = if (read == 0) {
                        val one = input.read()
                        if (one < 0) throw EOFException("Selected file ended before its reported size.")
                        sha1.update(one.toByte())
                        1
                    } else {
                        sha1.update(readBuffer, 0, read)
                        read
                    }
                    inPiece += consumed
                    fileRemaining -= consumed
                    if (inPiece == PIECE_LENGTH_BYTES) {
                        info.write(sha1.digest())
                        inPiece = 0
                    }
                }
                checkCancellation(isCancelled)
                if (input.read() != -1) throw IOException("Selected file is longer than its reported size.")
            }
        }
        if (inPiece > 0) info.write(sha1.digest())
        ascii("e")
        val infoBytes = info.toByteArray()
        val hash = MessageDigest.getInstance("SHA-1").digest(infoBytes).toHex()
        checkCancellation(isCancelled)
        output.write(root)
        output.write(infoBytes)
        output.write('e'.code)
        output.flush()
        return Created(hash, magnetUri(hash, name), total, pieceCount)
    }

    internal fun validatedPath(path: List<String>): List<String> {
        require(path.size in 1..MAX_PATH_COMPONENTS) { "Invalid path depth." }
        val valid = path.map(::portableLeaf)
        require(valid.sumOf { it.toByteArray(Charsets.UTF_8).size } + valid.size - 1 <= MAX_RELATIVE_PATH_BYTES) {
            "Path is too long."
        }
        return valid
    }

    internal fun portableLeaf(name: String): String {
        require(name.isNotBlank() && name == name.trim() && !name.endsWith('.') &&
            name.toByteArray(Charsets.UTF_8).size <= MAX_FILENAME_BYTES &&
            name.none { it in "<>:\"/\\|?*" || Character.isISOControl(it) ||
                Character.getType(it) == Character.FORMAT.toInt() } &&
            Charsets.UTF_8.newEncoder().canEncode(name) &&
            !reservedDevice.matches(name.substringBefore('.').trimEnd())
        ) { "Invalid portable file name." }
        return name
    }

    private val reservedDevice = Regex("""(?:CON|PRN|AUX|NUL|CONIN\$|CONOUT\$|(?:COM|LPT)[1-9¹²³])""", RegexOption.IGNORE_CASE)

    /** Converts unsafe path/control characters to underscores and guarantees one UTF-8 leaf name. */
    internal fun sanitizeFilename(value: String): String {
        val safe = value.map { char ->
            if (char == '/' || char == '\\' || Character.isISOControl(char)) '_' else char
        }.joinToString("").trim()
        require(safe.isNotEmpty() && safe != "." && safe != "..") { "Invalid file name." }
        require(safe.toByteArray(Charsets.UTF_8).size <= MAX_FILENAME_BYTES) { "File name is too long." }
        return safe
    }

    private fun encodeInfo(length: Long, name: ByteArray, pieces: ByteArray): ByteArray {
        val info = ByteArrayOutputStream(pieces.size + name.size + 128)
        info.write('d'.code)
        writeBencodedBytes(info, "length".toByteArray(Charsets.US_ASCII))
        info.write('i'.code)
        info.write(length.toString().toByteArray(Charsets.US_ASCII))
        info.write('e'.code)
        writeBencodedBytes(info, "name".toByteArray(Charsets.US_ASCII))
        writeBencodedBytes(info, name)
        writeBencodedBytes(info, "piece length".toByteArray(Charsets.US_ASCII))
        info.write('i'.code)
        info.write(PIECE_LENGTH_BYTES.toString().toByteArray(Charsets.US_ASCII))
        info.write('e'.code)
        writeBencodedBytes(info, "pieces".toByteArray(Charsets.US_ASCII))
        writeBencodedBytes(info, pieces)
        info.write('e'.code)
        return info.toByteArray()
    }

    private fun writeBencodedBytes(output: OutputStream, bytes: ByteArray) {
        output.write(bytes.size.toString().toByteArray(Charsets.US_ASCII))
        output.write(':'.code)
        output.write(bytes)
    }

    private fun magnetUri(infoHashHex: String, displayName: String): String =
        "magnet:?xt=urn:btih:$infoHashHex&dn=${percentEncode(displayName)}"

    /** RFC 3986 query-value escaping; unlike form encoding, spaces are encoded as %20. */
    private fun percentEncode(value: String): String = buildString {
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val valueByte = byte.toInt() and 0xff
            val char = valueByte.toChar()
            if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-._~") {
                append(char)
            } else {
                append('%')
                append(HEX[valueByte ushr 4])
                append(HEX[valueByte and 0x0f])
            }
        }
    }

    private fun checkCancellation(isCancelled: () -> Boolean) {
        if (isCancelled()) throw CancellationException("Metainfo creation cancelled.")
    }

    private fun ByteArray.toHex(): String = buildString(size * 2) {
        for (byte in this@toHex) {
            val value = byte.toInt() and 0xff
            append(HEX[value ushr 4])
            append(HEX[value and 0x0f])
        }
    }

    private const val HEX = "0123456789abcdef"
}
