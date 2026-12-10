package com.reivex.browser.downloads

import android.app.*
import android.app.job.*
import android.content.*
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.app.NotificationCompat
import com.reivex.browser.R
import androidx.work.*
import kotlinx.coroutines.*
import java.util.concurrent.TimeUnit

object DownloadScheduling {
    const val NOTICE=8701
    private const val JOB=8702
    internal const val WORKER_NOTICE=8703
    // Completed notifications must outlive the temporary WorkManager/UIDT
    // foreground group, which Android removes when the transfer job ends.
    private const val COMPLETED_CHANNEL = DownloadOutcomeNotificationPolicy.SUCCESS_CHANNEL_ID
    fun hasUserJob(context: Context): Boolean = Build.VERSION.SDK_INT>=34 &&
        context.getSystemService(JobScheduler::class.java).getPendingJob(JOB)!=null
    internal suspend fun stopManualRunner(context: Context) {
        if (Build.VERSION.SDK_INT >= 34) context.getSystemService(JobScheduler::class.java).cancel(JOB)
        WorkManager.getInstance(context).cancelUniqueWork("reivex.native-downloads").await()
    }

    suspend fun reconfigure(context: Context) = withContext(Dispatchers.IO) {
        if(Build.VERSION.SDK_INT>=34) context.getSystemService(JobScheduler::class.java).cancel(JOB)
        WorkManager.getInstance(context).cancelUniqueWork("reivex.native-downloads").result.get()
        schedule(context)
    }
    suspend fun scheduleWakes(
        context: Context, rebaseQueueWindowWakes: Boolean = false, expectedServiceRevision: Long? = null,
    ) {
        val admission = DownloadManualService.read(context)
        if (!admission.accepts(expectedServiceRevision)) return
        suspend fun register(action: suspend () -> Unit): Boolean =
            DownloadManualService.register(context, admission.revision, action)
        val store = DownloadStore(context)
        store.ready()
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val manager = WorkManager.getInstance(context)
            // A clock adjustment can leave the wall deadline unchanged while
            // invalidating the already-registered relative JobScheduler delay.
            // Replace only delayed wakes controlled by a weekly window, never
            // the transfer worker, UIDT, or unrelated scheduled downloads.
            val windowWakePolicy = if (rebaseQueueWindowWakes) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            val rows = store.all()
            val beforeRules = store.downloadQueues()
            finishCompletedDownloadWindows(store, beforeRules, rows)
            val groups = store.downloadQueues().associateBy { it.id }
            val groupIdsWithWork = rows.filter { it.state in DownloadState.pending }.mapTo(hashSetOf()) { it.queueGroupId }
            val nextBoundary = groups.values.asSequence()
                .filter { !it.held && it.id in groupIdsWithWork }
                .mapNotNull { it.window?.takeIf(DownloadQueueWindow::usesBoundaryAlarm)?.nextBoundary(now) }
                .minOrNull()
            // A framework alarm supplements durable delayed work, not network,
            // job or user constraints. A missed alarm cannot bypass a deadline.
            if (!register { runCatching { DownloadQueueBoundaryAlarm.reconcile(context, nextBoundary) } }) return@withContext
            val trafficTarget = downloadTrafficBudgetStatus(context, now)
            var needsBudgetReset = false
            val recurring = mutableMapOf<String, Long>()
            val zone = java.util.TimeZone.getDefault()
            val queueTimeCache = mutableMapOf<Pair<String, Long>, Long?>()
            for (item in rows) {
                if (!DownloadManualService.admits(context, admission.revision)) return@withContext
                if (item.state != "QUEUED" && item.state != "WAITING") continue
                val group = groups[item.queueGroupId]
                if (group?.held == true) continue
                val at = downloadQueueNextAt(item.json)
                val window = group?.window
                val earliest = maxOf(now, at)
                val next = if (window == null) earliest else {
                    val key = item.queueGroupId to earliest
                    if (key in queueTimeCache) queueTimeCache[key]
                    else window.nextAllowed(earliest, zone).also { queueTimeCache[key] = it }
                } ?: continue
                val budgetAt = trafficTarget.deferUntil
                if (budgetAt != null && item.isSubjectToHttpTarget() && next < budgetAt) {
                    needsBudgetReset = true
                    continue
                }
                if (next <= now) continue
                if (next != at && window != null) {
                    recurring.merge(item.queueGroupId, next, ::minOf)
                } else {
                    val wake = OneTimeWorkRequestBuilder<DownloadScheduledWake>()
                        .addTag(DownloadManualService.WAKE_TAG)
                        .setInputData(workDataOf("id" to item.id, "at" to next, DownloadManualService.JOB_EPOCH to admission.revision))
                        .setInitialDelay((next - System.currentTimeMillis()).coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                        .build()
                    if (!register {
                        manager.enqueueUniqueWork("reivex.download-wake.${item.id}.$next",
                            if (window == null) ExistingWorkPolicy.KEEP else windowWakePolicy, wake).await()
                    }) return@withContext
                }
            }
            if (needsBudgetReset) trafficTarget.deferUntil?.let { at ->
                val reset = OneTimeWorkRequestBuilder<DownloadHttpBudgetResetWake>()
                    .addTag(DownloadManualService.WAKE_TAG)
                    .setInputData(workDataOf("at" to at, DownloadManualService.JOB_EPOCH to admission.revision))
                    .setInitialDelay((at - System.currentTimeMillis()).coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                    .build()
                if (!register {
                    manager.enqueueUniqueWork("reivex.http-target-reset.$at", windowWakePolicy, reset).await()
                }) return@withContext
            }
            for ((group, at) in recurring) {
                val wake = OneTimeWorkRequestBuilder<DownloadQueueWindowWake>()
                    .addTag(DownloadManualService.WAKE_TAG)
                    .setInputData(workDataOf("group" to group, "at" to at, DownloadManualService.JOB_EPOCH to admission.revision))
                    .setInitialDelay((at - System.currentTimeMillis()).coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                    .build()
                if (!register {
                    manager.enqueueUniqueWork("reivex.queue-window.$group.$at", windowWakePolicy, wake).await()
                }) return@withContext
            }
        }
    }
    suspend fun schedule(
        context: Context,
        userInitiated: Boolean = true,
        ensureSuccessor: Boolean = false,
        rebaseQueueWindowWakes: Boolean = false,
        expectedServiceRevision: Long? = null,
    ) {
        val admission = DownloadManualService.read(context)
        if (!admission.accepts(expectedServiceRevision)) return
        scheduleWakes(context, rebaseQueueWindowWakes, expectedServiceRevision = admission.revision)
        DownloadManualService.register(context, admission.revision) {
            val preferences=ReiVexPreferences(context)
            val unmetered=preferences.getPreference("downloads.wifi_only","false")=="true"
            val chargingOnly=preferences.getPreference(DOWNLOAD_CHARGING_ONLY,"false")=="true"
            // WorkManager/JobScheduler can represent charging and unmetered-network
            // constraints, but not this app's configured battery threshold or active-VPN
            // transport check. DownloadEngine enforces those before starting and
            // while transfers run, cancelling HTTP work when a condition is lost.
            var uidt=hasUserJob(context)
            if(Build.VERSION.SDK_INT>=34 && userInitiated && !uidt) {
                try {
                    val job=JobInfo.Builder(JOB,ComponentName(context,DownloadTransferJob::class.java))
                        .setUserInitiated(true)
                        .setExtras(android.os.PersistableBundle().apply { putLong(DownloadManualService.JOB_EPOCH, admission.revision) })
                        .setRequiredNetworkType(if(unmetered)JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                        .setRequiresCharging(chargingOnly).build()
                    uidt=context.getSystemService(JobScheduler::class.java).schedule(job)==JobScheduler.RESULT_SUCCESS
                } catch (_: Exception) { /* Durable framework fallback below. */ }
            }
            val request=OneTimeWorkRequestBuilder<DownloadWorker>()
                .setInputData(workDataOf(DownloadManualService.JOB_EPOCH to admission.revision))
                .setConstraints(Constraints.Builder()
                    .setRequiredNetworkType(if(unmetered)NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .setRequiresCharging(chargingOnly).build())
                .setInitialDelay(0,TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,10,TimeUnit.SECONDS).build()
            // A successor closes the enqueue-versus-runner-finish race. A KEEP-only queue can
            // strand a new download when a previous worker is just returning success.
            val enqueue = WorkManager.getInstance(context).enqueueUniqueWork("reivex.native-downloads",
                if(userInitiated || ensureSuccessor) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,request)
            enqueue.await()
        }
    }

    // The active small icon is a monochrome version of the official ReiVex R.
    // Preserve the existing state-specific indicators for paused, failed and
    // completed transfers. The expanded notification also gets the full-color
    // launcher artwork through setLargeIcon().
    internal fun downloadStateIcon(state: String?): Int = when (state) {
        "COMPLETE" -> R.drawable.ic_reivex_download_done
        "PAUSED" -> R.drawable.ic_reivex_download_paused
        "ERROR", "CORRUPT" -> R.drawable.ic_reivex_download_error
        else -> R.drawable.ic_reivex_download_active
    }

    @Volatile private var cachedOfficialIcon: Bitmap? = null

    // Decode the current launcher artwork once, at notification scale.
    // The full-size 432px image is unnecessary for frequently updated progress
    // notifications and would waste memory and binder transaction space.
    private fun officialLargeIcon(context: Context): Bitmap? {
        cachedOfficialIcon?.let { return it }
        return synchronized(this) {
            cachedOfficialIcon ?: BitmapFactory.decodeResource(context.resources,R.drawable.ic_reivex_launcher)?.let { original ->
                val size=(64f*context.resources.displayMetrics.density).toInt().coerceIn(64,256)
                val scaled=Bitmap.createScaledBitmap(original,size,size,true)
                if(scaled !== original) original.recycle()
                cachedOfficialIcon=scaled
                scaled
            }
        }
    }

    private fun itemNotification(
        context: Context,item: DownloadItem?,text: String,separateFailure: Boolean = false,
        fields: Set<DownloadNoticeField> = DownloadNoticeField.defaults,
        channelOverride: String? = null,
    ): Notification {
        DownloadOutcomeChannels.ensureOriginal(context)
        val open=PendingIntent.getActivity(context,0,Intent(context,DownloadsActivity::class.java),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val completed=item?.state=="COMPLETE"
        val channel = channelOverride ?: when {
            completed -> COMPLETED_CHANNEL
            separateFailure -> DownloadOutcomeNotificationPolicy.FAILURE_CHANNEL_ID
            else -> DownloadOutcomeNotificationPolicy.ACTIVE_CHANNEL_ID
        }
        val legacyFailureAlerts = item?.state == "ERROR" && Build.VERSION.SDK_INT < 26 &&
            (DownloadOutcomeChannels.legacyAlert(context, DownloadAlertEvent.FAILURE, true) ||
                DownloadOutcomeChannels.legacyAlert(context, DownloadAlertEvent.FAILURE, false) ||
                DownloadAlertCustomization.hasProfile(context, DownloadAlertEvent.FAILURE))
        val builder=NotificationCompat.Builder(context,channel)
            .setSmallIcon(downloadStateIcon(item?.state))
            // Split failures are emitted once per committed result, not as progress
            // updates. A fast retry may replace its still-visible older failure.
            .setContentIntent(open).setOnlyAlertOnce(!separateFailure && !legacyFailureAlerts)
            .setCategory(if(completed) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_PROGRESS)
        officialLargeIcon(context)?.let { builder.setLargeIcon(it) }
        // Active transfers belong to the foreground-job group. Completion must
        // not: the OS may dismiss grouped children when it stops that job.
        if(!completed && !separateFailure) builder.setGroup("reivex.downloads")
        if(item==null) return builder.setContentTitle("Downloads do ReiVex").setContentText(text).setOngoing(true).build()
        when (item.state) {
            "COMPLETE" -> DownloadOutcomeChannels.applyLegacyAlerts(builder, context, DownloadAlertEvent.SUCCESS)
            "ERROR" -> DownloadOutcomeChannels.applyLegacyAlerts(builder, context, DownloadAlertEvent.FAILURE)
        }
        val active=item.state in DownloadState.pending
        val progress=downloadPercent(item)
        val speed = item.downloadRate(DownloadSpeedDisplay.CURRENT)
        val size = if (DownloadNoticeField.RECEIVED in fields)
            android.text.format.Formatter.formatFileSize(context,item.bytes) else null
        val displayTotal = if (DownloadNoticeField.TOTAL in fields || DownloadNoticeField.REMAINING in fields)
            downloadDisplaySize(item) else null
        val total = if (DownloadNoticeField.TOTAL in fields) displayTotal?.let {
            val shown=if(it.exact)it.bytes else DownloadSizeIntelligence.roundedForDisplay(it.bytes)
            (if(it.exact) "" else "≈ ")+android.text.format.Formatter.formatFileSize(context,shown)
        } ?: "tamanho a confirmar" else null
        val remaining = if (speed != null && displayTotal?.exact==true &&
            displayTotal.bytes>item.bytes && DownloadNoticeField.REMAINING in fields) {
            val seconds = (displayTotal.bytes - item.bytes) / speed
            "${seconds / 60}m ${seconds % 60}s"
        } else null
        val measurement = if (DownloadNoticeField.AVERAGE_RATE in fields || DownloadNoticeField.ELAPSED in fields)
            item.readDownloadMeasurement() else null
        fun formatRate(value: Long?) = value?.let { "${android.text.format.Formatter.formatFileSize(context,it)}/s" }
        val detail = downloadNoticeDetail(fields, DownloadState.labels[item.state] ?: item.state,
            progress, size, total, speed.takeIf { DownloadNoticeField.CURRENT_RATE in fields }?.let(::formatRate),
            measurement?.averageBytesPerSecond.takeIf { DownloadNoticeField.AVERAGE_RATE in fields }?.let(::formatRate),
            measurement?.elapsedMs?.takeIf { DownloadNoticeField.ELAPSED in fields }?.let {
                android.text.format.DateUtils.formatElapsedTime(it / 1000)
            }, remaining)
        builder.setContentTitle(item.name)
            .setContentText(item.name).setStyle(NotificationCompat.BigTextStyle().bigText(item.name+"\n"+detail))
            .setSubText(if(active && progress!=null && DownloadNoticeField.PERCENT in fields) "$progress%" else DownloadState.labels[item.state])
            .setOngoing(active)
        if(active) {
            builder.setProgress(100,progress ?: 0,progress==null)
        } else {
            // A completed file is not an active foreground transfer. Do not
            // leave a 100% "downloading" progress indicator on Android.
            builder.setProgress(0,0,false).setAutoCancel(item.state!="COMPLETE")
            if(item.state=="COMPLETE") {
                // Completed notifications stay visible until the user dismisses
                // them. An automatic timeout hid the only completion feedback.
                // Completion keeps its checkmark small icon and the official
                // ReiVex launcher artwork as its full-color large icon.
                builder.setContentText("Download concluído • ${item.name}")
                    .setCategory(NotificationCompat.CATEGORY_STATUS)
                    .setOngoing(false)
            }
        }
        if(item.state!="SAVING" && item.state!="COMPLETE" && item.state!="CANCELLED" && item.state!="CORRUPT") {
            val command=if(active)"pause" else "resume"
            fun action(action: String)=PendingIntent.getBroadcast(context,(item.id+action).hashCode(),Intent(context,DownloadPauseReceiver::class.java)
                .setData(android.net.Uri.parse("reivex-download://"+item.id+"/"+action)).putExtra("id",item.id).putExtra("command",action),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            if (DownloadNoticeField.PAUSE_RESUME in fields)
                builder.addAction(if(active)android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,if(active)"Pausar" else "Retomar",action(command))
            if (DownloadNoticeField.CANCEL in fields)
                builder.addAction(android.R.drawable.ic_menu_close_clear_cancel,"Cancelar",action("cancel"))
        }
        return builder.build()
    }
    fun notification(context: Context,text: String): Notification {
        itemNotification(context,null,text) // Ensure the channel exists before foreground startup.
        val builder=NotificationCompat.Builder(context,"downloads").setSmallIcon(downloadStateIcon(null))
            .setContentTitle("Downloads do ReiVex").setContentText(text).setOnlyAlertOnce(true).setOngoing(true)
            .setGroup("reivex.downloads").setGroupSummary(true)
        officialLargeIcon(context)?.let { builder.setLargeIcon(it) }
        return builder.build()
    }
    // Only foreground/status refreshes are deduplicated in memory. Terminal events
    // have their own transaction-backed revision and are claimed before Android notify().
    private val posted = mutableMapOf<String, String>()
    // Accessed only under the publisher monitor; retain one application-scoped helper
    // rather than opening an unmanaged database connection for each group of results.
    private var terminalStore: DownloadStore? = null
    private data class TerminalRoute(
        val postingAllowed: Boolean,
        val separateFailure: Boolean = false,
        val channelOverride: String? = null,
    )

    private fun terminalRoute(
        context: Context, manager: NotificationManager, event: DownloadTerminalReplayPolicy.Event, quiet: Boolean,
    ): TerminalRoute {
        val permission = Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        val appEnabled = manager.areNotificationsEnabled()
        val failed = event.outcome == DownloadTerminalReplayPolicy.Outcome.FAILURE
        if (!permission || !appEnabled || (failed && quiet)) return TerminalRoute(false)
        DownloadOutcomeChannels.ensureOriginal(context)
        val split = failed && Build.VERSION.SDK_INT >= 26 &&
            DownloadOutcomeNotificationPolicy.separateCommittedFailureAllowed(
                optedIn = DownloadOutcomeChannels.userOptedIn(context),
                oldChannelAllows = DownloadOutcomeChannels.legacyAllowsSplit(manager),
                appAllows = appEnabled,
                quiet = quiet,
            )
        if (split) DownloadOutcomeChannels.ensureFailure(context)
        val channel = when {
            !failed -> DownloadAlertCustomization.resolveChannel(context, DownloadAlertEvent.SUCCESS)
            split -> DownloadAlertCustomization.resolveChannel(context, DownloadAlertEvent.FAILURE)
            else -> DownloadOutcomeNotificationPolicy.ACTIVE_CHANNEL_ID
        }
        val channelEnabled = channel != null && (Build.VERSION.SDK_INT < 26 ||
            (manager.getNotificationChannel(channel)?.importance ?: NotificationManager.IMPORTANCE_NONE) >
                NotificationManager.IMPORTANCE_NONE)
        // A closed outcome channel is a denial, not permission to reroute through another one.
        return TerminalRoute(channelEnabled, split, channel)
    }

    @Synchronized
    fun publish(context: Context) {
        val rows = DownloadSnapshots.items.value
        val quiet = SmartDownloadClipboard(context).silencesStatus()
        val fields = DownloadNoticeDisplay(context).fields
        val serviceStopped = !DownloadManualService.admits(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val store by lazy {
            terminalStore ?: DownloadStore(context.applicationContext).also { terminalStore = it }
        }
        val queueFinishedOptInAt by lazy {
            val optedInAt = DownloadOutcomeChannels.queueFinishedEnabledAt(context)
            if (optedInAt > 0L && rows.none { it.state in DownloadState.pending || it.state == "PAUSED" } &&
                runCatching { CombinedDownloadCompletionNotice.postingAllowed(context, manager, quiet, optedInAt) }.getOrDefault(false))
                optedInAt else 0L
        }
        val activeSchedules by lazy {
            val now = System.currentTimeMillis()
            runCatching {
                store.downloadQueues().filter { !it.held && it.window?.silencesNotifications(now) == true }
                    .mapTo(hashSetOf()) { it.id }
            }.getOrDefault(emptySet<String>())
        }
        rows.forEach { item ->
            val scheduledQuiet = item.json.optBoolean(QUEUED_SCHEDULE_SILENT) || item.queueGroupId in activeSchedules
            val event = item.pendingTerminalNotice()
            val marker = item.state+":"+item.bytes+":"+item.total+":"+item.json.optLong("detectedSize")+
                ":"+item.json.optBoolean("detectedSizeExact")+":"+item.json.optLong("hlsEstimatedTotal")+
                ":"+item.json.optLong("speed") +":"+quiet+":"+scheduledQuiet+":"+serviceStopped+":"+event?.revision+":"+fields.hashCode()+
                ":"+item.takeIf { it.state == "DOWNLOADING" &&
                    (DownloadNoticeField.ELAPSED in fields || DownloadNoticeField.AVERAGE_RATE in fields) }
                    ?.readDownloadMeasurement()?.elapsedMs?.div(1000)
            val previous = posted[item.id]
            if (previous == marker) return@forEach
            val statusId = noticeId(item.id)
            val completionId = completedNoticeId(item.id)
            if (item.state == "COMPLETE" || item.state == "ERROR") {
                // A first snapshot after startup is history, not a new result. Do not
                // recreate a dismissed card, or cancel an already posted result card.
                if (event != null) {
                    val route = if (scheduledQuiet) TerminalRoute(false) else
                        runCatching { terminalRoute(context, manager, event, quiet) }.getOrDefault(TerminalRoute(false))
                    val claimed = runCatching {
                        store.claimTerminalNotice(event, route.postingAllowed,
                            queueFinishedEnabledAtMillis = if (!scheduledQuiet && event.outcome == DownloadTerminalReplayPolicy.Outcome.SUCCESS)
                                queueFinishedOptInAt else 0L)
                    }
                        .getOrElse { return@forEach }
                    if (claimed != null) runCatching {
                        if (item.state == "COMPLETE") {
                            manager.cancel(statusId)
                            manager.cancel(DownloadOutcomeChannels.FAILURE_TAG, statusId)
                        } else {
                            manager.cancel(completionId)
                            if (route.separateFailure || !claimed.alertAfterCommit) manager.cancel(statusId)
                            if (!route.separateFailure || !claimed.alertAfterCommit)
                                manager.cancel(DownloadOutcomeChannels.FAILURE_TAG, statusId)
                        }
                        if (!claimed.alertAfterCommit) return@runCatching
                        val notice = itemNotification(context, claimed.item, "", separateFailure = route.separateFailure, fields = fields,
                            channelOverride = route.channelOverride)
                        when {
                            item.state == "COMPLETE" -> manager.notify(completionId, notice)
                            route.separateFailure -> manager.notify(DownloadOutcomeChannels.FAILURE_TAG, statusId, notice)
                            else -> manager.notify(statusId, notice)
                        }
                    }
                    if (claimed?.currentProcessSuccessAfterCommit == true)
                        runCatching {
                            CombinedDownloadCompletionNotice.publishIfIdle(context,
                                CombinedDownloadCompletionNotice.Engine.HTTP,
                                claimed.item.json.optLong("completedAtEpochMillis"), store,
                                sourceNoticeQuiet = quiet || scheduledQuiet)
                        }
                } else if (item.state == "COMPLETE" || quiet) {
                    manager.cancel(statusId)
                    manager.cancel(DownloadOutcomeChannels.FAILURE_TAG, statusId)
                }
                posted[item.id] = marker
                return@forEach
            }

            if (previous == null || previous.startsWith("ERROR:")) {
                manager.cancel(DownloadOutcomeChannels.FAILURE_TAG, statusId)
            }
            if (item.state in setOf("CANCELLED", "CORRUPT")) {
                manager.cancel(statusId)
                manager.cancel(completionId)
                posted[item.id] = marker
                return@forEach
            }
            if (serviceStopped || scheduledQuiet || (quiet && item.state == "QUEUED")) {
                manager.cancel(statusId)
                posted[item.id] = marker
                return@forEach
            }
            runCatching {
                manager.cancel(completionId)
                manager.notify(statusId, itemNotification(context, item, "", fields = fields))
            }.onSuccess { posted[item.id] = marker }
        }
    }

    @Synchronized
    fun clear(context: Context, id: String) {
        posted.remove(id)
        context.getSystemService(NotificationManager::class.java).let {
            it.cancel(DownloadOutcomeChannels.FAILURE_TAG, noticeId(id))
            it.cancel(noticeId(id))
            it.cancel(completedNoticeId(id))
        }
    }
    private fun noticeId(id: String)=10000+(id.hashCode() and 0x3fffffff)
    // Negative IDs cannot collide with transfer notifications or NOTICE=8701.
    private fun completedNoticeId(id: String)=Int.MIN_VALUE or (id.hashCode() and 0x3fffffff)

}

/** Mutable ownership lives only on the JobService main looper. */
internal class DownloadTransferJobOwnership {
    private var active: Any? = null
    fun start(): Any = Any().also { active = it }
    fun stop() { active = null }
    fun owns(token: Any): Boolean = active === token
    fun finish(token: Any): Boolean {
        if (!owns(token)) return false
        stop()
        return true
    }
}

/** API 34+: user-initiated transfers avoid Android 16 long-worker quota for an explicit download. */
class DownloadTransferJob : JobService() {
    private var running: Job? = null
    private val ownership = DownloadTransferJobOwnership()
    private val progress = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onStartJob(params: JobParameters): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        val revision = params.extras.getLong(DownloadManualService.JOB_EPOCH, -1L).takeIf { it >= 0 }
        if (!DownloadManualService.admits(this, revision)) return false
        stopCurrent()
        val token = ownership.start()
        try {
            setNotification(params, DownloadScheduling.NOTICE, DownloadScheduling.notification(this, "Preparando downloads"),
                JOB_END_NOTIFICATION_POLICY_REMOVE)
        } catch (failure: RuntimeException) {
            stopCurrent()
            android.util.Log.w("ReiVexDownloads", "Falha na notificação inicial: ${failure.javaClass.simpleName}")
            scheduleFallback(revision)
            return false
        }
        running = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            var retry = false
            try {
                retry = DownloadEngine(applicationContext).run({ text ->
                    val notification = DownloadScheduling.notification(applicationContext, text)
                    progress.post {
                        if (ownership.owns(token)) {
                            try {
                                setNotification(params, DownloadScheduling.NOTICE, notification, JOB_END_NOTIFICATION_POLICY_REMOVE)
                            } catch (failure: RuntimeException) {
                                android.util.Log.w("ReiVexDownloads", "Falha na atualização da notificação: ${failure.javaClass.simpleName}")
                            }
                        }
                    }
                    DownloadScheduling.publish(applicationContext)
                }, serviceRevision = revision)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.w("ReiVexDownloads", "Transferência interrompida: ${failure.javaClass.simpleName}")
                retry = true
            } finally {
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    if (ownership.finish(token)) {
                        running = null
                        jobFinished(params, retry)
                    }
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopCurrent()
        // Android may defer this job under competing system work; keep the durable fallback.
        val revision = params.extras.getLong(DownloadManualService.JOB_EPOCH, -1L).takeIf { it >= 0 }
        if (!DownloadManualService.admits(this, revision)) return false
        scheduleFallback(revision)
        return true
    }

    private fun stopCurrent() {
        ownership.stop()
        progress.removeCallbacksAndMessages(null)
        running?.cancel()
        running = null
    }

    private fun scheduleFallback(revision: Long?) {
        val app = applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                DownloadScheduling.schedule(app, userInitiated = false, expectedServiceRevision = revision)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.w("ReiVexDownloads", "Falha ao agendar retomada: ${failure.javaClass.simpleName}")
            }
        }
    }

    override fun onDestroy() {
        stopCurrent()
        super.onDestroy()
    }
}

@androidx.annotation.Keep
class DownloadWorker(context: Context,parameters: WorkerParameters): CoroutineWorker(context,parameters) {
    override suspend fun doWork(): Result {
        val revision = inputData.getLong(DownloadManualService.JOB_EPOCH, -1L).takeIf { it >= 0 }
        if (!DownloadManualService.admits(applicationContext, revision)) return Result.success()
        // A merely pending JobScheduler entry does not mean an actual transfer
        // is running. Do not block the foreground fallback behind it.
        if(DownloadScheduling.hasUserJob(applicationContext) && DownloadEngine.isRunning()) return Result.retry()
        return try {
            // On modern Android the durable fallback uses bounded, resumable work. Explicit
            // user transfers use UIDT above; older Android uses WorkManager's foreground API.
            if(Build.VERSION.SDK_INT<34) setForeground(ForegroundInfo(DownloadScheduling.WORKER_NOTICE,
                DownloadScheduling.notification(applicationContext,"Preparando downloads")))
            val again=DownloadEngine(applicationContext).run({ text ->
                runCatching { applicationContext.getSystemService(NotificationManager::class.java)
                    .notify(DownloadScheduling.WORKER_NOTICE,DownloadScheduling.notification(applicationContext,text)) }
                DownloadScheduling.publish(applicationContext)
            }, if(Build.VERSION.SDK_INT>=34) 8*60_000L else Long.MAX_VALUE, serviceRevision = revision)
            if(again) Result.retry() else Result.success()
        } catch(cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { android.util.Log.w("ReiVexDownloads", "Transferência interrompida: ${failure.javaClass.simpleName}"); Result.retry() }
        finally { applicationContext.getSystemService(NotificationManager::class.java).cancel(DownloadScheduling.WORKER_NOTICE); withContext(NonCancellable+Dispatchers.IO) {DownloadSnapshots.refresh(applicationContext);DownloadScheduling.publish(applicationContext)} }
    }
}

@androidx.annotation.Keep
class DownloadScheduledWake(context: Context, parameters: WorkerParameters): CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val revision = inputData.getLong(DownloadManualService.JOB_EPOCH, -1L).takeIf { it >= 0 }
        if (!DownloadManualService.admits(applicationContext, revision)) return Result.success()
        return try {
            val id = inputData.getString("id") ?: return Result.success()
            val at = inputData.getLong("at", -1L)
            val item = withContext(Dispatchers.IO) {
                val store = DownloadStore(applicationContext)
                val heldQueues = store.heldDownloadQueueIds()
                store.get(id)?.takeUnless { it.queueGroupId in heldQueues }
            } ?: return Result.success()
            if (item.state !in DownloadState.pending || downloadQueueNextAt(item.json) != at) {
                return Result.success()
            }
            // A manual system clock change can make Android's elapsed-time wake early.
            if (System.currentTimeMillis() < at) return Result.retry()
            DownloadScheduling.schedule(applicationContext, userInitiated = false, ensureSuccessor = true,
                    expectedServiceRevision = revision)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }
}

@androidx.annotation.Keep
class DownloadQueueWindowWake(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val revision = inputData.getLong(DownloadManualService.JOB_EPOCH, -1L).takeIf { it >= 0 }
        if (!DownloadManualService.admits(applicationContext, revision)) return@withContext Result.success()
        try {
            val groupId = inputData.getString("group") ?: return@withContext Result.success()
            val now = System.currentTimeMillis()
            if (now < inputData.getLong("at", Long.MAX_VALUE)) return@withContext Result.retry()
            val store = DownloadStore(applicationContext)
            store.ready()
            val group = store.downloadQueues().firstOrNull { it.id == groupId } ?: return@withContext Result.success()
            if (group.allowsQueueStart(now) && store.all().any {
                    it.queueGroupId == groupId && downloadQueueEligible(it.json, now)
                }) {
                DownloadScheduling.schedule(applicationContext, userInitiated = false, ensureSuccessor = true,
                    expectedServiceRevision = revision)
            } else {
                // This can be a stale wake after changing the schedule or a
                // wake delayed past today's allowed time by Android.
                DownloadScheduling.scheduleWakes(applicationContext, expectedServiceRevision = revision)
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }
}

/** Rechecks the current limit and queue at the UTC boundary without retrying each download. */
@androidx.annotation.Keep
class DownloadHttpBudgetResetWake(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val revision = inputData.getLong(DownloadManualService.JOB_EPOCH, -1L).takeIf { it >= 0 }
        if (!DownloadManualService.admits(applicationContext, revision)) return@withContext Result.success()
        try {
            val now = System.currentTimeMillis()
            val scheduled = inputData.getLong("at", 0L)
            if (scheduled <= 0L) return@withContext Result.success()
            val current = downloadTrafficBudgetStatus(applicationContext, now)
            if (current.deferUntil != null) {
                if (current.deferUntil == scheduled && now < scheduled) {
                    // A clock rollback can make an elapsed-time wake early. Let
                    // a different worker replace the delay, rather than retrying
                    // or trying to replace this currently running reset itself.
                    val admission = revision ?: DownloadManualService.read(applicationContext).revision
                    DownloadManualService.register(applicationContext, admission) {
                        val reconcile = OneTimeWorkRequestBuilder<DownloadQueueClockReconciler>()
                            .addTag(DownloadManualService.WAKE_TAG)
                            .setInputData(workDataOf(DownloadManualService.JOB_EPOCH to admission)).build()
                        WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                            "reivex.queue-clock-reconcile", ExistingWorkPolicy.APPEND_OR_REPLACE, reconcile,
                        ).await()
                    }
                } else {
                    DownloadScheduling.scheduleWakes(applicationContext, expectedServiceRevision = revision)
                }
                return@withContext Result.success()
            }
            val store = DownloadStore(applicationContext)
            store.ready()
            val groups = store.downloadQueues().associateBy { it.id }
            if (store.all().any { it.isSubjectToHttpTarget() &&
                    groups[it.queueGroupId].allowsQueueStart(now) && downloadQueueEligible(it.json, now)
                }) {
                DownloadScheduling.schedule(applicationContext, userInitiated = false, ensureSuccessor = true,
                    expectedServiceRevision = revision)
            } else {
                DownloadScheduling.scheduleWakes(applicationContext, expectedServiceRevision = revision)
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A synchronously failing scheduling/DB operation is distinct
            // from reaching a target and may be retried by the platform.
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }
}

@androidx.annotation.Keep
class DownloadQueueClockReconciler(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val revision = inputData.getLong(DownloadManualService.JOB_EPOCH, -1L).takeIf { it >= 0 }
        if (!DownloadManualService.admits(applicationContext, revision)) return@withContext Result.success()
        try {
            val store = DownloadStore(applicationContext)
            store.ready()
            if (store.downloadQueues().any { it.window != null } ||
                downloadTrafficBudgetTargets(applicationContext).enabled) {
                val fromAlarm = inputData.getBoolean("fromBoundaryAlarm", false)
                DownloadScheduling.schedule(applicationContext, userInitiated = false,
                    ensureSuccessor = !fromAlarm, rebaseQueueWindowWakes = !fromAlarm, expectedServiceRevision = revision)
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }
}

/** Protected Android clock changes and this app's explicit, immutable boundary alarm. */
class DownloadQueueClockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val fromAlarm = intent.action == DownloadQueueBoundaryAlarm.ACTION
        if (!fromAlarm && intent.action != Intent.ACTION_TIME_CHANGED && intent.action != Intent.ACTION_TIMEZONE_CHANGED) return
        DownloadQueueBoundaryAlarm.consumed()
        val admission = DownloadManualService.read(context)
        if (!admission.enabled) return
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                withTimeout(8_000L) {
                    // Keep the broadcast short; do not scan the database and
                    // enqueue potentially many rescheduled wakes in this scope.
                    // Serialize multiple clock events without stopping an
                    // ongoing reconciliation halfway through.
                    val request = OneTimeWorkRequestBuilder<DownloadQueueClockReconciler>()
                        .addTag(DownloadManualService.WAKE_TAG)
                        .setInputData(workDataOf("fromBoundaryAlarm" to fromAlarm,
                            DownloadManualService.JOB_EPOCH to admission.revision)).build()
                    DownloadManualService.register(appContext, admission.revision) {
                        WorkManager.getInstance(appContext).enqueueUniqueWork("reivex.queue-clock-reconcile",
                            if (fromAlarm) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.APPEND_OR_REPLACE, request).await()
                    }
                }
            } catch (_: TimeoutCancellationException) {
                // The persistent wakes still recheck wall time and the current window.
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The normal queue entry point can recalculate on return.
            } finally {
                pending.finish()
            }
        }
    }
}

class DownloadPauseReceiver: BroadcastReceiver() {
    override fun onReceive(context: Context,intent: Intent) {
        val pending=goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val store=DownloadStore(context); store.ready()
                val id=intent.getStringExtra("id")
                if(id!=null) {
                    val command=intent.getStringExtra("command") ?: "pause"
                    if(command in setOf("pause","resume","cancel"))store.control(id,command)
                    if(command=="resume")DownloadScheduling.schedule(context)
                } else store.all().filter { it.state in DownloadState.pending && it.state!="SAVING" }.forEach { store.control(it.id,"pause") }
                DownloadSnapshots.refresh(context)
                DownloadScheduling.publish(context)
            } catch (_: Exception) { /* No background callback may crash the application. */ }
            finally { pending.finish() }
        }
    }
}
