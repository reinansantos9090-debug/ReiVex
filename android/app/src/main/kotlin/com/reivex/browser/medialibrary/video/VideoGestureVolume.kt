package com.reivex.browser.medialibrary.video

import android.media.AudioManager
import android.os.Build
import kotlin.math.roundToInt

/** Follow the system's media stream in video gestures, accumulating sub-step movement. */
internal class VideoGestureVolume(private val audio: AudioManager?) {
    private var lastVolume: Int? = null
    private var target = 0f

    fun change(delta: Float): Int? {
        val manager = audio ?: return null
        if (!delta.isFinite()) return null
        return runCatching {
            if (manager.isVolumeFixed) return null
            val stream = AudioManager.STREAM_MUSIC
            val min = if (Build.VERSION.SDK_INT >= 28) manager.getStreamMinVolume(stream) else 0
            val max = manager.getStreamMaxVolume(stream)
            if (max <= min) return null
            val current = manager.getStreamVolume(stream).coerceIn(min, max)
            if (lastVolume != current) target = current.toFloat()
            target = (target + delta * (max - min)).coerceIn(min.toFloat(), max.toFloat())
            val desired = target.roundToInt().coerceIn(min, max)
            if (desired != current) manager.setStreamVolume(stream, desired, 0)
            val applied = manager.getStreamVolume(stream).coerceIn(min, max)
            lastVolume = applied
            if (applied != desired) target = applied.toFloat()
            ((applied - min) * 100f / (max - min)).roundToInt()
        }.getOrNull()
    }
}
