package com.reivex.browser.medialibrary.video

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Persisted gesture options for the local video player. */
internal data class PlayerGestureSettings(
    val volumeEnabled: Boolean = false,
    val brightnessEnabled: Boolean = false,
    val horizontalSeekEnabled: Boolean = false,
    val doubleTapEnabled: Boolean = true,
    val longPressEnabled: Boolean = false,
    val seekSeconds: Int = 10,
    val longPressSpeed: Float = 2f,
    val pinchZoomEnabled: Boolean = false,
    /** Runtime state. These are not written to preferences. */
    val locked: Boolean = false,
    val inPictureInPicture: Boolean = false,
)

/** Effects are deliberately delegated to the host Activity so its window/audio state stays authoritative. */
internal data class VideoGestureCallbacks(
    /** Incremental signed fraction per motion sample, clamped to [-0.12, 0.12]. Up is positive. */
    val onBrightnessDelta: (Float) -> Unit = {},
    /** Incremental signed fraction per motion sample, clamped to [-0.12, 0.12]. Up is positive. */
    val onVolumeDelta: (Float) -> Unit = {},
    val onSeekPreview: (Long) -> Unit = {},
    /** Called once for a completed swipe or double-tap seek. */
    val onSeekCommit: (Long) -> Unit = {},
    /** Applies a temporary speed while long-pressing. */
    val onApplySpeed: (Float) -> Unit = {},
    /** Notifies the host after the player restores its pre-gesture speed. */
    val onRestoreSpeed: (Float) -> Unit = {},
    val onFeedback: (String) -> Unit = {},
    /** Optional host behavior for a tap while gestures are locked. */
    val onTap: () -> Unit = {},
)

/**
 * Observes gestures above Media3's video content while always forwarding the original touch stream
 * to PlayerView. Native transport buttons and subtitle rendering therefore retain their normal
 * dispatch path. Touches that begin on a visible clickable controller element are excluded.
 */
internal class VideoGesturePlayerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    player: () -> Player? = { null },
    settings: () -> PlayerGestureSettings = { PlayerGestureSettings() },
    callbacks: VideoGestureCallbacks = VideoGestureCallbacks(),
) : PlayerView(context, attrs) {
    private val detector = GestureDetector(context, GestureListener())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var playerProvider: () -> Player? = player
    private var boundPlayer: Player? = null
    private var captureTouchStream = false
    private var temporarySpeedPlayer: Player? = null
    private var settingsProvider: () -> PlayerGestureSettings = settings
    private var effects: VideoGestureCallbacks = callbacks
    private var startX = 0f
    private var startY = 0f
    private var lastY = 0f
    private var startPositionMs = 0L
    private var seekTargetMs = 0L
    private var gestureMode = VideoGesturePolicy.Mode.IDLE
    private var ignoreUntilUp = false
    private var startAllowed = false
    private var tapEligible = false
    private var lastPreviewAt = 0L
    private val temporarySpeed = TemporaryPlaybackSpeed()
    private var pinchActive = false
    private var zoomScale = 1f
    private var zoomTranslationX = 0f
    private var zoomTranslationY = 0f
    private var lastPanX: Float? = null
    private var lastPanY: Float? = null
    private val scaleDetector = android.view.ScaleGestureDetector(
        context,
        object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: android.view.ScaleGestureDetector): Boolean {
                val options = runCatching(settingsProvider).getOrDefault(PlayerGestureSettings())
                if (!options.pinchZoomEnabled || options.locked || options.inPictureInPicture ||
                    !startAllowed || ignoreUntilUp || videoSurfaceView == null
                ) return false
                pinchActive = true
                gestureMode = VideoGesturePolicy.Mode.PINCH
                lastPanX = detector.focusX
                lastPanY = detector.focusY
                cancelDetector()
                restoreTemporarySpeed()
                return true
            }

            override fun onScale(detector: android.view.ScaleGestureDetector): Boolean {
                if (!pinchActive) return true
                val rawFactor = detector.scaleFactor
                if (!rawFactor.isFinite() || rawFactor <= 0f) return true
                val factor = rawFactor.coerceIn(0.90f, 1.10f)
                val previous = zoomScale
                val next = VideoGesturePolicy.clampZoom(previous * factor, 1f, MAX_ZOOM)
                val ratio = if (previous > 0f) next / previous else 1f
                val pivotX = detector.focusX - width * 0.5f
                val pivotY = detector.focusY - height * 0.5f
                zoomTranslationX += (1f - ratio) * (pivotX - zoomTranslationX)
                zoomTranslationY += (1f - ratio) * (pivotY - zoomTranslationY)
                zoomScale = next
                clampAndApplyZoom()
                return true
            }

            override fun onScaleEnd(detector: android.view.ScaleGestureDetector) {
                pinchActive = false
                lastPanX = null
                lastPanY = null
                if (zoomScale <= MIN_ACTIVE_ZOOM) resetZoom()
            }
        },
    )

    fun updateGestureBindings(
        player: () -> Player?,
        settings: () -> PlayerGestureSettings,
        callbacks: VideoGestureCallbacks,
    ) {
        val nextPlayer = runCatching(player).getOrNull()
        if (isPlayerBindingChanged(boundPlayer, nextPlayer)) {
            restoreTemporarySpeed()
            boundPlayer = nextPlayer
        }
        playerProvider = player
        settingsProvider = settings
        effects = callbacks
        if (!runCatching(settings).getOrDefault(PlayerGestureSettings()).pinchZoomEnabled) {
            cancelScaleDetector()
            resetZoom()
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val options = runCatching(settingsProvider).getOrDefault(PlayerGestureSettings())
            captureTouchStream = VideoGesturePolicy.shouldCaptureTouchStream(
                inPictureInPicture = options.inPictureInPicture,
                touchesControl = touchesControllerControl(event.x, event.y),
                systemGestureEdge = isSystemGestureEdge(event.x, event.y),
            )
        }
        observeGesture(event)
        val handledByPlayerView = super.dispatchTouchEvent(event)
        val capturedByGestureLayer = captureTouchStream
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            captureTouchStream = false
        }
        return handledByPlayerView || capturedByGestureLayer
    }

    override fun onDetachedFromWindow() {
        cancelGesture()
        resetZoom()
        tapEligible = false
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) {
            cancelGesture()
            tapEligible = false
        }
    }

    private fun observeGesture(event: MotionEvent) {
        val options = runCatching(settingsProvider).getOrElse { PlayerGestureSettings() }
        if (options.inPictureInPicture) {
            cancelGesture()
            return
        }
        if (!options.pinchZoomEnabled && zoomScale > 1f) resetZoom()
        if (options.pinchZoomEnabled && !options.locked) scaleDetector.onTouchEvent(event)
        else if (pinchActive) {
            cancelScaleDetector()
            pinchActive = false
            if (zoomScale <= MIN_ACTIVE_ZOOM) resetZoom()
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                restoreTemporarySpeed()
                startX = event.x
                startY = event.y
                lastY = event.y
                gestureMode = VideoGesturePolicy.Mode.IDLE
                ignoreUntilUp = touchesControllerControl(event.x, event.y) || isSystemGestureEdge(event.x, event.y)
                startAllowed = !ignoreUntilUp
                tapEligible = startAllowed
                startPositionMs = currentPlayer()?.currentPosition?.coerceAtLeast(0L) ?: 0L
                seekTargetMs = startPositionMs
                lastPreviewAt = 0L
                if (startAllowed) detector.onTouchEvent(event)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (pinchActive) {
                    restoreTemporarySpeed()
                    cancelDetector(event)
                    gestureMode = VideoGesturePolicy.Mode.PINCH
                    lastPanX = pointerCenterX(event)
                    lastPanY = pointerCenterY(event)
                    tapEligible = false
                    return
                }
                restoreTemporarySpeed()
                cancelDetector(event)
                val mayBecomePinch = VideoGesturePolicy.canBeginPinch(
                    pinchZoomEnabled = options.pinchZoomEnabled,
                    locked = options.locked,
                    inPictureInPicture = options.inPictureInPicture,
                    startAllowed = startAllowed,
                    ignoreUntilUp = ignoreUntilUp,
                )
                if (!mayBecomePinch) {
                    ignoreUntilUp = true
                    startAllowed = false
                }
                gestureMode = VideoGesturePolicy.Mode.CANCELLED
                tapEligible = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!startAllowed || ignoreUntilUp || gestureMode == VideoGesturePolicy.Mode.CANCELLED) return
                if (pinchActive || gestureMode == VideoGesturePolicy.Mode.PINCH) return
                detector.onTouchEvent(event)
                val dx = event.x - startX
                val dy = event.y - startY
                if (options.locked) {
                    if (VideoGesturePolicy.direction(dx, dy, touchSlop) != VideoGesturePolicy.Direction.NONE) {
                        cancelDetector(event)
                        gestureMode = VideoGesturePolicy.Mode.CANCELLED
                        tapEligible = false
                    }
                    return
                }
                if (options.pinchZoomEnabled && zoomScale > MIN_ACTIVE_ZOOM &&
                    VideoGesturePolicy.isMeaningfulMovement(dx, dy, touchSlop)
                ) {
                    if (gestureMode != VideoGesturePolicy.Mode.PAN) {
                        gestureMode = VideoGesturePolicy.Mode.PAN
                        cancelDetector(event)
                        restoreTemporarySpeed()
                        lastPanX = startX
                        lastPanY = startY
                        tapEligible = false
                    }
                    val previousX = lastPanX
                    val previousY = lastPanY
                    if (previousX != null && previousY != null) {
                        zoomTranslationX += event.x - previousX
                        zoomTranslationY += event.y - previousY
                        clampAndApplyZoom()
                    }
                    lastPanX = event.x
                    lastPanY = event.y
                    return
                }
                if (gestureMode == VideoGesturePolicy.Mode.IDLE) {
                    when (VideoGesturePolicy.direction(dx, dy, touchSlop)) {
                        VideoGesturePolicy.Direction.VERTICAL -> {
                            val optionsNow = runCatching(settingsProvider).getOrDefault(options)
                            val side = VideoGesturePolicy.side(startX, width)
                            val enabled = when (side) {
                                VideoGesturePolicy.Side.LEFT -> optionsNow.brightnessEnabled
                                VideoGesturePolicy.Side.RIGHT -> optionsNow.volumeEnabled
                                VideoGesturePolicy.Side.CENTER -> false
                            }
                            if (enabled) {
                                gestureMode = VideoGesturePolicy.Mode.VERTICAL
                                tapEligible = false
                                cancelDetector(event)
                                restoreTemporarySpeed()
                                applyVerticalDelta(startY, event.y)
                            }
                        }
                        VideoGesturePolicy.Direction.HORIZONTAL -> {
                            val p = currentPlayer()
                            val duration = p?.duration ?: 0L
                            val optionsNow = runCatching(settingsProvider).getOrDefault(options)
                            if (optionsNow.horizontalSeekEnabled && duration > 0L) {
                                gestureMode = VideoGesturePolicy.Mode.HORIZONTAL_SEEK
                                tapEligible = false
                                startPositionMs = p?.currentPosition?.coerceIn(0L, duration) ?: 0L
                                seekTargetMs = startPositionMs
                                cancelDetector(event)
                                restoreTemporarySpeed()
                                updateSeekPreview(dx)
                            } else {
                                // Match the old behavior: a horizontal swipe cannot turn into a tap.
                                gestureMode = VideoGesturePolicy.Mode.HORIZONTAL_IGNORED
                                tapEligible = false
                                cancelDetector(event)
                                restoreTemporarySpeed()
                            }
                        }
                        VideoGesturePolicy.Direction.NONE -> Unit
                    }
                } else if (gestureMode == VideoGesturePolicy.Mode.VERTICAL) {
                    applyVerticalDelta(lastY, event.y)
                } else if (gestureMode == VideoGesturePolicy.Mode.HORIZONTAL_SEEK) {
                    updateSeekPreview(dx)
                }
                lastY = event.y
            }
            MotionEvent.ACTION_UP -> {
                if (startAllowed && !ignoreUntilUp) detector.onTouchEvent(event)
                when (gestureMode) {
                    VideoGesturePolicy.Mode.VERTICAL -> Unit
                    VideoGesturePolicy.Mode.HORIZONTAL_SEEK -> {
                        val p = currentPlayer()
                        if (p != null && p.duration > 0L) {
                            seekTargetMs = seekTargetMs.coerceIn(0L, p.duration)
                            effects.onSeekCommit(seekTargetMs)
                        }
                    }
                    else -> Unit
                }
                restoreTemporarySpeed()
                pinchActive = false
                lastPanX = null
                lastPanY = null
                resetGesture()
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelDetector(event)
                restoreTemporarySpeed()
                pinchActive = false
                lastPanX = null
                lastPanY = null
                resetGesture()
                tapEligible = false
            }
        }
    }

    private fun applyVerticalDelta(fromY: Float, toY: Float) {
        if (height <= 0) return
        val fraction = VideoGesturePolicy.verticalDeltaFraction(toY - fromY, height)
        if (fraction == 0f) return
        when (VideoGesturePolicy.side(startX, width)) {
            VideoGesturePolicy.Side.LEFT -> if (runCatching { settingsProvider().brightnessEnabled }.getOrDefault(false)) {
                effects.onBrightnessDelta(fraction)
            }
            VideoGesturePolicy.Side.RIGHT -> if (runCatching { settingsProvider().volumeEnabled }.getOrDefault(false)) {
                effects.onVolumeDelta(fraction)
            }
            VideoGesturePolicy.Side.CENTER -> Unit
        }
    }

    private fun updateSeekPreview(deltaX: Float) {
        val p = currentPlayer() ?: return
        if (p.duration <= 0L || width <= 0) return
        seekTargetMs = VideoGesturePolicy.horizontalSeekTarget(
            startPositionMs = startPositionMs,
            deltaX = deltaX,
            viewportWidth = width.toFloat(),
            durationMs = p.duration,
        )
        val now = SystemClock.uptimeMillis()
        if (now - lastPreviewAt >= SEEK_PREVIEW_INTERVAL_MS) {
            lastPreviewAt = now
            effects.onSeekPreview(seekTargetMs)
        }
    }

    private fun currentPlayer(): Player? = runCatching(playerProvider).getOrNull()

    private fun pointerCenterX(event: MotionEvent): Float =
        if (event.pointerCount >= 2) (event.getX(0) + event.getX(1)) * 0.5f else event.x

    private fun pointerCenterY(event: MotionEvent): Float =
        if (event.pointerCount >= 2) (event.getY(0) + event.getY(1)) * 0.5f else event.y

    private fun clampAndApplyZoom() {
        val surface = videoSurfaceView ?: return
        if (width <= 0 || height <= 0 || surface.width <= 0 || surface.height <= 0) return
        val bounds = VideoGesturePolicy.panBounds(surface.width.toFloat(), surface.height.toFloat(), zoomScale)
        val translation = VideoGesturePolicy.clampTranslation(zoomTranslationX, zoomTranslationY, bounds)
        zoomTranslationX = translation.first
        zoomTranslationY = translation.second
        surface.scaleX = zoomScale
        surface.scaleY = zoomScale
        surface.translationX = zoomTranslationX
        surface.translationY = zoomTranslationY
    }

    private fun resetZoom() {
        pinchActive = false
        zoomScale = 1f
        zoomTranslationX = 0f
        zoomTranslationY = 0f
        videoSurfaceView?.apply {
            scaleX = 1f
            scaleY = 1f
            translationX = 0f
            translationY = 0f
        }
    }

    private fun restoreTemporarySpeed() {
        val original = temporarySpeed.finish() ?: return
        temporarySpeedPlayer?.let { originalPlayer ->
            runCatching { originalPlayer.setPlaybackSpeed(original) }
        }
        temporarySpeedPlayer = null
        effects.onRestoreSpeed(original)
    }

    private fun resetGesture() {
        gestureMode = VideoGesturePolicy.Mode.IDLE
        ignoreUntilUp = false
        startAllowed = false
        lastPreviewAt = 0L
    }

    private fun cancelGesture() {
        cancelScaleDetector()
        pinchActive = false
        lastPanX = null
        lastPanY = null
        cancelDetector()
        restoreTemporarySpeed()
        resetGesture()
        ignoreUntilUp = true
    }

    private fun cancelScaleDetector() {
        runCatching {
            val now = SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            scaleDetector.onTouchEvent(cancel)
            cancel.recycle()
        }
    }

    private fun cancelDetector(event: MotionEvent? = null) {
        val cancel = if (event != null) MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
        else {
            val now = SystemClock.uptimeMillis()
            MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        }
        detector.onTouchEvent(cancel)
        cancel.recycle()
    }

    private fun isSystemGestureEdge(x: Float, y: Float): Boolean {
        val insets = ViewCompat.getRootWindowInsets(this)
            ?.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.mandatorySystemGestures())
        val fallback = (24f * resources.displayMetrics.density).roundToInt()
        val left = max(insets?.left ?: 0, fallback)
        val right = max(insets?.right ?: 0, fallback)
        val top = insets?.top ?: 0
        val bottom = insets?.bottom ?: 0
        return x < left || x > width - right || y < top || y > height - bottom
    }

    private fun touchesControllerControl(x: Float, y: Float): Boolean {
        if (!isControllerFullyVisible) return false
        val pointX = x.toInt()
        val pointY = y.toInt()
        val rect = Rect()
        fun containsInteractive(view: View): Boolean {
            if (view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return false
            if (view !== this && (view.isClickable || view.isFocusable)) {
                rect.set(0, 0, view.width, view.height)
                runCatching { offsetDescendantRectToMyCoords(view, rect) }
                val isFullScreenContainer = rect.width() >= width * .9f && rect.height() >= height * .9f
                if (!isFullScreenContainer && rect.contains(pointX, pointY)) return true
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) if (containsInteractive(view.getChildAt(index))) return true
            }
            return false
        }
        return containsInteractive(this)
    }

    private inner class GestureListener : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            val options = runCatching(settingsProvider).getOrDefault(PlayerGestureSettings())
            if (!options.inPictureInPicture && tapEligible) effects.onTap()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val options = runCatching(settingsProvider).getOrDefault(PlayerGestureSettings())
            if (!options.doubleTapEnabled || options.locked || options.inPictureInPicture || !startAllowed || ignoreUntilUp) return true
            val side = VideoGesturePolicy.side(e.x, width)
            if (side == VideoGesturePolicy.Side.CENTER) return true
            val p = currentPlayer() ?: return true
            val target = VideoGesturePolicy.doubleTapSeekTarget(
                currentPositionMs = p.currentPosition,
                durationMs = p.duration,
                seekSeconds = options.seekSeconds,
                side = side,
            ) ?: return true
            effects.onSeekCommit(target)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            val options = runCatching(settingsProvider).getOrDefault(PlayerGestureSettings())
            if (!options.longPressEnabled || options.locked || options.inPictureInPicture || !startAllowed || ignoreUntilUp) return
            if (gestureMode != VideoGesturePolicy.Mode.IDLE) return
            val p = currentPlayer() ?: return
            val next = VideoGesturePolicy.normalizeSpeed(options.longPressSpeed)
            val original = temporarySpeed.begin(p.playbackParameters.speed, next) ?: return
            temporarySpeedPlayer = p
            if (next != original) effects.onApplySpeed(next)
            effects.onFeedback(String.format(Locale.US, "%.2fx", next))
        }
    }

    private companion object {
        const val SEEK_PREVIEW_INTERVAL_MS = 80L
        const val MAX_ZOOM = 3f
        const val MIN_ACTIVE_ZOOM = 1.01f
    }
}

/** Preferences are stored beside the other local-player options and do not change network state. */
internal class VideoGesturePreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("local_video_player", Context.MODE_PRIVATE)

    fun read(): PlayerGestureSettings = PlayerGestureSettings(
        volumeEnabled = prefs.getBoolean("gesture_volume", false),
        brightnessEnabled = prefs.getBoolean("gesture_brightness", false),
        horizontalSeekEnabled = prefs.getBoolean("gesture_horizontal_seek", false),
        doubleTapEnabled = prefs.getBoolean("gesture_double_tap", true),
        longPressEnabled = prefs.getBoolean("gesture_long_press", false),
        seekSeconds = nearestVideoPlayerChoice(prefs.getInt("gesture_seek_seconds", prefs.getInt("seek_seconds", 10)), allowedSeek),
        longPressSpeed = VideoGesturePolicy.normalizeSpeed(prefs.getFloat("gesture_long_press_speed", 2f)),
        pinchZoomEnabled = prefs.getBoolean("gesture_pinch_zoom", false),
    )

    fun write(value: PlayerGestureSettings) {
        prefs.edit()
            .putBoolean("gesture_volume", value.volumeEnabled)
            .putBoolean("gesture_brightness", value.brightnessEnabled)
            .putBoolean("gesture_horizontal_seek", value.horizontalSeekEnabled)
            .putBoolean("gesture_double_tap", value.doubleTapEnabled)
            .putBoolean("gesture_long_press", value.longPressEnabled)
            .putInt("gesture_seek_seconds", nearestVideoPlayerChoice(value.seekSeconds, allowedSeek))
            .putFloat("gesture_long_press_speed", VideoGesturePolicy.normalizeSpeed(value.longPressSpeed))
            .putBoolean("gesture_pinch_zoom", value.pinchZoomEnabled)
            .apply()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoGestureOptions(settings: PlayerGestureSettings, onChange: (PlayerGestureSettings) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Gestos do player", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        GestureSwitch("Ajustar brilho ao deslizar à esquerda", settings.brightnessEnabled) {
            onChange(settings.copy(brightnessEnabled = it))
        }
        GestureSwitch("Ajustar volume ao deslizar à direita", settings.volumeEnabled) {
            onChange(settings.copy(volumeEnabled = it))
        }
        GestureSwitch("Buscar ao deslizar horizontalmente", settings.horizontalSeekEnabled) {
            onChange(settings.copy(horizontalSeekEnabled = it))
        }
        GestureSwitch("Avançar/voltar com toque duplo", settings.doubleTapEnabled) {
            onChange(settings.copy(doubleTapEnabled = it))
        }
        GestureSwitch("Acelerar enquanto mantém pressionado", settings.longPressEnabled) {
            onChange(settings.copy(longPressEnabled = it))
        }
        GestureSwitch("Zoom e movimentação com dois dedos", settings.pinchZoomEnabled) {
            onChange(settings.copy(pinchZoomEnabled = it))
        }
        Text("Intervalo do toque duplo", style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            VIDEO_GESTURE_SEEK_SECONDS.forEach { seconds ->
                TextButton(onClick = { onChange(settings.copy(seekSeconds = seconds)) }) {
                    Text(if (settings.seekSeconds == seconds) "$seconds s ✓" else "$seconds s")
                }
            }
        }
        Text("Velocidade ao manter pressionado", style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            VIDEO_GESTURE_SPEEDS.forEach { speed ->
                val label = String.format(Locale.US, "%.2gx", speed).replace(".00", "")
                TextButton(onClick = { onChange(settings.copy(longPressSpeed = speed)) }) {
                    Text(if (settings.longPressSpeed == speed) "$label ✓" else label)
                }
            }
        }
    }
}

@Composable
private fun GestureSwitch(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private val VIDEO_GESTURE_SEEK_SECONDS = allowedSeek
private val VIDEO_GESTURE_SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

internal object VideoGesturePolicy {
    fun shouldCaptureTouchStream(
        inPictureInPicture: Boolean,
        touchesControl: Boolean,
        systemGestureEdge: Boolean,
    ): Boolean = !inPictureInPicture && !touchesControl && !systemGestureEdge

    enum class Direction { NONE, HORIZONTAL, VERTICAL }
    enum class Side { LEFT, CENTER, RIGHT }
    enum class Mode { IDLE, VERTICAL, HORIZONTAL_SEEK, HORIZONTAL_IGNORED, PINCH, PAN, CANCELLED }

    fun canBeginPinch(
        pinchZoomEnabled: Boolean,
        locked: Boolean,
        inPictureInPicture: Boolean,
        startAllowed: Boolean,
        ignoreUntilUp: Boolean,
    ): Boolean = pinchZoomEnabled && !locked && !inPictureInPicture && startAllowed && !ignoreUntilUp

    fun direction(dx: Float, dy: Float, touchSlop: Float, dominance: Float = 1.15f): Direction {
        val x = abs(dx)
        val y = abs(dy)
        if (!dx.isFinite() || !dy.isFinite() || max(x, y) < touchSlop) return Direction.NONE
        return when {
            x > y * dominance -> Direction.HORIZONTAL
            y > x * dominance -> Direction.VERTICAL
            else -> Direction.NONE
        }
    }

    fun isMeaningfulMovement(dx: Float, dy: Float, touchSlop: Float): Boolean =
        dx.isFinite() && dy.isFinite() && max(abs(dx), abs(dy)) >= touchSlop

    fun side(x: Float, width: Int): Side {
        if (width <= 0 || !x.isFinite()) return Side.CENTER
        val fraction = (x / width.toFloat()).coerceIn(0f, 1f)
        return when {
            fraction < 0.40f -> Side.LEFT
            fraction > 0.60f -> Side.RIGHT
            else -> Side.CENTER
        }
    }

    fun verticalDeltaFraction(deltaY: Float, viewportHeight: Int): Float =
        if (viewportHeight <= 0 || !deltaY.isFinite()) 0f
        else (-(deltaY / viewportHeight.toFloat()) * 0.6f).coerceIn(-0.12f, 0.12f)

    data class PanBounds(val maxX: Float, val maxY: Float)

    fun clampZoom(scale: Float, minZoom: Float, maxZoom: Float): Float =
        if (!scale.isFinite() || !minZoom.isFinite() || !maxZoom.isFinite() || minZoom > maxZoom) minZoom
        else scale.coerceIn(minZoom, maxZoom)

    fun panBounds(surfaceWidth: Float, surfaceHeight: Float, scale: Float): PanBounds {
        if (!surfaceWidth.isFinite() || !surfaceHeight.isFinite() || !scale.isFinite()) return PanBounds(0f, 0f)
        val safeScale = scale.coerceAtLeast(1f)
        return PanBounds(max(0f, (surfaceWidth * (safeScale - 1f)) * 0.5f),
            max(0f, (surfaceHeight * (safeScale - 1f)) * 0.5f))
    }

    fun clampTranslation(x: Float, y: Float, bounds: PanBounds): Pair<Float, Float> =
        Pair(x.takeIf { it.isFinite() }?.coerceIn(-bounds.maxX, bounds.maxX) ?: 0f,
            y.takeIf { it.isFinite() }?.coerceIn(-bounds.maxY, bounds.maxY) ?: 0f)

    fun horizontalSeekTarget(
        startPositionMs: Long,
        deltaX: Float,
        viewportWidth: Float,
        durationMs: Long,
        seekMsPerWidth: Long = 120_000L,
    ): Long {
        if (durationMs <= 0L) return startPositionMs.coerceAtLeast(0L)
        val start = startPositionMs.coerceIn(0L, durationMs)
        if (!deltaX.isFinite() || !viewportWidth.isFinite() || viewportWidth <= 0f || seekMsPerWidth <= 0L) return start
        val delta = deltaX.toDouble() / viewportWidth.toDouble() * seekMsPerWidth.toDouble()
        return (start.toDouble() + delta).coerceIn(0.0, durationMs.toDouble()).roundToIntSafeLong()
    }

    fun doubleTapSeekTarget(currentPositionMs: Long, durationMs: Long, seekSeconds: Int, side: Side): Long? {
        if (durationMs <= 0L || side == Side.CENTER) return null
        val amount = seekSeconds.coerceIn(1, 60) * 1_000L
        val current = currentPositionMs.coerceIn(0L, durationMs)
        return when (side) {
            Side.LEFT -> (current - amount).coerceAtLeast(0L)
            Side.RIGHT -> if (current > Long.MAX_VALUE - amount) durationMs else (current + amount).coerceAtMost(durationMs)
            Side.CENTER -> null
        }
    }

    fun normalizeSpeed(value: Float): Float = VIDEO_GESTURE_SPEEDS.firstOrNull { it == value } ?: 1f

    private fun Double.roundToIntSafeLong(): Long = when {
        this.isNaN() -> 0L
        this >= Long.MAX_VALUE.toDouble() -> Long.MAX_VALUE
        this <= Long.MIN_VALUE.toDouble() -> Long.MIN_VALUE
        else -> this.roundToLong()
    }
}

/** Keeps the pre-gesture rate until the temporary hold is finished, including cancellation paths. */
internal fun isPlayerBindingChanged(previous: Any?, next: Any?): Boolean = previous !== next

internal class TemporaryPlaybackSpeed {
    private var originalSpeed: Float? = null

    fun begin(currentSpeed: Float, requestedSpeed: Float): Float? {
        val target = VideoGesturePolicy.normalizeSpeed(requestedSpeed)
        if (target == 1f && requestedSpeed != 1f) return null
        if (originalSpeed == null) {
            originalSpeed = currentSpeed.takeIf { it.isFinite() && it > 0f } ?: 1f
        }
        return originalSpeed
    }

    fun finish(): Float? = originalSpeed.also { originalSpeed = null }
}
