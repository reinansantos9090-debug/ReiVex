package com.reivex.browser.overlay

import android.app.Activity
import android.app.AppOpsManager
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.reivex.browser.downloads.CompletedDownloadRecordUndoPolicy
import com.reivex.browser.downloads.DownloadSnapshots
import com.reivex.browser.widgets.DownloadWidgetPolicy
import com.reivex.browser.widgets.DownloadWidgetSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** One passive, app-owned overlay. It never starts a service, reads credentials or opens the store. */
internal object DownloadProgressOverlay {
    val available get() = Build.VERSION.SDK_INT >= 26
    private const val PREFS = "download_progress_overlay_v1"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val config = MutableStateFlow(DownloadOverlayConfig())
    private val permitted = MutableStateFlow(false)
    private val outsideApp = MutableStateFlow(true)
    private var app: Application? = null
    private var observer: Job? = null
    private var appOpsListener: AppOpsManager.OnOpChangedListener? = null
    private var resumed = 0
    private var window: ProgressWindow? = null
    val windowFailure = MutableStateFlow(false)

    fun initialize(application: Application) {
        if (!available || app != null) return
        app = application
        config.value = read(application)
        // Keep this callback even when disabled so enabling inside the settings screen never
        // briefly puts a window over that screen. This does not observe queue or app ops.
        object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                resumed++
                outsideApp.value = false
                hide()
                if (config.value.enabled) refreshPermission(activity)
            }
            override fun onActivityPaused(activity: Activity) {
                resumed = (resumed - 1).coerceAtLeast(0)
                outsideApp.value = resumed == 0
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }.also(application::registerActivityLifecycleCallbacks)
        application.registerComponentCallbacks(object : android.content.ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                window?.resize(config.value)
            }
            override fun onLowMemory() = Unit
        })
        reconcile(application)
    }

    fun read(context: Context): DownloadOverlayConfig {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        fun int(key: String, fallback: Int) = runCatching { prefs.getInt(key, fallback) }.getOrDefault(fallback)
        fun string(key: String, fallback: String) = runCatching { prefs.getString(key, fallback) ?: fallback }.getOrDefault(fallback)
        return DownloadOverlayPolicy.sanitize(DownloadOverlayConfig(
            enabled = runCatching { prefs.getBoolean("enabled", false) }.getOrDefault(false),
            placement = DownloadOverlayPlacement.entries.firstOrNull { it.name == string("placement", "") }
                ?: DownloadOverlayPlacement.TOP_CENTER,
            widthPercent = int("width", 70),
            heightDp = int("height", 36),
            opacityPercent = int("opacity", 65),
            foreground = string("foreground", "blue"),
            background = string("background", "slate"),
        ))
    }

    fun save(context: Context, value: DownloadOverlayConfig) {
        if (!available) return
        val safe = DownloadOverlayPolicy.sanitize(value)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", safe.enabled)
            .putString("placement", safe.placement.name)
            .putInt("width", safe.widthPercent)
            .putInt("height", safe.heightDp)
            .putInt("opacity", safe.opacityPercent)
            .putString("foreground", safe.foreground)
            .putString("background", safe.background)
            .apply()
        windowFailure.value = false
        config.value = safe
        app?.let(::reconcile)
    }

    fun permissionGranted(context: Context): Boolean = available &&
        runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

    fun refreshPermission(context: Context) {
        permitted.value = permissionGranted(context)
        if (!permitted.value) hide()
    }

    private fun reconcile(application: Application) {
        val ops = application.getSystemService(AppOpsManager::class.java)
        if (!config.value.enabled) {
            appOpsListener?.let { runCatching { ops?.stopWatchingMode(it) } }
            appOpsListener = null
            observer?.cancel()
            observer = null
            hide()
            return
        }
        if (appOpsListener == null && ops != null) {
            val listener = AppOpsManager.OnOpChangedListener { _, _ ->
                scope.launch { refreshPermission(application) }
            }
            if (runCatching {
                    ops.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, application.packageName, listener)
                }.isSuccess) appOpsListener = listener
        }
        refreshPermission(application)
        if (observer?.isActive == true) return
        observer = scope.launch {
            // Do not subscribe to progress when the permission is absent or ReiVex is visible.
            combine(permitted, outsideApp) { allow, outside -> allow && outside }.collectLatest windowAvailability@ { show ->
                if (!show) {
                    hide()
                    return@windowAvailability
                }
                var previous: DownloadWidgetSnapshot? = null
                var previousConfig: DownloadOverlayConfig? = null
                var publishedAt = 0L
                combine(DownloadSnapshots.items, config) { rows, current -> rows to current }
                    .collectLatest progress@ { (rows, current) ->
                        if (!permissionGranted(application)) {
                            permitted.value = false
                            hide()
                            return@progress
                        }
                        val snapshot = withContext(Dispatchers.Default) {
                            DownloadWidgetPolicy.summarize(rows.asSequence()
                                .filterNot { it.json.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) }
                                .map { row ->
                                    DownloadWidgetPolicy.Transfer(
                                        row.json.optString("state"),
                                        (row.json.opt("bytes") as? Number)?.toLong(),
                                        (row.json.opt("total") as? Number)?.toLong(),
                                        row.json.optBoolean("hls") || row.json.optBoolean("adaptiveDash"),
                                    )
                                })
                        }
                        if (!DownloadOverlayPolicy.show(current.enabled, permitted.value, outsideApp.value, snapshot)) {
                            hide()
                            previous = null
                            return@progress
                        }
                        val now = SystemClock.elapsedRealtime()
                        if (window == null || current != previousConfig ||
                            DownloadWidgetPolicy.shouldPublish(previous, snapshot, publishedAt, now)
                        ) {
                            if (windowFailure.value) return@progress
                            val target = window ?: runCatching { ProgressWindow(application) }.getOrNull()
                            if (target == null || !target.render(current, snapshot)) {
                                target?.remove()
                                window = null
                                windowFailure.value = true
                            } else {
                                window = target
                                previous = snapshot
                                previousConfig = current
                                publishedAt = now
                            }
                        }
                    }
            }
        }
    }

    private fun hide() {
        window?.remove()
        window = null
    }
}

@Suppress("DEPRECATION")
@androidx.annotation.RequiresApi(26)
private class ProgressWindow(application: Application) {
    private val context = if (Build.VERSION.SDK_INT >= 30) {
        application.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    } else application
    private val manager = requireNotNull(context.getSystemService(WindowManager::class.java))
    private val wrap = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        setPadding(dp(10), dp(3), dp(10), dp(3))
    }
    private val title = TextView(context).apply {
        setTextColor(android.graphics.Color.WHITE)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
    }
    private val track = android.widget.FrameLayout(context)
    private val indicator = View(context)
    private val params = WindowManager.LayoutParams(
        1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_SECURE,
        PixelFormat.TRANSLUCENT,
    ).apply { setTitle("Progresso ReiVex") }
    private var attached = false
    private var previousConfig: DownloadOverlayConfig? = null
    private var currentSnapshot: DownloadWidgetSnapshot? = null

    init {
        wrap.addView(title, LinearLayout.LayoutParams(-1, -2))
        wrap.addView(track, LinearLayout.LayoutParams(-1, dp(4)))
        track.addView(indicator, android.widget.FrameLayout.LayoutParams(0, -1, Gravity.LEFT))
    }

    fun render(config: DownloadOverlayConfig, snapshot: DownloadWidgetSnapshot): Boolean = runCatching {
        val configChanged = config != previousConfig
        if (configChanged) {
            updateLayout(config)
            wrap.background = rounded(DownloadOverlayPolicy.backgroundColors.first { it.id == config.background }.rgb.toInt(), 16)
            track.background = rounded(0xFF575965.toInt(), 4)
            indicator.background = rounded(DownloadOverlayPolicy.progressColors.first { it.id == config.foreground }.rgb.toInt(), 4)
        }
        updateReading(snapshot)
        if (!attached) {
            manager.addView(wrap, params)
            attached = true
        } else if (configChanged) manager.updateViewLayout(wrap, params)
        previousConfig = config
        currentSnapshot = snapshot
    }.isSuccess

    fun resize(config: DownloadOverlayConfig) {
        val snapshot = currentSnapshot ?: return
        previousConfig = null
        if (!render(config, snapshot)) remove()
    }

    fun remove() {
        if (!attached) return
        runCatching { manager.removeViewImmediate(wrap) }
        attached = false
    }

    private fun updateReading(snapshot: DownloadWidgetSnapshot) {
        val percent = snapshot.bytePercent
        title.text = when {
            percent != null -> "ReiVex · ${snapshot.active} · $percent%"
            snapshot.finishing -> "ReiVex · Finalizando"
            else -> "ReiVex · ${snapshot.active} em andamento"
        }
        track.visibility = if (percent == null) View.GONE else View.VISIBLE
        indicator.layoutParams = android.widget.FrameLayout.LayoutParams(
            ((params.width - dp(20)).coerceAtLeast(0) * (percent ?: 0) / 100), -1, Gravity.LEFT,
        )
    }

    private fun updateLayout(config: DownloadOverlayConfig) {
        val displayWidth = if (Build.VERSION.SDK_INT >= 30) {
            val metrics = manager.currentWindowMetrics
            val limits = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            metrics.bounds.width() - limits.left - limits.right
        } else android.util.DisplayMetrics().also(manager.defaultDisplay::getMetrics).widthPixels
        params.width = DownloadOverlayPolicy.widthPixels(displayWidth, config.widthPercent, dp(116))
        params.height = config.heightDp.let(::dp).coerceAtLeast(
            kotlin.math.ceil(title.textSize * 1.3).toInt() + dp(10),
        )
        val edge = when (config.placement) {
            DownloadOverlayPlacement.TOP_LEFT, DownloadOverlayPlacement.BOTTOM_LEFT -> Gravity.LEFT
            DownloadOverlayPlacement.TOP_RIGHT, DownloadOverlayPlacement.BOTTOM_RIGHT -> Gravity.RIGHT
            else -> Gravity.CENTER_HORIZONTAL
        }
        val top = config.placement in DownloadOverlayPlacement.TOP_LEFT..DownloadOverlayPlacement.TOP_RIGHT
        params.gravity = edge or if (top) Gravity.TOP else Gravity.BOTTOM
        params.x = if (edge == Gravity.CENTER_HORIZONTAL) 0 else dp(8)
        params.y = dp(8)
        val touchMaximum = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(InputManager::class.java)?.maximumObscuringOpacityForTouch ?: .75f
        } else 1f
        params.alpha = DownloadOverlayPolicy.opacity(config.opacityPercent, touchMaximum)
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
    }
}
