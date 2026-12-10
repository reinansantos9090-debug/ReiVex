package com.reivex.browser.downloads

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

internal const val GENERATED_BATCH_PAGE_SIZE = 24L
private const val PROGRESS_EVERY = 24
private const val MAX_FAILURE_SAMPLE = 8
private const val MAX_CONSECUTIVE_FAILURES = 24

internal fun generatedBatchPageCount(count: Long): Long =
    if (count > 0) (count - 1) / GENERATED_BATCH_PAGE_SIZE + 1 else 0

internal fun generatedBatchPage(count: Long, page: Long): LongRange {
    require(page in 0 until generatedBatchPageCount(count))
    val first = page * GENERATED_BATCH_PAGE_SIZE
    return first until (first + minOf(count - first, GENERATED_BATCH_PAGE_SIZE))
}

internal data class DownloadGeneratedBatchProgress(
    val selected: Long,
    val accepted: Long = 0,
    val rejected: Long = 0,
    val failedLineSample: List<Long> = emptyList(),
    val cancelled: Boolean = false,
    val stoppedAfterErrors: Boolean = false,
    val schedulingFailure: Boolean = false,
) {
    val processed: Long get() = accepted + rejected
    val remaining: Long get() = selected - processed
}

/** A confirmed model is admitted one item at a time; no expanded list or per-item history in memory. */
internal suspend fun admitGeneratedDownloadBatch(
    plan: DownloadTemplatePlan,
    indices: Iterator<Long>,
    selected: Long,
    shouldStop: () -> Boolean,
    enqueue: suspend (String) -> Unit,
    schedule: suspend () -> Unit,
    onProgress: suspend (DownloadGeneratedBatchProgress) -> Unit,
): DownloadGeneratedBatchProgress {
    require(selected in 1..plan.count)
    var progress = DownloadGeneratedBatchProgress(selected)
    val failureSample = ArrayList<Long>(MAX_FAILURE_SAMPLE)
    var accepted = 0L
    var rejected = 0L
    var errorsInRow = 0
    var scheduleFailed = false
    val caller = currentCoroutineContext()
    try {
        while (accepted + rejected < selected && indices.hasNext()) {
            caller.ensureActive()
            if (shouldStop()) {
                progress = progress.copy(cancelled = true)
                break
            }
            val index = indices.next()
            // Let the currently acknowledged SQLite write finish so the
            // count remains consistent with the actual queue.
            withContext(NonCancellable) {
                try {
                    enqueue(plan.urlAt(index))
                    accepted++
                    errorsInRow = 0
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    rejected++
                    errorsInRow++
                    if (failureSample.size < MAX_FAILURE_SAMPLE) failureSample.add(index + 1)
                }
            }
            if (errorsInRow >= MAX_CONSECUTIVE_FAILURES) {
                progress = progress.copy(stoppedAfterErrors = true)
                break
            }
            if ((accepted + rejected) % PROGRESS_EVERY == 0L) {
                onProgress(progress.copy(accepted = accepted, rejected = rejected))
                yield()
            }
        }
    } finally {
        if (accepted > 0) withContext(NonCancellable) {
            try {
                schedule()
            } catch (_: Exception) {
                scheduleFailed = true
            }
        }
    }

    return progress.copy(accepted = accepted, rejected = rejected,
        failedLineSample = failureSample.toList(), schedulingFailure = scheduleFailed)
}
