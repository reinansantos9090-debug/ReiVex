package com.reivex.browser

import android.app.Application
import android.util.Log
import com.reivex.browser.downloads.DownloadAdvancedPreferences
import com.reivex.browser.downloads.DownloadScheduling
import com.reivex.browser.downloads.DownloadState
import com.reivex.browser.downloads.DownloadStore
import com.reivex.browser.downloads.DownloadSnapshots
import com.reivex.browser.feeds.FeedRepository
import com.reivex.browser.torrent.TorrentQueue
import com.reivex.browser.profiles.BrowserProfileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Applies app startup policies and reconciles persisted background work. */
class ReiVexApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Must run before any browser Activity can load a queued named Profile.
        runCatching { BrowserProfileRepository(this).recoverPendingDeletions() }
            .onFailure { Log.w("ReiVex", "Browser profile cleanup was deferred", it) }
        DownloadAdvancedPreferences(this).registerScreenPolicy(this)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val downloads = DownloadStore(this@ReiVexApplication)
                downloads.ready()
                val initialSnapshot = downloads.all()
                DownloadSnapshots.items.value = initialSnapshot
                if (initialSnapshot.any { it.state in DownloadState.pending }) {
                    DownloadScheduling.schedule(this@ReiVexApplication, userInitiated = false)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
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
                FeedRepository.get(this@ReiVexApplication).reconcilePeriodicSync()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("ReiVex", "Feed schedule recovery was deferred", error)
            }
        }
    }
}
