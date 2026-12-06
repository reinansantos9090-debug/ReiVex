package com.reivex.browser.archives

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SeekableByteChannel
import java.nio.channels.NonWritableChannelException
import java.util.Locale
import org.apache.commons.compress.archivers.zip.ZipFile

internal data class ArchivePreviewRow(
    val name: String,
    val rawName: String,
    val size: Long,
    val directory: Boolean,
    val encrypted: Boolean,
    val compressedSize: Long = -1L,
    val crc: Long = -1L,
    val method: Int = -1,
    val unixLink: Boolean = false,
)
internal class ArchivePreviewLimit : IOException()
internal data class ArchiveMemberIndex(
    val offset: Long,
    val boundary: Long,
    val flags: Int,
    val method: Int,
    val crc: Long,
    val compressedSize: Long,
    val size: Long,
    val rawName: ByteArray,
    val hasUnsafeExtra: Boolean,
    val ordinaryFile: Boolean,
)
internal data class ArchiveIndexedPreview(val rows: List<ArchivePreviewRow>, val members: List<ArchiveMemberIndex?>)

internal fun isPreviewableArchive(name: String, mime: String): Boolean {
    when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "zip", "apk", "jar", "epub", "cbz", "aab" -> return true
    }
    return when (mime.substringBefore(';').trim().lowercase(Locale.ROOT)) {
        "application/zip", "application/x-zip-compressed", "application/java-archive", "application/epub+zip" -> true
        else -> false
    }
}

/** Reads one bounded snapshot of a standard ZIP central directory. No member data is decompressed. */
internal object ArchiveIndex {
    private const val EOCD = 0x06054b50
    private const val CENTRAL = 0x02014b50
    private const val END_SIZE = 22
    internal const val MAX_END_BYTES = END_SIZE + 65_535
    internal const val MAX_DIRECTORY_BYTES = 2 * 1024 * 1024
    private const val MAX_RECORDS = 1500
    private const val MAX_NAME = 512

    fun read(channel: SeekableByteChannel, checkActive: () -> Unit = {}): List<ArchivePreviewRow> =
        readSnapshot(channel, false, checkActive).rows

    fun readIndexed(channel: SeekableByteChannel, checkActive: () -> Unit = {}): ArchiveIndexedPreview =
        readSnapshot(channel, true, checkActive)

    private fun readSnapshot(
        channel: SeekableByteChannel, retainMembers: Boolean, checkActive: () -> Unit,
    ): ArchiveIndexedPreview {
        val total = channel.size()
        if (total < END_SIZE) invalid()
        val tail = readAt(channel, total - END_SIZE, END_SIZE, checkActive)
        val end = if (tail.getInt(0) == EOCD && tail.u16(20) == 0) tail else {
            val scanSize = minOf(total, MAX_END_BYTES.toLong()).toInt()
            val scan = readAt(channel, total - scanSize, scanSize, checkActive)
            var offset = scanSize - END_SIZE
            while (offset >= 0) {
                if (scan.getInt(offset) == EOCD && offset + END_SIZE + scan.u16(offset + 20) == scanSize) break
                offset--
            }
            if (offset < 0) invalid()
            scan.position(offset)
            scan.slice().order(ByteOrder.LITTLE_ENDIAN)
        }
        val eocdOffset = total - END_SIZE - end.u16(20)
        val count = end.u16(10)
        val dirSize = end.u32(12)
        val dirOffset = end.u32(16)
        if (end.u16(4) != 0 || end.u16(6) != 0 || end.u16(8) != count ||
            count > MAX_RECORDS || dirSize > MAX_DIRECTORY_BYTES || dirOffset == 0xffffffffL) throw ArchivePreviewLimit()
        if (dirOffset + dirSize != eocdOffset) throw ArchivePreviewLimit() // also excludes ZIP64 locator and extra records
        if (count == 0) {
            if (dirSize != 0L || dirOffset != 0L) invalid()
            return ArchiveIndexedPreview(emptyList(), emptyList())
        }
        val directory = readAt(channel, dirOffset, dirSize.toInt(), checkActive)
        var position = 0
        val rawMembers = if (retainMembers) ArrayList<ArchiveMemberIndex>(count) else null
        repeat(count) {
            checkActive()
            if (directory.limit() - position < 46 || directory.getInt(position) != CENTRAL) invalid()
            val nameBytes = directory.u16(position + 28)
            val fieldBytes = directory.u16(position + 30)
            val commentBytes = directory.u16(position + 32)
            if (nameBytes == 0 || directory.u16(position + 34) != 0 ||
                directory.u32(position + 42) >= dirOffset) invalid()
            val nameAt = position + 46
            val extraAt = nameAt + nameBytes
            val extraEnd = extraAt + fieldBytes
            val next = extraEnd + commentBytes
            if (next > directory.limit()) invalid()
            if (rawMembers != null) {
                val origin = directory.u16(position + 4) ushr 8
                val attrs = directory.u32(position + 38)
                val mode = if (origin == 3 || origin == 19) ((attrs ushr 16).toInt() and 0xf000) else 0
                val rawName = ByteArray(nameBytes)
                directory.duplicate().apply { position(nameAt) }.get(rawName)
                rawMembers += ArchiveMemberIndex(
                    offset = directory.u32(position + 42), boundary = dirOffset,
                    flags = directory.u16(position + 8), method = directory.u16(position + 10),
                    crc = directory.u32(position + 16), compressedSize = directory.u32(position + 20),
                    size = directory.u32(position + 24), rawName = rawName,
                    hasUnsafeExtra = unsafeRemoteZipExtra(directory, extraAt, extraEnd),
                    ordinaryFile = attrs and 0x18L == 0L && (mode == 0 || mode == 0x8000),
                )
            }
            position = next
        }
        if (position != directory.limit()) invalid()

        // Parse an immutable metadata snapshot. Absolute offsets are preserved, but the
        // parser receives no original local header, file payload or archive comment.
        val bytes = ByteBuffer.allocate(position + END_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .put(directory).putInt(EOCD).putShort(0).putShort(0)
            .putShort(count.toShort()).putShort(count.toShort())
            .putInt(position).putInt(dirOffset.toInt()).putShort(0).array()
        val matchedName = if (retainMembers) BooleanArray(count) else null
        val rows = ZipFile.builder().setSeekableByteChannel(CentralSnapshot(dirOffset, bytes))
            .setIgnoreLocalFileHeader(true).get().use { zip ->
                val entries = zip.entries
                buildList {
                    while (entries.hasMoreElements()) {
                        checkActive()
                        val entry = entries.nextElement()
                        if (matchedName != null && rawMembers != null && size < count) {
                            matchedName[size] = entry.rawName?.contentEquals(rawMembers[size].rawName) == true
                        }
                        val shownName = entry.name.take(MAX_NAME).map {
                            if (it.isISOControl() || it.category == CharCategory.FORMAT) '�' else it
                        }.joinToString("") + if (entry.name.length > MAX_NAME) "…" else ""
                        add(ArchivePreviewRow(
                            shownName, entry.name, entry.size, entry.isDirectory, entry.generalPurposeBit.usesEncryption(),
                            entry.compressedSize, entry.crc, entry.method, entry.isUnixSymlink,
                        ))
                    }
                    if (size != count) invalid()
                }
            }
        if (rawMembers == null || matchedName == null) return ArchiveIndexedPreview(rows, emptyList())
        val sortedOffsets = rawMembers.map { it.offset }.distinct().sorted()
        val countByOffset = rawMembers.groupingBy { it.offset }.eachCount()
        val members = rawMembers.mapIndexed { index, member ->
            val row = rows[index]
            val next = sortedOffsets.binarySearch(member.offset) + 1
            if (countByOffset[member.offset] != 1 || !matchedName[index] || row.method != member.method ||
                row.size != member.size || row.compressedSize != member.compressedSize || row.crc != member.crc)
                null
            else member.copy(boundary = sortedOffsets.getOrNull(next) ?: dirOffset)
        }
        return ArchiveIndexedPreview(rows, members)
    }

    private fun ByteBuffer.u16(at: Int) = getShort(at).toInt() and 0xffff
    private fun ByteBuffer.u32(at: Int) = getInt(at).toLong() and 0xffffffffL
    private fun invalid(): Nothing = throw IOException("Invalid ZIP index")

    private fun readAt(channel: SeekableByteChannel, offset: Long, size: Int, checkActive: () -> Unit): ByteBuffer {
        val buffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        channel.position(offset)
        while (buffer.hasRemaining()) {
            checkActive()
            if (channel.read(buffer) <= 0) invalid()
        }
        buffer.flip()
        return buffer
    }

    private class CentralSnapshot(private val base: Long, private val data: ByteArray) : SeekableByteChannel {
        private var open = true
        private var at = base
        override fun isOpen() = open
        override fun close() { open = false }
        override fun size() = base + data.size
        override fun position() = at
        override fun position(newPosition: Long): SeekableByteChannel = apply {
            // ZipFile probes the twenty bytes preceding the EOCD for ZIP64.
            if (newPosition < maxOf(0, base - 20) || newPosition > size()) invalid()
            at = newPosition
        }
        override fun read(destination: ByteBuffer): Int {
            if (!open) invalid()
            if (!destination.hasRemaining()) return 0
            if (at == size()) return -1
            val count = if (at < base) {
                val zeros = minOf(destination.remaining().toLong(), base - at).toInt()
                repeat(zeros) { destination.put(0) }
                zeros
            } else {
                val index = (at - base).toInt()
                val available = minOf(destination.remaining(), data.size - index)
                destination.put(data, index, available)
                available
            }
            at += count
            return count
        }
        override fun write(src: ByteBuffer): Int = throw NonWritableChannelException()
        override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()
    }
}

/** Remote extraction cannot interpret ZIP64 sizes or truncated extra records. */
internal fun unsafeRemoteZipExtra(source: ByteBuffer, start: Int, end: Int): Boolean {
    val data = source.duplicate().order(ByteOrder.LITTLE_ENDIAN)
    var at = start
    while (at < end) {
        if (end - at < 4) return true
        val tag = data.getShort(at).toInt() and 0xffff
        val size = data.getShort(at + 2).toInt() and 0xffff
        if (tag == 0x0001 || size > end - at - 4) return true
        at += 4 + size
    }
    return at != end
}
