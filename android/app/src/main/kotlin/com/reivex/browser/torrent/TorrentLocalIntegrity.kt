package com.reivex.browser.torrent

import android.os.Build
import androidx.annotation.RequiresApi
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class TorrentLocalCheckUnavailable(message: String) : IOException(message)

internal data class TorrentLocalPart(
    val path: String?,
    val offset: Long,
    val length: Long,
    /** Padding is represented by a null path and is always available as virtual zeros. */
    val selected: Boolean = true,
)
internal data class TorrentLocalReport(
    val verified: Int,
    val different: Int,
    val missing: Int,
    val outsideSelection: Int = 0,
) {
    val analyzed: Int get() = verified + different + missing
    val total: Int get() = analyzed + outsideSelection
}

internal object TorrentLocalIntegrity {
    const val MAX_BYTES = 16L * 1024 * 1024 * 1024
    const val MAX_PIECES = 131_072
    const val MAX_CHECK_MILLIS = 3 * 60_000L
    private const val BUFFER_SIZE = 64 * 1024
    private const val HEX = "0123456789abcdef"

    fun requireIdentity(expected: Set<TorrentIdentity>, descriptor: Set<TorrentIdentity>) {
        if (expected.isEmpty() || !descriptor.containsAll(expected))
            throw TorrentLocalCheckUnavailable("Os metadados não correspondem a este torrent.")
    }

    @RequiresApi(Build.VERSION_CODES.O)
    suspend fun verify(
        root: Path,
        parts: List<TorrentLocalPart>,
        size: Long,
        pieceLength: Int,
        pieceCount: Int,
        hashAt: (Int) -> String,
        onProgress: suspend (Int, Int) -> Unit = { _, _ -> },
    ): TorrentLocalReport {
        if (size !in 1..MAX_BYTES || pieceLength <= 0 || pieceCount !in 1..MAX_PIECES ||
            (size - 1) / pieceLength + 1 != pieceCount.toLong()
        ) throw TorrentLocalCheckUnavailable("Este torrent ultrapassa o limite da verificação local.")

        val files = parts.mapNotNull { part -> part.path?.let { TorrentMember(it, part.length) } }
        var nextOffset = 0L
        if (!torrentFilePlanIsSafe(files) || parts.size !in 1..2048 || parts.any { part ->
                if (part.offset != nextOffset || part.length !in 0..(size - nextOffset) ||
                    (part.path == null && !part.selected)
                ) true
                else { nextOffset += part.length; false }
            } || nextOffset != size
        ) throw TorrentLocalCheckUnavailable("A disposição dos arquivos do torrent é incompatível.")

        val partialSelection = parts.any { !it.selected }
        if (partialSelection && parts.none { it.path != null && it.selected && it.length > 0L })
            throw TorrentLocalCheckUnavailable("Nenhum arquivo selecionado contém dados para verificar.")

        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || containsLink(root))
            throw TorrentLocalCheckUnavailable("A pasta temporária deste torrent não está acessível.")
        val digest = MessageDigest.getInstance("SHA-1") // BEP 3 piece hash, not a signature/security credential.
        val buffer = ByteArray(BUFFER_SIZE)
        val padding = ByteArray(BUFFER_SIZE)
        var verified = 0
        var different = 0
        var missing = 0
        var outsideSelection = 0
        var offset = 0L
        var partIndex = 0
        var lastProgress = System.nanoTime()
        onProgress(0, pieceCount)
        Reader(root).use { reader ->
            repeat(pieceCount) { piece ->
                currentCoroutineContext().ensureActive()
                val end = minOf(offset + pieceLength, size)
                // Classify the whole piece before opening any member. The v1 hash covers
                // every byte of a piece, including members that straddle a file selection.
                if (partialSelection && !coveredBySelection(parts, partIndex, offset, end)) {
                    reader.finish()
                    offset = end
                    while (partIndex < parts.lastIndex && parts[partIndex].let { it.offset + it.length <= offset })
                        partIndex++
                    outsideSelection++
                } else {
                    digest.reset()
                    var complete = true
                    while (offset < end) {
                        currentCoroutineContext().ensureActive()
                        val part = parts[partIndex]
                        val within = offset - part.offset
                        val length = minOf(end - offset, part.length - within, buffer.size.toLong()).toInt()
                        if (length == 0) {
                            partIndex++
                            continue
                        }
                        if (part.path == null) digest.update(padding, 0, length)
                        else if (reader.read(part.path, within, buffer, length)) digest.update(buffer, 0, length)
                        else complete = false
                        offset += length
                        if (within + length == part.length && part.path != null) reader.finish()
                    }
                    when {
                        !complete -> missing++
                        !matches(digest.digest(), hashAt(piece)) -> different++
                        else -> verified++
                    }
                }
                val now = System.nanoTime()
                if (now - lastProgress >= 250_000_000L || piece + 1 == pieceCount) {
                    onProgress(piece + 1, pieceCount)
                    lastProgress = now
                }
            }
        }
        return TorrentLocalReport(verified, different, missing, outsideSelection)
    }

    private fun coveredBySelection(
        parts: List<TorrentLocalPart>, firstPart: Int, start: Long, end: Long,
    ): Boolean {
        var hasSelectedBytes = false
        for (index in firstPart until parts.size) {
            val part = parts[index]
            if (part.offset >= end) break
            if (part.length == 0L || part.offset + part.length <= start || part.path == null) continue
            if (!part.selected) return false
            hasSelectedBytes = true
        }
        return hasSelectedBytes // A padding-only piece does not describe a selected file.
    }

    private fun matches(bytes: ByteArray, expected: String): Boolean {
        if (expected.length != bytes.size * 2) throw IOException("Hash de peça inválido.")
        return bytes.indices.all { index ->
            val value = bytes[index].toInt() and 255
            expected[index * 2].lowercaseChar() == HEX[value ushr 4] &&
                expected[index * 2 + 1].lowercaseChar() == HEX[value and 15]
        }
    }

    // Even an intermediate symlink resolving under root must not alias a different torrent member.
    @RequiresApi(Build.VERSION_CODES.O)
    private fun containsLink(path: Path): Boolean {
        var part: Path? = path
        while (part != null) {
            if (Files.isSymbolicLink(part)) return true
            part = part.parent
        }
        return false
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private class Reader(private val root: Path) : AutoCloseable {
        private var name: String? = null
        private var path: Path? = null
        private var channel: SeekableByteChannel? = null
        private var before: BasicFileAttributes? = null

        fun read(relative: String, offset: Long, bytes: ByteArray, length: Int): Boolean {
            if (relative != name) {
                finish()
                name = relative
                val candidate = root.resolve(relative).normalize()
                if (!candidate.startsWith(root) || containsLink(candidate))
                    throw TorrentLocalCheckUnavailable("Um caminho do torrent não pode ser verificado com segurança.")
                path = candidate
                val attributes = attributes(candidate) ?: return false
                if (!attributes.isRegularFile)
                    throw TorrentLocalCheckUnavailable("Um item do torrent não é um arquivo comum.")
                before = attributes
                channel = Files.newByteChannel(candidate, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
            }
            val open = channel ?: return false
            if (offset + length > (before?.size() ?: 0L)) return false
            open.position(offset)
            val target = ByteBuffer.wrap(bytes, 0, length)
            while (target.hasRemaining()) {
                if (open.read(target) <= 0) return false
            }
            return true
        }

        fun finish() {
            val previousPath = path
            val previous = before
            close()
            if (previousPath != null) {
                val after = attributes(previousPath)
                if ((previous == null) != (after == null) || (previous != null && after != null &&
                        (containsLink(previousPath) || !after.isRegularFile || previous.size() != after.size() ||
                            previous.lastModifiedTime() != after.lastModifiedTime() || previous.fileKey() != after.fileKey()))) {
                    throw TorrentLocalCheckUnavailable("Os arquivos mudaram durante a verificação. Tente novamente.")
                }
            }
        }

        private fun attributes(path: Path): BasicFileAttributes? =
            try { Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS) }
            catch (_: NoSuchFileException) { null }

        override fun close() {
            val open = channel
            channel = null
            path = null
            name = null
            before = null
            open?.close()
        }
    }
}
