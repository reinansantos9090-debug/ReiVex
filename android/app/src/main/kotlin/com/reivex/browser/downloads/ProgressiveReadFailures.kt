package com.reivex.browser.downloads

import android.system.ErrnoException
import android.system.OsConstants
import java.io.IOException
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.ClosedChannelException
import kotlinx.coroutines.CancellationException

internal class ProgressiveReaderStaleException(cause: Throwable? = null) :
    IOException("A janela de leitura progressiva mudou", cause)

internal fun progressiveReadFailure(error: Exception, cancelled: Boolean = false): IOException {
    if (error is CancellationException) throw error
    val causes = generateSequence<Throwable>(error) { it.cause }.take(12).toList()
    if (cancelled || Thread.currentThread().isInterrupted || causes.any {
            it is ClosedByInterruptException || it is InterruptedException
        }) return ProgressiveReadInterruptedException().also { it.initCause(error) }
    val typed = causes.firstOrNull {
        it is ProgressiveReadInterruptedException || it is ProgressiveReadPausedException ||
            it is ProgressiveReadUnavailableException || it is ProgressiveReadUnsupportedException ||
            it is ProgressiveReaderStaleException
    }
    if (typed is IOException) return typed
    // Permission failures and ordinary I/O do not establish that a provider cannot seek.
    if (causes.none { it is SecurityException } && causes.any { it is ErrnoException && it.errno == OsConstants.ESPIPE })
        return ProgressiveReadUnsupportedException(ProgressiveUnavailableReason.PROVIDER_NOT_SEEKABLE)
            .also { it.initCause(error) }
    if (causes.none { it is SecurityException } && causes.any { it is ClosedChannelException })
        return ProgressiveReaderStaleException(error)
    return if (error is IOException) error else IOException("Não foi possível ler o arquivo local.", error)
}

/** A backing-reader EOF does not mean media EOF after the transfer promised bytes. */
internal fun progressiveReaderCount(count: Int): Int {
    if (count <= 0) throw ProgressiveReaderStaleException()
    return count
}

internal inline fun <T> retryStaleProgressiveReader(
    isCancelled: () -> Boolean,
    discardReader: () -> Unit,
    beforeRetry: () -> Unit,
    read: () -> T,
): T {
    repeat(3) { attempt ->
        if (isCancelled() || Thread.currentThread().isInterrupted) throw ProgressiveReadInterruptedException()
        try {
            return read()
        } catch (stale: ProgressiveReaderStaleException) {
            discardReader()
            if (isCancelled() || Thread.currentThread().isInterrupted)
                throw ProgressiveReadInterruptedException().also { it.initCause(stale) }
            if (attempt == 2) throw ProgressiveReadUnavailableException(ProgressiveUnavailableReason.READ_TIMEOUT)
                .also { it.initCause(stale) }
            try { beforeRetry() } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw ProgressiveReadInterruptedException().also { it.initCause(interrupted) }
            }
        }
    }
    error("unreachable")
}
