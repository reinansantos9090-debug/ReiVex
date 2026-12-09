package com.reivex.browser.archives

import com.reivex.browser.medialibrary.archive.SafeZipPathPolicy
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

internal object RemoteZipMemberPolicy {
    const val FIXED_HEADER_BYTES = 30
    const val MAX_COMPRESSED = 32L * 1024 * 1024
    private const val MAX_OUTPUT = 64L * 1024 * 1024
    private const val STORE = 0
    private const val DEFLATE = 8
    private const val LOCAL_MAGIC = 0x04034b50
    private const val CHUNK_BYTES = 64 * 1024

    fun safeLeaf(row: ArchivePreviewRow, member: ArchiveMemberIndex): String? {
        if (row.directory || row.encrypted || row.unixLink || !member.ordinaryFile || member.hasUnsafeExtra) return null
        if (member.method != STORE && member.method != DEFLATE) return null
        val allowed = 0x0800 or if (member.method == DEFLATE) 0x0006 else 0
        if (member.flags and allowed.inv() != 0) return null
        if (member.offset < 0 || member.boundary - member.offset < FIXED_HEADER_BYTES) return null
        if (member.compressedSize !in 0..MAX_COMPRESSED || member.size !in 0..MAX_OUTPUT) return null
        if (member.method == STORE && member.size != member.compressedSize) return null
        if (member.size > 1024 * 1024 && member.size > member.compressedSize * 200L) return null
        if (member.rawName.size !in 1..1024 || member.crc !in 0..0xffffffffL) return null
        val parts = try {
            SafeZipPathPolicy.register(row.rawName, false, mutableMapOf())
        } catch (_: Exception) {
            return null
        }
        if (parts.any { part -> part.any { it.category == CharCategory.FORMAT } }) return null
        return parts.lastOrNull()?.let { Normalizer.normalize(it, Normalizer.Form.NFC) }
    }

    data class LocalHeader(val variableBytes: Int, val expectedNameBytes: Int, val dataOffset: Long)

    fun localHeader(member: ArchiveMemberIndex, fixed: ByteArray): LocalHeader {
        if (fixed.size != FIXED_HEADER_BYTES || member.offset < 0 ||
            member.boundary - member.offset < FIXED_HEADER_BYTES ||
            member.compressedSize !in 0..MAX_COMPRESSED) invalid()
        val header = ByteBuffer.wrap(fixed).order(ByteOrder.LITTLE_ENDIAN)
        if (header.getInt(0) != LOCAL_MAGIC || header.u16(6) != member.flags ||
            header.u16(8) != member.method || header.u32(14) != member.crc ||
            header.u32(18) != member.compressedSize || header.u32(22) != member.size) invalid()
        val name = header.u16(26)
        val variable = name + header.u16(28)
        val afterFixed = member.offset + FIXED_HEADER_BYTES
        if (name != member.rawName.size || variable > member.boundary - afterFixed ||
            member.compressedSize > member.boundary - afterFixed - variable) invalid()
        return LocalHeader(variable, name, afterFixed + variable)
    }

    fun validateName(member: ArchiveMemberIndex, header: LocalHeader, variable: ByteArray) {
        if (variable.size != header.variableBytes ||
            !variable.copyOfRange(0, header.expectedNameBytes).contentEquals(member.rawName) ||
            unsafeRemoteZipExtra(ByteBuffer.wrap(variable), header.expectedNameBytes, variable.size)) invalid()
    }

    /** Call with a private temporary output; publish it only after this returns. */
    fun verifyPayload(
        member: ArchiveMemberIndex, source: InputStream, output: OutputStream, checkActive: () -> Unit,
    ) {
        if (member.compressedSize !in 0..MAX_COMPRESSED || member.size !in 0..MAX_OUTPUT ||
            member.method !in setOf(STORE, DEFLATE)) invalid()
        val input = ByteArray(CHUNK_BYTES)
        val crc = CRC32()
        var packed = 0L
        var decoded = 0L
        fun nextChunk(): Int {
            checkActive()
            if (packed == member.compressedSize) return 0
            val n = source.read(input, 0, minOf(input.size.toLong(), member.compressedSize - packed).toInt())
            if (n <= 0) invalid()
            packed += n
            return n
        }
        fun write(bytes: ByteArray, n: Int) {
            checkActive()
            if (n > member.size - decoded) invalid()
            output.write(bytes, 0, n)
            crc.update(bytes, 0, n)
            decoded += n
        }
        if (member.method == STORE) {
            if (member.compressedSize != member.size) invalid()
            while (packed < member.compressedSize) write(input, nextChunk())
        } else {
            val inflater = Inflater(true)
            try {
                val result = ByteArray(CHUNK_BYTES)
                while (!inflater.finished()) {
                    checkActive()
                    if (inflater.needsInput()) {
                        val n = nextChunk()
                        if (n == 0) invalid()
                        inflater.setInput(input, 0, n)
                    }
                    val n = inflater.inflate(result)
                    if (n > 0) write(result, n)
                    else if (!inflater.finished() && (!inflater.needsInput() || inflater.needsDictionary())) invalid()
                }
                if (inflater.bytesRead != member.compressedSize) invalid()
            } catch (failure: DataFormatException) {
                throw IOException("Invalid ZIP deflate", failure)
            } finally {
                inflater.end()
            }
        }
        checkActive()
        if (packed != member.compressedSize || source.read() != -1 || decoded != member.size || crc.value != member.crc) invalid()
    }

    private fun ByteBuffer.u16(at: Int) = getShort(at).toInt() and 0xffff
    private fun ByteBuffer.u32(at: Int) = getInt(at).toLong() and 0xffffffffL
    private fun invalid(): Nothing = throw IOException("Invalid ZIP member")
}
