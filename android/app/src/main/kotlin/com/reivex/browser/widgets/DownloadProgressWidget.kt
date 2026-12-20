package com.reivex.browser.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import com.reivex.browser.R
import com.reivex.browser.downloads.CompletedDownloadRecordUndoPolicy
import com.reivex.browser.downloads.DownloadSnapshots
import com.reivex.browser.downloads.DownloadsActivity
import com.reivex.browser.downloads.InternalIntentGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** System-only home-screen widget. It has no mutable control or custom broadcast action. */
class DownloadProgressWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        DownloadProgressWidgets.reconcile(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        DownloadProgressWidgets.reconcile(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        DownloadProgressWidgets.reconcile(context)
    }

    override fun onDisabled(context: Context) {
        DownloadProgressWidgets.reconcile(context)
    }
}

internal object DownloadProgressWidgets {
    // PendingIntent identity ignores extras. Do not reuse the existing downloads
    // notification's request code with a different workspace route.
    private const val OPEN_DOWNLOADS_FROM_WIDGET = 0x52565744
    private enum class QueueLoad { LOADING, AVAILABLE, UNAVAILABLE }
    private data class Display(val load: QueueLoad, val snapshot: DownloadWidgetSnapshot?)

    private val queueLoad = MutableStateFlow(QueueLoad.LOADING)
    private val bindings = MutableStateFlow(0L)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var observer: Job? = null

    /** Reuse the app's initial store read; the widget never opens the store or schedules work. */
    fun onQueueRead(context: Context, success: Boolean) {
        queueLoad.update {
            if (success || it == QueueLoad.AVAILABLE) QueueLoad.AVAILABLE else QueueLoad.UNAVAILABLE
        }
        reconcile(context)
    }

    @Synchronized
    fun reconcile(context: Context) {
        if (observer?.isActive != true) {
            val app = context.applicationContext
            observer = scope.launch { watchWidgets(app) }
        }
        bindings.update { it + 1 }
    }

    private suspend fun watchWidgets(app: Context) {
        // Check widget attachments only at process startup or on host changes. Do not
        // install a queue observer at all when there is no compatible widget.
        bindings.collectLatest {
            val manager = app.getSystemService(AppWidgetManager::class.java) ?: return@collectLatest
            val provider = ComponentName(app, DownloadProgressWidget::class.java)
            val ids = runCatching { manager.getAppWidgetIds(provider) }.getOrNull() ?: return@collectLatest
            if (ids.isEmpty()) return@collectLatest
            val homes = ids.filter { id ->
                runCatching {
                    manager.getAppWidgetOptions(id).getInt(
                        AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY,
                        AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN,
                    ) == AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN
                }.getOrDefault(false)
            }.toIntArray()
            val otherHosts = ids.filterNot { it in homes }.toIntArray()
            if (otherHosts.isNotEmpty()) {
                runCatching { manager.updateAppWidget(otherHosts, hiddenView(app)) }
            }
            if (homes.isEmpty()) return@collectLatest

            var previous: Display? = null
            var sentAt = 0L
            var hasObservedQueue = false
            combine(DownloadSnapshots.items, queueLoad) { rows, load ->
                // A successful startup read distinguishes an empty queue from unknown.
                // If startup failed, a later nonempty refreshed snapshot also proves recovery.
                hasObservedQueue = hasObservedQueue || load == QueueLoad.AVAILABLE || rows.isNotEmpty()
                if (!hasObservedQueue) Display(load, null)
                else Display(QueueLoad.AVAILABLE, DownloadWidgetPolicy.summarize(rows.asSequence()
                    .filterNot { it.json.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) }
                    .map { row ->
                        DownloadWidgetPolicy.Transfer(
                            state = row.json.optString("state"),
                            bytes = (row.json.opt("bytes") as? Number)?.toLong(),
                            total = (row.json.opt("total") as? Number)?.toLong(),
                            adaptiveStream = row.json.optBoolean("hls") || row.json.optBoolean("adaptiveDash"),
                        )
                    }))
            }.collect { display ->
                val now = SystemClock.elapsedRealtime()
                val last = previous
                if (last == null || last.load != display.load ||
                    DownloadWidgetPolicy.shouldPublish(last.snapshot, display.snapshot, sentAt, now)
                ) {
                    if (runCatching { manager.updateAppWidget(homes, homeView(app, display)) }.isSuccess) {
                        previous = display
                        sentAt = now
                    }
                }
            }
        }
    }

    private fun homeView(app: Context, display: Display): RemoteViews =
        RemoteViews(app.packageName, R.layout.download_progress_widget).apply {
            val snapshot = display.snapshot
            if (snapshot == null) {
                setTextViewText(R.id.widget_download_counts, app.getString(
                    if (display.load == QueueLoad.LOADING) R.string.download_widget_loading else R.string.download_widget_unavailable,
                ))
            } else {
                setTextViewText(R.id.widget_download_counts, app.getString(
                    R.string.download_widget_counts, snapshot.active, snapshot.waiting,
                ))
            }
            val percent = snapshot?.bytePercent
            val details = when {
                percent != null -> app.getString(R.string.download_widget_percent, percent)
                snapshot?.finishing == true -> app.getString(R.string.download_widget_finishing)
                (snapshot?.active ?: 0) > 0 -> app.getString(R.string.download_widget_unknown)
                else -> null
            }
            setViewVisibility(R.id.widget_download_details, if (details == null) View.GONE else View.VISIBLE)
            setTextViewText(R.id.widget_download_details, details.orEmpty())
            setViewVisibility(R.id.widget_download_progress, if (percent == null) View.GONE else View.VISIBLE)
            setProgressBar(R.id.widget_download_progress, 100, percent ?: 0, false)
            val intent = InternalIntentGuard.authorize(app, Intent(app, DownloadsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(DownloadsActivity.EXTRA_OPEN_QUEUE, true))
            setViewVisibility(R.id.widget_open_downloads, View.VISIBLE)
            setOnClickPendingIntent(R.id.widget_open_downloads, PendingIntent.getActivity(
                app, OPEN_DOWNLOADS_FROM_WIDGET, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ))
        }

    private fun hiddenView(app: Context): RemoteViews =
        RemoteViews(app.packageName, R.layout.download_progress_widget).apply {
            setTextViewText(R.id.widget_download_counts, "")
            setViewVisibility(R.id.widget_download_counts, View.GONE)
            setViewVisibility(R.id.widget_download_details, View.GONE)
            setViewVisibility(R.id.widget_download_progress, View.GONE)
            setViewVisibility(R.id.widget_open_downloads, View.GONE)
        }
}
