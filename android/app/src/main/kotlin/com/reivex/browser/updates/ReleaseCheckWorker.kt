package com.reivex.browser.updates

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/** Tombstone for work scheduled by older versions; feature removed in cleanup. */
class ReleaseCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = Result.success()
}
