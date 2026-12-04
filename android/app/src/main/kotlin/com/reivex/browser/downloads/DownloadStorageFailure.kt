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

internal fun isDownloadStorageFailure(error: Throwable, phase: DownloadFailureMessage.Phase): Boolean {
    var current: Throwable? = error
    var remaining = 12
    while (current != null && remaining-- > 0) {
        if (current is DownloadStorageFailure) return true
        val message = current.message.orEmpty().lowercase()
        if (listOf("enospc", "no space left", "disk quota", "storage full", "volume not mounted").any(message::contains))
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
