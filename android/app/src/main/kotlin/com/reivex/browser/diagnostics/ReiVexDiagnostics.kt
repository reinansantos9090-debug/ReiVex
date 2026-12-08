package com.reivex.browser.diagnostics

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.webkit.WebView
import androidx.core.content.FileProvider
import com.reivex.browser.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal enum class DiagnosticEvent {
    PROCESS_START, UI_CREATED, UI_RESUMED, UI_PAUSED, UI_DESTROYED, MEMORY_TRIM,
    BROWSER_OPEN, NORMAL_WEBVIEW_CREATE, NORMAL_WEBVIEW_READY, NORMAL_HOME,
    NORMAL_MENU_OPEN, NORMAL_NAV_START, NORMAL_NAV_COMMIT, NORMAL_NAV_FINISH,
    NORMAL_PAGE_ERROR, NORMAL_HTTP_ERROR, NORMAL_RENDERER_GONE, NORMAL_WEBVIEW_RELEASE,
    NORMAL_POPUP_REQUEST, NORMAL_SW_BIND, NORMAL_SW_UNBIND,
    PRIVATE_WEBVIEW_CREATE, PRIVATE_NAV_START, PRIVATE_NAV_COMMIT, PRIVATE_RENDERER_GONE,
    BROWSER_ISOLATION, COSMETIC_SETUP, MEDIA_BRIDGE_SETUP,
    COSMETIC_REQUEST, COSMETIC_REPLY, COSMETIC_REPLY_RETURNED, COSMETIC_REPLY_SKIPPED,
    MEDIA_SIGNAL, EXCEPTION_CAUGHT,
    WEBVIEW_CREATED, WEBVIEW_RELEASE_BEGIN, WEBVIEW_DESTROYED, WEBVIEW_DOCUMENT, WEBVIEW_LISTENERS_RELEASED,
    BLOB_NAV_OBSERVE, BLOB_BRIDGE_REGISTER, BLOB_BRIDGE_READY, BLOB_BRIDGE_REVOKE, BLOB_BRIDGE_RELEASE,
    BLOB_PROXY_CALL, BLOB_PROXY_RETURNED,
    COSMETIC_CANCEL_PENDING, COSMETIC_REQUEST_CANCELLED, SERVICE_WORKER_REQUEST, MEDIA_LISTENER_DELIVERY_SKIPPED,
    DOWNLOAD_QUEUE_RECOVERED, TORRENT_QUEUE_RECOVERED, FEED_SCHEDULE_RECOVERED,
    HTTP_JOB_BEGIN, HTTP_WORKER_BEGIN, HTTP_WORKER_END, TORRENT_WORKER_BEGIN, TORRENT_WORKER_END,
}

/** Local-only allowlisted events. Callers cannot submit arbitrary messages or page data. */
internal object ReiVexDiagnostics {
    private const val DAY_MS = 86_400_000L
    private const val FLUSH_MS = 500L
    private const val SHARE_DIR = "diagnostics_share"
    private val lastSamples = AtomicLongArray(DiagnosticEvent.entries.size)
    private val queue = ArrayBlockingQueue<String>(256)
    private val queued = AtomicBoolean(false)
    private val urgentQueued = AtomicBoolean(false)
    private val urgentPending = AtomicBoolean(false)
    private val lastExitSummaryMask = java.util.concurrent.atomic.AtomicInteger(-1)
    private val lock = ReentrantLock()
    private val worker by lazy {
        ScheduledThreadPoolExecutor(1) { task -> Thread(task, "ReiVex-diagnostics").apply { isDaemon = true } }
    }
    private var app: Application? = null
    @Volatile private var savedBrowserIsolation = BrowserDiagnosticSelection.STANDARD
    private val prefs get() = app?.getSharedPreferences("advanced_diagnostics", Context.MODE_PRIVATE)
    private val journal get() = app?.let { DiagnosticJournal(File(it.noBackupFilesDir, "advanced_diagnostics")) }
    @Volatile var enabled: Boolean = false
        private set

    fun initialize(application: Application) {
        if (app != null || (Build.VERSION.SDK_INT >= 28 && Application.getProcessName() != application.packageName)) return
        app = application
        enabled = prefs?.getBoolean("enabled", false) == true
        savedBrowserIsolation = BrowserDiagnosticSelection.fromMask(prefs?.getInt("isolation_mask", 0) ?: 0)
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, state: Bundle?) {
                if (enabled) note(DiagnosticEvent.UI_CREATED, activityCode(activity))
            }
            override fun onActivityResumed(activity: Activity) {
                if (enabled) note(DiagnosticEvent.UI_RESUMED, activityCode(activity))
            }
            override fun onActivityPaused(activity: Activity) {
                if (enabled) note(DiagnosticEvent.UI_PAUSED, activityCode(activity))
            }
            override fun onActivityDestroyed(activity: Activity) {
                if (enabled) note(DiagnosticEvent.UI_DESTROYED, activityCode(activity))
            }
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        })
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        if (previousHandler != null) Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
            try {
                if (enabled && lock.tryLock()) {
                    try {
                        // Persist only a numeric category and app code locations, never exception messages.
                        drainLocked()
                        journal?.append(listOf(line("UNCAUGHT", exceptionCode(failure))) + appFrames(failure))
                    } finally {
                        lock.unlock()
                    }
                }
            } catch (_: Throwable) {
                // Diagnostics must never interfere with Android's original fatal handler.
            } finally {
                previousHandler.uncaughtException(thread, failure)
            }
        }
        if (enabled) worker.execute { runCatching { recordStart() } }
    }

    fun note(event: DiagnosticEvent, detail: Int = 0) {
        if (!enabled) return
        // No blocking or disk access on WebView, UI, or worker callbacks.
        if (queue.remainingCapacity() > 64) queue.offer(line(event.name, detail))
        scheduleFlush()
    }

    fun sample(event: DiagnosticEvent) { beginSample(event) }

    /** A caller can mark completion for the same sampled operation, without a second limiter. */
    fun beginSample(event: DiagnosticEvent): Boolean {
        if (!allowSample(event)) return false
        note(event)
        return true
    }

    fun allowSample(event: DiagnosticEvent): Boolean {
        if (!enabled) return false
        val now = SystemClock.elapsedRealtime()
        val before = lastSamples.get(event.ordinal)
        return now - before >= 250L && lastSamples.compareAndSet(event.ordinal, before, now)
    }

    fun critical(event: DiagnosticEvent, detail: Int = 0, view: Int = 0, document: Int = 0,
        request: Int = 0, frame: Int = -1,
    ) {
        if (!enabled) return
        queue.offer(line(event.name, detail) + " view=$view doc=$document req=$request frame=$frame")
        urgentPending.set(true)
        flushUrgent()
    }

    private fun flushUrgent() {
        if (!urgentQueued.compareAndSet(false, true)) return
        worker.execute {
            try {
                urgentPending.set(false)
                lock.withLock { runCatching { drainLocked() } }
            } finally {
                urgentQueued.set(false)
                if (urgentPending.get()) flushUrgent()
            }
        }
    }

    fun browserIsolation(): BrowserDiagnosticSelection = savedBrowserIsolation

    fun markBrowserExitSummary(selection: BrowserDiagnosticSelection) {
        if (!enabled || Build.VERSION.SDK_INT < 30 || lastExitSummaryMask.getAndSet(selection.mask) == selection.mask) return
        worker.execute {
            runCatching {
                val bytes = java.nio.ByteBuffer.allocate(5).put(1.toByte()).putInt(selection.mask).array()
                app?.getSystemService(ActivityManager::class.java)?.setProcessStateSummary(bytes)
            }.onFailure { lastExitSummaryMask.compareAndSet(selection.mask, -1) }
        }
    }

    fun saveBrowserIsolation(selection: BrowserDiagnosticSelection) = lock.withLock {
        check(prefs?.edit()?.putInt("isolation_mask", selection.mask)?.commit() == true)
        savedBrowserIsolation = selection
    }

    fun caught(failure: Throwable) {
        if (enabled) note(DiagnosticEvent.EXCEPTION_CAUGHT, exceptionCode(failure))
    }

    /** UI calls these methods off the main thread. */
    fun setRecording(value: Boolean) = lock.withLock {
        if (enabled == value) return@withLock
        check(prefs?.edit()?.putBoolean("enabled", value)?.commit() == true)
        if (!value) {
            enabled = false
            drainLocked()
        } else {
            enabled = true
            recordStart()
        }
    }

    fun report(): List<String> = lock.withLock {
        drainLocked()
        if (enabled) recoverLocked()
        journal?.snapshot().orEmpty()
    }

    fun clear() = lock.withLock {
        queue.clear()
        journal?.clear()
        app?.let { File(it.cacheDir, SHARE_DIR).deleteRecursively() }
        // Do not re-import the same Android history after a user clears the report.
        check(prefs?.edit()?.putLong("last_exit_at", System.currentTimeMillis())?.commit() == true)
    }

    fun createShare(context: Context, lines: List<String>): android.net.Uri = lock.withLock {
        val folder = File(context.cacheDir, SHARE_DIR)
        check(folder.isDirectory || folder.mkdirs())
        val now = System.currentTimeMillis()
        val exports = folder.listFiles().orEmpty().filter { it.isFile }.sortedByDescending { it.lastModified() }
        exports.forEachIndexed { index, file -> if (index >= 2 || now - file.lastModified() > DAY_MS) file.delete() }
        val file = File.createTempFile("ReiVex-diagnostico-", ".txt", folder)
        try {
            file.writeText(lines.joinToString("\n", postfix = "\n"))
            FileProvider.getUriForFile(context, context.packageName + ".diagnostics", file)
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    private fun scheduleFlush() {
        if (!queued.compareAndSet(false, true)) return
        worker.schedule({
            try {
                lock.withLock { runCatching { drainLocked() } }
            } finally {
                queued.set(false)
                if (queue.isNotEmpty()) scheduleFlush()
            }
        }, FLUSH_MS, TimeUnit.MILLISECONDS)
    }

    private fun drainLocked() {
        val events = ArrayList<String>(queue.size)
        queue.drainTo(events)
        if (events.isNotEmpty()) journal?.append(events)
    }

    private fun recordStart() = lock.withLock {
        if (!enabled) return@withLock
        if (app == null) return@withLock
        val webView = if (Build.VERSION.SDK_INT >= 26) runCatching {
            WebView.getCurrentWebViewPackage()?.versionName
        }.getOrNull() else null
        drainLocked()
        journal?.append(listOf(line(DiagnosticEvent.PROCESS_START.name, 0),
            "  APK=${label(BuildConfig.VERSION_NAME)} code=${BuildConfig.VERSION_CODE} commit=${BuildConfig.REIVEX_BUILD_COMMIT}",
            "  Android=${label(Build.VERSION.RELEASE)} api=${Build.VERSION.SDK_INT} model=${label(Build.MODEL)} " +
                "abi=${label(Build.SUPPORTED_ABIS.firstOrNull())} WebView=${label(webView)}"))
        recoverLocked()
    }

    private fun recoverLocked() {
        if (Build.VERSION.SDK_INT < 30) return
        val context = app ?: return
        val settings = prefs ?: return
        val manager = context.getSystemService(ActivityManager::class.java) ?: return
        val startAfter = settings.getLong("last_exit_at", System.currentTimeMillis() - DAY_MS)
        val recent = runCatching { manager.getHistoricalProcessExitReasons(context.packageName, 0, 12) }
            .getOrDefault(emptyList()).filter { it.timestamp > startAfter }.sortedBy { it.timestamp }
        for (exit in recent) {
            val lines = mutableListOf(
                "EXIT wall=${exit.timestamp} pid=${exit.pid} reason=${reason(exit.reason)} " +
                    "status=${exit.status} importance=${exit.importance} pssKiB=${exit.pss} rssKiB=${exit.rss}",
            )
            runCatching { exit.processStateSummary }.getOrNull()?.takeIf { it.size == 5 && it[0] == 1.toByte() }?.let {
                val mask = BrowserDiagnosticSelection.fromMask(java.nio.ByteBuffer.wrap(it, 1, 4).int).mask
                lines += "  isolamento_mascara=$mask"
            }
            if (Build.VERSION.SDK_INT >= 31 && exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                val native = runCatching { exit.traceInputStream?.use(NativeExitSummary::summarize) }.getOrNull()
                lines += native?.map { "  $it" }?.takeIf { it.isNotEmpty() }
                    ?: listOf("  Registro nativo detalhado indisponível no Android.")
            }
            journal?.append(lines)
            if (!settings.edit().putLong("last_exit_at", exit.timestamp).commit()) break
        }
    }

    private fun reason(n: Int) = when (n) {
        2 -> "SIGNAL"
        3 -> "LOW_MEMORY"
        4 -> "JAVA_CRASH"
        5 -> "NATIVE_CRASH"
        6 -> "ANR"
        else -> "ANDROID_$n"
    }

    private fun activityCode(activity: Activity) = when (activity.javaClass.simpleName) {
        "DownloadBrowserActivity" -> 1
        "DownloadsActivity" -> 2
        "TorrentActivity" -> 3
        "ExternalVideoActivity", "VideoPlayerActivity" -> 4
        else -> 0
    }

    private fun exceptionCode(error: Throwable) = when (error) {
        is OutOfMemoryError -> 1
        is LinkageError -> 2
        is SecurityException -> 3
        is IllegalStateException -> 4
        is IllegalArgumentException -> 5
        is java.io.IOException -> 6
        is NullPointerException -> 7
        else -> 0
    }

    private fun appFrames(error: Throwable) = error.stackTrace.asSequence()
        .filter { it.className.startsWith("com.reivex.browser.") }
        .take(8).map { "  code=${label(it.className)}.${label(it.methodName)}:${it.lineNumber}" }.toList()

    // Timestamp and monotonically increasing uptime let us correlate process boundaries with Android exits.
    private fun line(name: String, detail: Int) =
        "wall=${System.currentTimeMillis()} uptimeMs=${SystemClock.elapsedRealtime()} " +
            "pid=${Process.myPid()} thread=${if (Looper.myLooper() == Looper.getMainLooper()) "ui" else "worker"} " +
            "tid=${Process.myTid()} event=$name code=$detail"

    private fun label(value: String?) = value?.take(96)?.map {
        if (it.isLetterOrDigit() || it in ". _-<>$") it else '_'
    }?.joinToString("")?.ifBlank { "desconhecido" } ?: "desconhecido"
}

/** Two bounded generations. Files live outside backups and are never shared directly. */
internal class DiagnosticJournal(private val directory: File, private val limitBytes: Int = 262_144) {
    private val current get() = File(directory, "current.txt")
    private val previous get() = File(directory, "previous.txt")

    fun append(lines: List<String>) {
        if (lines.isEmpty()) return
        check(directory.isDirectory || directory.mkdirs())
        var output: FileOutputStream? = null
        var size = current.length()
        try {
            for (entry in lines) {
                val bytes = (entry.take(768).replace('\n', ' ').replace('\r', ' ') + "\n").toByteArray(Charsets.UTF_8)
                if (bytes.size > limitBytes) continue
                if (size + bytes.size > limitBytes) {
                    output?.close()
                    output = null
                    if (previous.exists()) check(previous.delete())
                    check(current.renameTo(previous))
                    size = 0
                }
                val stream = output ?: FileOutputStream(current, true).also { output = it }
                stream.write(bytes)
                size += bytes.size
            }
        } finally {
            output?.close()
        }
    }

    fun snapshot(): List<String> = listOf(previous, current).flatMap { file ->
        if (file.isFile && file.length() <= limitBytes) file.readLines() else emptyList()
    }

    fun clear() {
        for (file in listOf(previous, current)) if (file.exists()) check(file.delete())
    }
}
