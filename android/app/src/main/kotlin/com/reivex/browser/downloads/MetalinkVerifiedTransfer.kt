package com.reivex.browser.downloads

import java.io.IOException
import java.io.InputStream

/** A sequential writer for an exclusively owned partial. Does not publish the completed file. */
internal object MetalinkVerifiedTransfer {
    enum class Result { COMPLETE, STOPPED, UNTRUSTED_PARTIAL, NO_COMPATIBLE_SOURCE }

    interface OwnedOutput {
        fun length(): Long
        fun openFromStart(): InputStream
        fun truncateAndSync(length: Long)
        /** Check the existing size, write exactly the verified stage, sync and return the actual length. */
        fun appendAndSync(stage: MetalinkVerifiedPieceStage): Long
    }

    suspend fun run(
        binding: MetalinkVerifiedPrefixCheckpoint,
        table: MetalinkPieceTable,
        saved: String?,
        committedBytes: Long,
        sourceCount: Int,
        output: OwnedOutput,
        checkActive: () -> Unit,
        fetch: suspend (sourceIndex: Int, pieceIndex: Int) -> MetalinkVerifiedPieceFetcher.Result,
        persist: (previousRecord: String?, nextRecord: String, previousBytes: Long, newBytes: Long) -> Boolean,
    ): Result {
        require(sourceCount in 2..MetalinkMirrorPolicy.MAX_SOURCES)
        checkActive()
        var prefix = if (saved == null) {
            if (committedBytes != 0L) return Result.UNTRUSTED_PARTIAL
            binding.emptyPrefix(output.length()) ?: return Result.UNTRUSTED_PARTIAL
        } else {
            val actual = output.length()
            when (val recovered = output.openFromStart().use { binding.recover(saved, actual, it, checkActive) }) {
                is MetalinkVerifiedPrefixCheckpoint.Recovery.Rejected -> return Result.UNTRUSTED_PARTIAL
                is MetalinkVerifiedPrefixCheckpoint.Recovery.Verified -> {
                    if (recovered.prefix.committedBytes != committedBytes || output.length() != actual) {
                        return Result.UNTRUSTED_PARTIAL
                    }
                    if (recovered.uncommittedSuffix != null) {
                        checkActive()
                        output.truncateAndSync(committedBytes)
                        if (output.length() != committedBytes) return Result.UNTRUSTED_PARTIAL
                    }
                    recovered.prefix
                }
            }
        }
        var previousRecord = saved
        var preferred = 0
        while (prefix.committedPieces < table.pieceCount) {
            val index = prefix.committedPieces
            val range = checkNotNull(table.rangeFor(index))
            var advanced = false
            var transient = false
            for (attempt in 0 until sourceCount) {
                val source = (preferred + attempt) % sourceCount
                checkActive()
                when (val result = fetch(source, index)) {
                    is MetalinkVerifiedPieceFetcher.Result.Failed -> {
                        val status = result.httpStatus
                        if (status == 429 || status == 503) {
                            val seconds = result.retryAfterDelayMillis
                                ?.let { ((it.coerceIn(0L, 86_400_000L) + 999L) / 1000L).toString() }
                            throw DownloadRetryableHttpFailure(status, seconds)
                        }
                        if (result.reason == MetalinkVerifiedPieceFetcher.Reason.INSUFFICIENT_BUDGET) {
                            throw DownloadStorageFailure(DownloadInsufficientSpace())
                        }
                        if (result.reason == MetalinkVerifiedPieceFetcher.Reason.IO ||
                            result.pieceRejection == MetalinkVerifiedPieceStage.Rejection.SHORT_BODY ||
                            status != null && status in 500..599
                        ) transient = true
                    }
                    is MetalinkVerifiedPieceFetcher.Result.Ready -> result.stage.use { stage ->
                        if (stage.pieceIndex != index || stage.range != range || output.length() != prefix.committedBytes) {
                            return Result.UNTRUSTED_PARTIAL
                        }
                        checkActive()
                        val length = output.appendAndSync(stage)
                        val next = binding.advanceAfterVerifiedSync(prefix, index, stage.range, length)
                            ?: return Result.UNTRUSTED_PARTIAL
                        checkActive()
                        val encoded = checkNotNull(binding.encode(next))
                        if (!persist(previousRecord, encoded, prefix.committedBytes, next.committedBytes)) {
                            return Result.STOPPED
                        }
                        previousRecord = encoded
                        prefix = next
                        preferred = source
                        advanced = true
                    }
                }
                if (advanced) break
            }
            if (!advanced) {
                if (transient) throw IOException("Os espelhos autorizados não responderam com esta parte a tempo.")
                return Result.NO_COMPATIBLE_SOURCE
            }
        }
        checkActive()
        return if (output.length() == table.fileSize && prefix.committedBytes == table.fileSize) Result.COMPLETE
            else Result.UNTRUSTED_PARTIAL
    }
}
