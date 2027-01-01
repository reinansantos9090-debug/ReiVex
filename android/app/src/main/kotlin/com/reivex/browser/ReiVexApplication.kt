package com.reivex.browser

import android.app.Application
import android.util.Log
import com.reivex.browser.downloads.DownloadAdvancedPreferences
import com.reivex.browser.downloads.DownloadHistoryRetention
import com.reivex.browser.downloads.DownloadScheduling
import com.reivex.browser.downloads.DownloadState
import com.reivex.browser.downloads.DownloadStore
import com.reivex.browser.downloads.DownloadSnapshots
import com.reivex.browser.overlay.DownloadProgressOverlay
import com.reivex.browser.torrent.TorrentQueue
import com.reivex.browser.profiles.BrowserProfileRepository
import com.reivex.browser.widgets.DownloadProgressWidgets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Applies app startup policies and reconciles persisted background work. */
class ReiVexApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        DownloadProgressOverlay.initialize(this)
        val startup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        // ProfileStore is UI-thread-only. Remove provider state before named profiles can open;
        // keep the deletion marker until local file cleanup and its commit finish off the UI thread.
        val profiles = BrowserProfileRepository(this)
        val pendingProfileCleanup = runCatching { profiles.schedulePendingDeletions() }
            .onFailure { Log.w("ReiVex", "Browser profile deletion was deferred", it) }
            .getOrDefault(emptyList())
        if (pendingProfileCleanup.isNotEmpty()) startup.launch {
            try {
                profiles.finishPendingDeletions(pendingProfileCleanup)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("ReiVex", "Browser profile cleanup was deferred", error)
            }
        }
        DownloadAdvancedPreferences(this).registerScreenPolicy(this)
        runCatching {
            val work = androidx.work.WorkManager.getInstance(this)
            listOf("reivex-project-releases-periodic", "reivex-public-github-activity",
                "reivex_feed_periodic_sync").forEach(work::cancelUniqueWork)
        }
        startup.launch {
            try {
                val downloads = DownloadStore(this@ReiVexApplication)
                downloads.ready()
                // A process can die after the user cancels a split HLS/DASH
                // transfer but before its worker's finally block deletes staging.
                // Reconcile those durable cleanup markers before publishing the
                // queue snapshot or scheduling any remaining work.
                downloads.all().filter {
                    it.state == "CANCELLED" && it.json.optBoolean("transferCleanupPending")
                }.forEach { cancelled ->
                    try {
                        downloads.cleanupCancelledTransfer(cancelled.id)
                    } catch (cancelledException: CancellationException) {
                        throw cancelledException
                    } catch (error: Exception) {
                        Log.w("ReiVex", "Cancelled download cleanup was deferred", error)
                    }
                }
                runCatching {
                    com.reivex.browser.downloads.OrphanPartSweep.sweep(downloads.directory, downloads.allDownloadIds(), minAgeMs = 86_400_000L, dryRun = false)
                }.onFailure { Log.w("ReiVex", "Orphan partial sweep was deferred", it) }
                val initialSnapshot = downloads.all()
                DownloadSnapshots.items.value = initialSnapshot
                DownloadProgressWidgets.onQueueRead(this@ReiVexApplication, success = true)
                if (initialSnapshot.any { it.state in DownloadState.pending }) {
                    DownloadScheduling.schedule(this@ReiVexApplication, userInitiated = false)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                DownloadProgressWidgets.onQueueRead(this@ReiVexApplication, success = false)
                Log.w("ReiVex", "Download queue recovery was deferred", error)
            }
            try {
                TorrentQueue.get(this@ReiVexApplication).recoverPendingWork()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("ReiVex", "Torrent queue recovery was deferred", error)
            }
            try {
                DownloadHistoryRetention(this@ReiVexApplication).reconcile()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("ReiVex", "Download history retention scheduling was deferred", error)
            }
        }
    }
}
