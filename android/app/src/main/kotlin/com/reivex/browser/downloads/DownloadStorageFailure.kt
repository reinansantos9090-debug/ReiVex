package com.reivex.browser.downloads

import java.io.IOException
import java.util.concurrent.CancellationException

/** Storage retries remain finite even when ordinary network retries are unlimited. */
internal const val DOWNLOAD_STORAGE_RETRY_LIMIT = 12

/** Storage faults are transient: keep the checkpoint and let the queue retry later. */
internal class DownloadStorageFailure(cause: Throwable) :
    IOException(cause.message?.take(240) ?: "Armazenamento indisponível", cause)

internal inline fun <T> withDownloadStorageAccess(block: () -> T): T = try {
    block()
} catch (error: CancellationException) {
    throw error
} catch (error: DownloadStorageFailure) {
    throw error
} catch (error: Exception) {
    if (error is IOException || error is SecurityException) throw DownloadStorageFailure(error)
    throw error
}

internal class DownloadInsufficientSpace(val requiredFreeBytes: Long? = null) :
    IOException("Espaço insuficiente para baixar o arquivo")

internal fun isConfirmedStorageCapacityFailure(error: Throwable): Boolean {
    var current: Throwable? = error
    var remaining = 12
    while (current != null && remaining-- > 0) {
        if (current is DownloadInsufficientSpace) return true
        val message = current.message.orEmpty().lowercase()
        if (listOf("enospc", "no space left", "disk quota", "storage full").any(message::contains)) return true
        current = current.cause
    }
    return false
}

internal fun isDownloadStorageFailure(error: Throwable, phase: DownloadFailureMessage.Phase): Boolean {
    if (isConfirmedStorageCapacityFailure(error)) return true
    var current: Throwable? = error
    var remaining = 12
    while (current != null && remaining-- > 0) {
        if (current is DownloadStorageFailure || current.message.orEmpty().contains("volume not mounted", ignoreCase = true))
            return true
        current = current.cause
    }
    // A revoked document-tree permission often surfaces as SecurityException.
    // At these phases the error is from the selected destination, not the HTTP source.
    return error is SecurityException && phase in setOf(
        DownloadFailureMessage.Phase.DESTINATION,
        DownloadFailureMessage.Phase.FINISHING,
    )
}


internal const val DOWNLOAD_SPACE_RESERVE_BYTES = 16L * 1024 * 1024

/** A bounded free-space check for a known local volume. SAF stays on actual write errors. */
internal class DownloadSpaceGuard(
    private val elapsed: () -> Long,
    private val available: () -> Long?,
    private val reserveBytes: Long = DOWNLOAD_SPACE_RESERVE_BYTES,
) {
    private var observedAt: Long? = null
    private var estimatedFree: Long? = null

    fun preflight(pendingBytes: Long) {
        refresh(elapsed())
        checkFree(pendingBytes.coerceAtLeast(0L))
    }

    fun beforeWrite(bytes: Int) {
        if (bytes <= 0) return
        val now = elapsed()
        val age = observedAt?.let { now - it }
        if (age == null || age !in 0L until 2000L || (age >= 250L && !hasSpace(bytes.toLong()))) refresh(now)
        checkFree(bytes.toLong())
        estimatedFree = estimatedFree?.minus(bytes)
    }

    private fun refresh(now: Long) {
        estimatedFree = available()?.takeIf { it >= 0 }
        observedAt = now
    }

    private fun hasSpace(bytes: Long): Boolean = estimatedFree?.let {
        it >= reserveBytes && it - reserveBytes >= bytes
    } ?: true

    private fun checkFree(bytes: Long) {
        if (!hasSpace(bytes)) throw DownloadStorageFailure(
            DownloadInsufficientSpace(DownloadStorageCapacityHold.requiredFreeBytes(bytes, reserveBytes)),
        )
    }
}
