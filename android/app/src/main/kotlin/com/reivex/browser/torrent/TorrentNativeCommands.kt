package com.reivex.browser.torrent

import com.frostwire.jlibtorrent.AlertListener
import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.TorrentFlags
import com.frostwire.jlibtorrent.TorrentHandle
import com.frostwire.jlibtorrent.TorrentStatus
import com.frostwire.jlibtorrent.alerts.Alert
import com.frostwire.jlibtorrent.alerts.AlertType
import com.frostwire.jlibtorrent.alerts.TorrentCheckedAlert

/** Runner-thread only, except the bounded listener which publishes a boolean under its own lock. */
internal class TorrentNativeCommands(
    private val session: SessionManager,
    private val inbox: TorrentEngineCommandInbox,
    private val lease: TorrentEngineCommandInbox.Lease,
) {
    private var lastAnnounce: Long? = null
    private var check: RecheckAlert? = null

    val waitingForRecheck: Boolean get() = check != null

    fun recheckCompleted(status: TorrentStatus): Boolean {
        val active = check ?: return false
        if (!active.completed || status.isChecking()) return false
        clearCheck()
        return true
    }

    fun tick(handle: TorrentHandle, allowed: (TorrentEngineCommand) -> Boolean, beforeRecheck: () -> Unit) {
        val request = inbox.take(lease) ?: return
        var result = TorrentEngineResult.FAILED
        try {
            result = if (request.result.isCancelled || waitingForRecheck || !allowed(request.command) ||
                !handle.isValid || handle.isPaused()) TorrentEngineResult.UNAVAILABLE
            else when (request.command) {
                TorrentEngineCommand.RECHECK -> startRecheck(handle, beforeRecheck)
                TorrentEngineCommand.ANNOUNCE -> announce(handle)
            }
        } catch (_: RuntimeException) {
            // One unsupported native command must not terminate the existing transfer.
        } catch (_: LinkageError) {
            // Same guarantee on devices whose engine lacks this binding.
        } finally {
            inbox.finish(lease, request, result)
        }
    }

    private fun startRecheck(handle: TorrentHandle, beforeRecheck: () -> Unit): TorrentEngineResult {
        val status = handle.status(true)
        if (!status.hasMetadata() || status.isChecking() || status.isFinished || status.errorCode().isError)
            return TorrentEngineResult.UNAVAILABLE
        val listener = RecheckAlert(handle)
        session.addListener(listener)
        check = listener
        try {
            beforeRecheck()
            handle.forceRecheck()
        } catch (failure: Throwable) {
            clearCheck()
            throw failure
        }
        return TorrentEngineResult.REQUESTED
    }

    private fun announce(handle: TorrentHandle): TorrentEngineResult {
        val status = handle.status(true)
        if (status.isChecking() || status.errorCode().isError) return TorrentEngineResult.UNAVAILABLE
        val now = System.nanoTime()
        if (lastAnnounce?.let { now - it < ANNOUNCE_COOLDOWN_NS } == true)
            return TorrentEngineResult.TOO_SOON
        if (handle.trackers().isEmpty()) return TorrentEngineResult.NO_TRACKER
        // Keep libtorrent's tracker minimum-interval handling and existing endpoints.
        handle.forceReannounce()
        lastAnnounce = now
        return TorrentEngineResult.REQUESTED
    }

    fun clearCheck() {
        val active = check ?: return
        active.close()
        session.removeListener(active)
        check = null
    }

    private class RecheckAlert(private val expected: TorrentHandle) : AlertListener {
        @Volatile var completed = false
            private set
        private var closed = false
        override fun types() = intArrayOf(AlertType.TORRENT_CHECKED.swig())

        @Synchronized
        override fun alert(alert: Alert<*>) {
            if (closed || completed || alert !is TorrentCheckedAlert) return
            try {
                // getHandle() is a borrowed SWIG wrapper attached to the alert;
                // compare synchronously and never retain or delete its native handle.
                if (alert.handle().swig().op_eq(expected.swig())) completed = true
            } catch (_: RuntimeException) {
                // Keep verified ranges withheld until a valid result or the next worker.
            } catch (_: LinkageError) {
                // No native wrapper crosses this callback.
            }
        }

        @Synchronized
        fun close() { closed = true }
    }
}

private fun TorrentStatus.isChecking(): Boolean =
    state() == TorrentStatus.State.CHECKING_FILES || state() == TorrentStatus.State.CHECKING_RESUME_DATA

private fun TorrentHandle.isPaused(): Boolean {
    val current = flags()
    try {
        val paused = current.and_(TorrentFlags.PAUSED)
        try { return paused.nonZero() } finally { paused.delete() }
    } finally {
        current.delete()
    }
}

private const val ANNOUNCE_COOLDOWN_NS = 60_000_000_000L
