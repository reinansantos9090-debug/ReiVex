package com.reivex.browser.activity.monitoring

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/** Tombstone for work scheduled by older versions; feature removed in cleanup. */
class PublicGithubActivityWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = Result.success()
}
