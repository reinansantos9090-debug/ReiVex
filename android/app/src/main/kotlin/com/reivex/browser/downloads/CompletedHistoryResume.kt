package com.reivex.browser.downloads

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Refreshes the optional undo handle without making a storage read fatal to the screen. */
internal suspend fun loadCompletedHistoryOnResume(
    readScope: suspend () -> String,
    readCurrentUndo: () -> CompletedDownloadRecordUndo?,
    readLatestUndo: suspend (String) -> CompletedDownloadRecordUndo?,
    showUndo: (CompletedDownloadRecordUndo?) -> Unit,
    reportFailure: (String) -> Unit,
) {
    try {
        val scope = readScope()
        currentCoroutineContext().ensureActive()
        val currentUndo = readCurrentUndo()
        if (currentUndo != null && currentUndo.scopeProfileId != scope) {
            showUndo(null)
        } else if (currentUndo == null) {
            val latestUndo = readLatestUndo(scope)
            currentCoroutineContext().ensureActive()
            // An explicit "remove from history" action may have completed during this read.
            if (readCurrentUndo() == null) showUndo(latestUndo)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        reportFailure("Não foi possível verificar o histórico removido. Os arquivos foram preservados.")
    }
}
