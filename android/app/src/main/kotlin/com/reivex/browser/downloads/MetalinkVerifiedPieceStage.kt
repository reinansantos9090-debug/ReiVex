package com.reivex.browser.downloads

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

/**
 * An ephemeral, verified piece, read through the same descriptor that received its bytes.
 * Always close (or use) this handle to release the descriptor and delete the private temporary file.
 * This is neither a durable checkpoint nor a replacement for verifying the complete file.
 * Deletion failures are reported to the caller; private cache eviction can also remove a stage.
 */
internal class MetalinkVerifiedPieceStage private constructor(
    val pieceIndex: Int,
    val range: LongRange,
    private val temporaryFile: File,
    private val handle: RandomAccessFile,
) : Closeable {
    enum class Rejection {
        INVALID_PIECE, INSUFFICIENT_BUDGET, INVALID_DIRECTORY, SHORT_BODY, EXTRA_BYTE, HASH_MISMATCH,
    }

    sealed interface Result {
        data class Ready(val stage: MetalinkVerifiedPieceStage) : Result
        data class Rejected(val reason: Rejection) : Result
    }

    val sizeBytes: Long get() = range.last - range.first + 1
    private var closed = false

    /** A single-consumer stream at the start of the verified piece. Closing it also closes the stage. */
    val input: InputStream = object : InputStream() {
        override fun read(): Int = handle.read()
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = handle.read(buffer, offset, length)
        override fun close() = this@MetalinkVerifiedPieceStage.close()
    }

    override fun close() {
        if (closed) return
        closed = true
        dispose(temporaryFile, handle)
    }

    companion object {
        /**
         * The caller owns [source] and supplies only a caller-authorized, decoded body for
         * this piece, not an entire transfer. Validating origin, range headers, and manifest
         * authorization is the caller's responsibility.
         *
         * The caller supplies a trusted canonical application-private directory (for example,
         * one under canonical cacheDir) inaccessible to other apps. No remote name or relative
         * path is used. [maxStagedBytes] is the caller's available budget, checked before any read.
         * I/O failures and cancellation propagate after cleanup is attempted. A cleanup error
         * is thrown if there is no prior error, or attached to that error as suppressed.
         */
        fun stage(
            table: MetalinkPieceTable,
            pieceIndex: Int,
            source: InputStream,
            privateDirectory: File,
            maxStagedBytes: Long,
            checkActive: () -> Unit = {},
        ): Result {
            checkActive()
            val range = table.rangeFor(pieceIndex) ?: return Result.Rejected(Rejection.INVALID_PIECE)
            val length = range.last - range.first + 1
            if (length > maxStagedBytes) return Result.Rejected(Rejection.INSUFFICIENT_BUDGET)
            if (!privateDirectory.isAbsolute || privateDirectory != privateDirectory.canonicalFile ||
                !privateDirectory.isDirectory
            ) return Result.Rejected(Rejection.INVALID_DIRECTORY)

            // File.createTempFile atomically creates a new file. Only trusted in-process code
            // can access this directory; never open a pre-existing caller-chosen file for writing.
            val temporary = File.createTempFile("metalink-piece-", ".part", privateDirectory)
            var handle: RandomAccessFile? = null
            var retained = false
            var failure: Throwable? = null
            try {
                checkActive()
                val file = RandomAccessFile(temporary, "rw").also { handle = it }
                val stagedInput = StagingInput(source, file, length)
                val matches = table.matchesPiece(pieceIndex, stagedInput, checkActive)
                if (!matches) {
                    return Result.Rejected(when {
                        stagedInput.remaining > 0L -> Rejection.SHORT_BODY
                        stagedInput.sawExtraByte -> Rejection.EXTRA_BYTE
                        else -> Rejection.HASH_MISMATCH
                    })
                }
                file.seek(0)
                checkActive()
                val ready = Result.Ready(MetalinkVerifiedPieceStage(pieceIndex, range, temporary, file))
                retained = true
                return ready
            } catch (cause: Throwable) {
                failure = cause
                throw cause
            } finally {
                if (!retained) {
                    try {
                        dispose(temporary, handle)
                    } catch (cleanup: Exception) {
                        failure?.addSuppressed(cleanup) ?: throw cleanup
                    }
                }
            }
        }

        private fun dispose(file: File, handle: RandomAccessFile?) {
            var failure: IOException? = null
            try {
                handle?.close()
            } catch (cause: IOException) {
                failure = cause
                throw cause
            } finally {
                try {
                    if (!file.delete() && file.exists()) throw IOException("Cannot remove private piece stage.")
                } catch (cleanup: Exception) {
                    failure?.addSuppressed(cleanup) ?: throw cleanup
                }
            }
        }
    }

    /** Record bytes only within the piece boundary, even when the verifier tests EOF. */
    private class StagingInput(
        private val source: InputStream,
        private val file: RandomAccessFile,
        length: Long,
    ) : InputStream() {
        var remaining = length
            private set
        var sawExtraByte = false
            private set

        override fun read(): Int {
            val byte = source.read()
            if (byte < 0) return -1
            if (remaining == 0L) {
                sawExtraByte = true
            } else {
                file.write(byte)
                remaining--
            }
            return byte
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining == 0L) {
                val byte = read()
                if (byte < 0) return -1
                buffer[offset] = byte.toByte()
                return 1
            }
            val requested = minOf(length.toLong(), remaining).toInt()
            val count = source.read(buffer, offset, requested)
            if (count > 0) {
                if (count > requested) throw IOException("Piece stream read beyond the requested size.")
                file.write(buffer, offset, count)
                remaining -= count
            }
            return count
        }
    }
}
