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
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.reivex.browser.downloads.CompletedDownloadRecordUndoPolicy
import com.reivex.browser.downloads.DownloadSnapshots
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
            textColor = string("text_color", "white"),
            textSizeSp = int("text_sp", 12),
            rowHeightDp = int("row_dp", 20),
            horizontalOffsetDp = int("x_dp", 0),
            verticalOffsetDp = int("y_dp", 8),
            mode = DownloadOverlayMode.entries.firstOrNull { it.name == string("mode", "") } ?: DownloadOverlayMode.TOTAL,
            fields = string("fields", DownloadOverlayConfig().fields.joinToString(",") { it.name })
                .split(',').mapNotNull { raw -> DownloadOverlayField.entries.firstOrNull { it.name == raw } }.toSet(),
            showBar = runCatching { prefs.getBoolean("show_bar", true) }.getOrDefault(true),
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
            .putString("text_color", safe.textColor)
            .putInt("text_sp", safe.textSizeSp)
            .putInt("row_dp", safe.rowHeightDp)
            .putInt("x_dp", safe.horizontalOffsetDp)
            .putInt("y_dp", safe.verticalOffsetDp)
            .putString("mode", safe.mode.name)
            .putString("fields", safe.fields.joinToString(",") { it.name })
            .putBoolean("show_bar", safe.showBar)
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
                var previous: DownloadOverlayReading? = null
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
                            DownloadOverlayPolicy.reading(rows.asSequence()
                                .filterNot { it.json.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) }
                                .map { row ->
                                    DownloadOverlayTransfer(
                                        row.id,
                                        row.json.optString("state"),
                                        (row.json.opt("bytes") as? Number)?.toLong(),
                                        (row.json.opt("total") as? Number)?.toLong(),
                                        (row.json.opt("speed") as? Number)?.toLong(),
                                        row.json.optBoolean("hls") || row.json.optBoolean("adaptiveDash"),
                                    )
                                }, current.mode, previous?.selectedId)
                        }
                        if (!DownloadOverlayPolicy.show(current.enabled, permitted.value, outsideApp.value, snapshot)) {
                            hide()
                            previous = null
                            return@progress
                        }
                        val now = SystemClock.elapsedRealtime()
                        if (window == null || current != previousConfig ||
                            DownloadOverlayPolicy.shouldPublish(previous, snapshot, now - publishedAt)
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
    private val lines = List(DownloadOverlayField.entries.size + 1) {
        TextView(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
    }
    private val track = android.widget.FrameLayout(context)
    private val indicator = View(context)
    private val params = WindowManager.LayoutParams(
        1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_SECURE,
        PixelFormat.TRANSLUCENT,
    ).apply {
        setTitle("Progresso ReiVex")
        if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
        }
        if (Build.VERSION.SDK_INT >= 30) {
            setFitInsetsTypes(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            setFitInsetsIgnoringVisibility(true)
        }
    }
    private var attached = false
    private var previousConfig: DownloadOverlayConfig? = null
    private var currentSnapshot: DownloadOverlayReading? = null

    init {
        lines.forEach { wrap.addView(it, LinearLayout.LayoutParams(-1, -2)) }
        wrap.addView(track, LinearLayout.LayoutParams(-1, dp(4)))
        track.addView(indicator, android.widget.FrameLayout.LayoutParams(0, -1, Gravity.LEFT))
    }

    fun render(config: DownloadOverlayConfig, snapshot: DownloadOverlayReading): Boolean = runCatching {
        val configChanged = config != previousConfig
        if (configChanged) {
            val textColor = DownloadOverlayPolicy.progressColors.first { it.id == config.textColor }.rgb.toInt()
            lines.forEach { line ->
                line.setTextColor(textColor)
                line.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, config.textSizeSp.toFloat())
            }
            wrap.background = rounded(DownloadOverlayPolicy.backgroundColors.first { it.id == config.background }.rgb.toInt(), 16)
            track.background = rounded(0xFF575965.toInt(), 4)
            indicator.background = rounded(DownloadOverlayPolicy.progressColors.first { it.id == config.foreground }.rgb.toInt(), 4)
        }
        val entries = readingLines(config, snapshot)
        val showsBar = config.showBar && snapshot.percent != null
        val geometry = layout(config, entries.size, showsBar)
        updateReading(entries, geometry.rows, geometry.rowHeight, snapshot.percent.takeIf { showsBar })
        if (!attached) {
            manager.addView(wrap, params)
            attached = true
        } else if (configChanged || geometry.updated) manager.updateViewLayout(wrap, params)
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

    private fun readingLines(config: DownloadOverlayConfig, reading: DownloadOverlayReading): List<String> = buildList {
        val header = if (config.mode == DownloadOverlayMode.ONE) "ReiVex · 1 download" else "ReiVex"
        val active = if (DownloadOverlayField.ACTIVE in config.fields) " · ${reading.active} ativos" else ""
        add(header + active)
        if (DownloadOverlayField.PERCENT in config.fields && reading.percent != null) add("${reading.percent}%")
        if (DownloadOverlayField.STATUS in config.fields) {
            add(if (reading.finishing) "Finalizando" else "Em andamento")
        }
        if (DownloadOverlayField.BYTES in config.fields) reading.bytes?.let { bytes ->
            val amount = Formatter.formatShortFileSize(context, bytes)
            add(reading.total?.let { "$amount de ${Formatter.formatShortFileSize(context, it)}" } ?: "$amount recebidos")
        }
        if (DownloadOverlayField.SPEED in config.fields) reading.speed?.let { add("${Formatter.formatShortFileSize(context, it)}/s") }
        if (DownloadOverlayField.WAITING in config.fields) add("${reading.waiting} em espera")
    }

    private fun updateReading(entries: List<String>, rows: Int, rowHeight: Int, percent: Int?) {
        lines.forEachIndexed { index, view ->
            val label = entries.getOrNull(index).takeIf { index < rows }
            view.visibility = if (label == null) View.GONE else View.VISIBLE
            if (label != null) {
                if (view.text != label) view.text = label
                if (view.layoutParams.height != rowHeight) view.layoutParams = LinearLayout.LayoutParams(-1, rowHeight)
            }
        }
        track.visibility = if (percent == null) View.GONE else View.VISIBLE
        val width = ((params.width - dp(20)).coerceAtLeast(0).toLong() * (percent ?: 0) / 100).toInt()
        if (indicator.layoutParams.width != width) {
            indicator.layoutParams = android.widget.FrameLayout.LayoutParams(width, -1, Gravity.LEFT)
        }
    }

    private data class Layout(val rows: Int, val rowHeight: Int, val updated: Boolean)

    private fun layout(config: DownloadOverlayConfig, entryCount: Int, barShown: Boolean): Layout {
        val (displayWidth, displayHeight) = if (Build.VERSION.SDK_INT >= 30) {
            val metrics = manager.currentWindowMetrics
            val limits = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            (metrics.bounds.width() - limits.left - limits.right) to
                (metrics.bounds.height() - limits.top - limits.bottom)
        } else android.util.DisplayMetrics().also(manager.defaultDisplay::getMetrics).let { it.widthPixels to it.heightPixels }

        val rowHeight = dp(config.rowHeightDp).coerceAtLeast(
            kotlin.math.ceil(lines.first().paint.fontSpacing.toDouble()).toInt(),
        ).coerceAtLeast(1)
        val insetHeight = dp(6) + if (barShown) dp(4) else 0
        // Hold back optional rows before overflowing a short landscape safe area.
        val maxHeight = (displayHeight / 3).coerceAtLeast(rowHeight + insetHeight)
        val visibleRows = entryCount.coerceIn(1, ((maxHeight - insetHeight) / rowHeight).coerceAtLeast(1))
        val preferredHeight = (visibleRows * rowHeight + insetHeight).coerceAtLeast(dp(config.heightDp))
        val preferredWidth = DownloadOverlayPolicy.widthPixels(displayWidth, config.widthPercent, dp(116))
        val g = DownloadOverlayPolicy.geometry(
            displayWidth, displayHeight, preferredWidth, preferredHeight, config.placement,
            dp(config.horizontalOffsetDp), dp(config.verticalOffsetDp),
        )
        val edge = when (config.placement) {
            DownloadOverlayPlacement.TOP_LEFT, DownloadOverlayPlacement.BOTTOM_LEFT -> Gravity.LEFT
            DownloadOverlayPlacement.TOP_RIGHT, DownloadOverlayPlacement.BOTTOM_RIGHT -> Gravity.RIGHT
            else -> Gravity.CENTER_HORIZONTAL
        }
        val top = config.placement in DownloadOverlayPlacement.TOP_LEFT..DownloadOverlayPlacement.TOP_RIGHT
        val gravity = edge or if (top) Gravity.TOP else Gravity.BOTTOM
        val touchMaximum = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(InputManager::class.java)?.maximumObscuringOpacityForTouch ?: .75f
        } else 1f
        val alpha = DownloadOverlayPolicy.opacity(config.opacityPercent, touchMaximum)
        val changed = params.width != g.width || params.height != g.height || params.x != g.x ||
            params.y != g.y || params.gravity != gravity || params.alpha != alpha
        params.width = g.width
        params.height = g.height
        params.gravity = gravity
        params.x = g.x
        params.y = g.y
        params.alpha = alpha
        return Layout(visibleRows, rowHeight, changed)
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
    }
}
