package com.reivex.browser.downloads

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import java.util.UUID

internal enum class AdvancedDownloadFlag(val key: String, val default: Boolean = false) {
    SCREEN("screen"), CPU("cpu"), WIFI("wifi"), DEFER_THERMAL("defer_thermal"), CONVERT_TS("convert_ts", true),
    KEEP_TS("keep_ts", true), INTERNAL_MEDIA("internal_media"), CLEAN_LATER("clean_later"),
    SUBTITLES("subtitles"), SUBTITLE_VIDEO_FOLDER("subtitle_video_folder"),
    CATEGORY_FOLDERS("category_folders"),
    RANGE_WINDOW("range_window"), BALANCE_HTTP_TAIL("balance_http_tail"), ADAPTIVE_HTTP_CONNECTIONS("adaptive_http_connections"), OKHTTP("okhttp"), PREALLOCATE("preallocate"),
    SHOW_COUNT("show_count", true), PREFER_SHARED("prefer_shared"),
    DISABLE_APP_URLS("disable_app_urls"), DISABLE_BROWSER_URLS("disable_browser_urls"),
}

internal enum class AdvancedDownloadFilter(val label: String) {
    ALL("Todos"), PENDING("Não concluídos"), COMPLETE("Concluídos"), FAILED("Erros"), SCHEDULED("Agendados e atalho do Agendador")
}

internal class DownloadAdvancedPreferences(context: Context) {
    private val context = context.applicationContext
    val store: SharedPreferences = this.context.getSharedPreferences("reivex.advanced_downloads", Context.MODE_PRIVATE)
    fun enabled(flag: AdvancedDownloadFlag): Boolean = store.readDownloadBoolean(flag.key, flag.default)
    fun set(flag: AdvancedDownloadFlag, enabled: Boolean) {
        when (flag) {
            AdvancedDownloadFlag.DISABLE_APP_URLS -> setAlias("DownloadsUrlHandler", enabled)
            AdvancedDownloadFlag.DISABLE_BROWSER_URLS -> setAlias("BrowserUrlHandler", enabled)
            else -> Unit
        }
        store.edit().putBoolean(flag.key, enabled).apply()
    }
    private fun setAlias(suffix: String, disabled: Boolean) {
        context.packageManager.setComponentEnabledSetting(ComponentName(context, "${context.packageName}.$suffix"),
            if (disabled) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            android.content.pm.PackageManager.DONT_KILL_APP)
    }
    var streamOutputFormat: StreamOutputFormat
        get() = preferredStreamOutputFormat(store.readDownloadString(DOWNLOAD_STREAM_OUTPUT_FORMAT, null))
        set(value) { store.edit().putString(DOWNLOAD_STREAM_OUTPUT_FORMAT, value.name).apply() }

    val automaticZipTree: String get() = store.readDownloadString(AUTO_ZIP_TREE, "").orEmpty()
    val automaticZipEnabled: Boolean get() = store.readDownloadBoolean(AUTO_ZIP_ENABLED, false)
    val automaticZipLastResult: String? get() = store.readDownloadString(AUTO_ZIP_LAST_RESULT, null)

    fun setAutomaticZipTree(uri: Uri) {
        val edit = store.edit().putString(AUTO_ZIP_TREE, uri.toString()).remove(AUTO_ZIP_LAST_RESULT)
        if (automaticZipEnabled) edit.putString(AUTO_ZIP_APPROVAL, UUID.randomUUID().toString())
        edit.apply()
    }

    fun setAutomaticZipEnabled(enabled: Boolean) {
        val edit = store.edit().putBoolean(AUTO_ZIP_ENABLED, enabled)
        if (enabled) edit.putString(AUTO_ZIP_APPROVAL, UUID.randomUUID().toString())
        else edit.remove(AUTO_ZIP_APPROVAL)
        edit.apply()
    }

    fun automaticZipApproval(): String? = store.readDownloadString(AUTO_ZIP_APPROVAL, null)

    fun recordAutomaticZipResult(result: String) {
        store.edit().putString(AUTO_ZIP_LAST_RESULT, result).apply()
    }

    var defaultOpener: ComponentName?
        get() = store.readDownloadString("file_opener", null)?.let(ComponentName::unflattenFromString)
        set(value) { store.edit().putString("file_opener", value?.flattenToString()).apply() }

    var scheduleMinutes: Int
        get() = store.readDownloadInt("schedule_minutes", 0).coerceIn(0, 1440)
        set(value) { store.edit().putInt("schedule_minutes", value.coerceIn(0, 1440)).apply() }

    fun queueStart(now: Long): Long = advancedQueueStart(now, scheduleMinutes)

    var filters: Set<AdvancedDownloadFilter>
        get() = store.readDownloadStringSet("visible_filters")?.let(::advancedDownloadFilters)
            ?: setOf(AdvancedDownloadFilter.ALL, AdvancedDownloadFilter.PENDING, AdvancedDownloadFilter.COMPLETE)
        set(value) { store.edit().putStringSet("visible_filters", value.map { it.name }.toSet()).apply() }

    fun accepts(intent: Intent, browser: Boolean) = intent.action != Intent.ACTION_VIEW ||
        !intent.data?.scheme.orEmpty().let { it.equals("http", true) || it.equals("https", true) } ||
        !enabled(if (browser) AdvancedDownloadFlag.DISABLE_BROWSER_URLS else AdvancedDownloadFlag.DISABLE_APP_URLS)

    fun registerScreenPolicy(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                // Root is always applied on resume; the settings screen updates its current window instantly.
                applyScreenPolicy(activity)
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) {
                if (activity.packageName == app.packageName) DownloadForegroundTracker.onStarted(activity)
            }
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) {
                if (activity.packageName == app.packageName) DownloadForegroundTracker.onStopped(activity)
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
    fun applyScreenPolicy(activity: Activity) {
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (enabled(AdvancedDownloadFlag.SCREEN)) activity.window.addFlags(flag)
        else activity.window.clearFlags(flag)
    }
}

internal fun advancedQueueStart(now: Long, minutes: Int): Long =
    if (minutes <= 0) 0L else now + minutes.coerceAtMost(1440) * 60_000L

internal fun advancedDownloadFilters(raw: Set<String>): Set<AdvancedDownloadFilter> =
    AdvancedDownloadFilter.entries.filter { it.name in raw }.toSet().ifEmpty { setOf(AdvancedDownloadFilter.ALL) }


/** Stable queue and preference key. Older items use their existing MP4 behavior. */
internal const val DOWNLOAD_STREAM_OUTPUT_FORMAT = "stream_output_format"

internal fun preferredStreamOutputFormat(value:String?):StreamOutputFormat =
    StreamOutputFormat.entries.firstOrNull { it.name == value } ?: StreamOutputFormat.MP4

private const val AUTO_ZIP_ENABLED = "auto_zip_enabled"
private const val AUTO_ZIP_TREE = "auto_zip_tree"
private const val AUTO_ZIP_APPROVAL = "auto_zip_approval"
private const val AUTO_ZIP_LAST_RESULT = "auto_zip_last_result"
