package com.reivex.browser

import android.app.Application
import android.util.Log
import com.reivex.browser.diagnostics.DiagnosticEvent
import com.reivex.browser.diagnostics.ReiVexDiagnostics
import com.reivex.browser.downloads.DownloadAdvancedPreferences
import com.reivex.browser.downloads.DownloadScheduling
import com.reivex.browser.downloads.DownloadState
import com.reivex.browser.downloads.DownloadStore
import com.reivex.browser.downloads.DownloadSnapshots
import com.reivex.browser.feeds.FeedRepository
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
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        ReiVexDiagnostics.note(DiagnosticEvent.MEMORY_TRIM, level)
    }

    override fun onCreate() {
        super.onCreate()
        ReiVexDiagnostics.initialize(this)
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
                ReiVexDiagnostics.caught(error)
                Log.w("ReiVex", "Browser profile cleanup was deferred", error)
            }
        }
        DownloadAdvancedPreferences(this).registerScreenPolicy(this)
        startup.launch {
            try {
                val downloads = DownloadStore(this@ReiVexApplication)
                downloads.ready()
                val initialSnapshot = downloads.all()
                DownloadSnapshots.items.value = initialSnapshot
                DownloadProgressWidgets.onQueueRead(this@ReiVexApplication, success = true)
                ReiVexDiagnostics.note(DiagnosticEvent.DOWNLOAD_QUEUE_RECOVERED)
                if (initialSnapshot.any { it.state in DownloadState.pending }) {
                    DownloadScheduling.schedule(this@ReiVexApplication, userInitiated = false)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ReiVexDiagnostics.caught(error)
                DownloadProgressWidgets.onQueueRead(this@ReiVexApplication, success = false)
                Log.w("ReiVex", "Download queue recovery was deferred", error)
            }
            try {
                TorrentQueue.get(this@ReiVexApplication).recoverPendingWork()
                ReiVexDiagnostics.note(DiagnosticEvent.TORRENT_QUEUE_RECOVERED)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ReiVexDiagnostics.caught(error)
                Log.w("ReiVex", "Torrent queue recovery was deferred", error)
            }
            try {
                FeedRepository.get(this@ReiVexApplication).reconcilePeriodicSync()
                ReiVexDiagnostics.note(DiagnosticEvent.FEED_SCHEDULE_RECOVERED)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ReiVexDiagnostics.caught(error)
                Log.w("ReiVex", "Feed schedule recovery was deferred", error)
            }
        }
    }
}
