package com.reivex.browser.medialibrary.video

import android.content.Context
import android.net.Uri
import androidx.media3.ui.AspectRatioFrameLayout
import java.security.MessageDigest

internal enum class VideoCaptionMode(val label: String) {
    AUTO("Automáticas"), ON("Ativadas"), OFF("Desativadas"),
}

internal data class VideoPlaybackOptions(
    val speed: Float = 1f,
    val resume: Boolean = true,
    val autoplay: Boolean = true,
    val maxResolution: Int = 0,
    val maxFps: Int = 0,
    val maxAudioChannels: Int = 0,
    val resizeMode: Int = AspectRatioFrameLayout.RESIZE_MODE_FIT,
    val seekSeconds: Int = 10,
    val controlsSeconds: Int = 5,
    val keepScreenOn: Boolean = true,
    val autoPip: Boolean = false,
    val mediaNotification: Boolean = false,
    val rotationMode: String = "auto",
    val immersiveMode: String = "always",
    val lockOnOpen: Boolean = false,
    val pipEnabled: Boolean = true,
    val preferredAudio: String = "",
    val preferredText: String = "",
    val captions: VideoCaptionMode = VideoCaptionMode.AUTO,
    val captionScale: Float = 1f,
    val captionPaddingPercent: Int = 8,
    val embeddedStyle: Boolean = true,
)

internal sealed interface VideoProgressUpdate {
    data object Keep : VideoProgressUpdate
    data object Clear : VideoProgressUpdate
    data class Save(val positionMs: Long) : VideoProgressUpdate
}

/** Clear resume state only for a known, actually completed video. */
internal fun videoProgressUpdate(
    durationMs: Long,
    positionMs: Long,
    playbackEnded: Boolean,
): VideoProgressUpdate {
    if (positionMs <= 0L) return VideoProgressUpdate.Keep
    if (durationMs > 0L && playbackEnded &&
        positionMs >= (durationMs - 5_000L).coerceAtLeast(0L)
    ) return VideoProgressUpdate.Clear
    return VideoProgressUpdate.Save(positionMs)
}

internal fun videoProgressTargetUri(activeUri: Uri?, fallbackUri: Uri): Uri =
    activeUri?.takeIf(LocalVideoCatalog::isLocalReadableUri) ?: fallbackUri

internal enum class ProgressiveReadRecovery { WAIT, RETRY, STOP }

internal fun progressiveReadRecovery(
    itemExists: Boolean,
    state: String,
    bytes: Long,
    baselineBytes: Long,
    readyStates: Set<String>,
    terminalStates: Set<String>,
): ProgressiveReadRecovery = when {
    !itemExists || state in terminalStates -> ProgressiveReadRecovery.STOP
    state in readyStates || bytes > baselineBytes -> ProgressiveReadRecovery.RETRY
    else -> ProgressiveReadRecovery.WAIT
}

internal val allowedSpeeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
internal val allowedResolutions = listOf(0, 480, 720, 1080, 1440, 2160)
internal val allowedFps = listOf(0, 24, 30, 60)
internal val allowedChannels = listOf(0, 2, 6, 8)
internal val allowedSeek = listOf(5, 10, 15, 30)
internal val allowedControllerTimers = listOf(0, 5, 10, 15, 30)
internal val allowedScale = listOf(0.75f, 1f, 1.25f, 1.5f)
internal val allowedPadding = listOf(4, 8, 12, 16)
internal val allowedResize = listOf(
    AspectRatioFrameLayout.RESIZE_MODE_FIT to "Ajustar",
    AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Preencher",
)
internal val allowedRotations = listOf("auto" to "Automática", "portrait" to "Retrato",
    "landscape" to "Paisagem")
internal val allowedImmersive = listOf("always" to "Sempre", "landscape" to "Só em paisagem", "never" to "Nunca")
internal val languageOptions = listOf(
    "" to "Do arquivo/sistema", "pt-BR" to "Português (Brasil)", "pt" to "Português",
    "en" to "Inglês", "ja" to "Japonês", "es" to "Espanhol", "ko" to "Coreano",
    "zh" to "Chinês", "fr" to "Francês", "de" to "Alemão", "it" to "Italiano", "ru" to "Russo",
)

internal class VideoPlayerPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("local_video_player", Context.MODE_PRIVATE)

    fun read(): VideoPlaybackOptions {
        val defaults = VideoPlaybackOptions()
        fun <T> pick(value: T, choices: List<T>, default: T) = value.takeIf { it in choices } ?: default
        fun language(key: String): String =
            pick(prefs.getString(key, "").orEmpty(), languageOptions.map { it.first }, "")
        return VideoPlaybackOptions(
            speed = pick(prefs.getFloat("speed", defaults.speed), allowedSpeeds, defaults.speed),
            resume = prefs.getBoolean("resume", defaults.resume),
            autoplay = prefs.getBoolean("autoplay_next", defaults.autoplay),
            maxResolution = pick(prefs.getInt("max_resolution", defaults.maxResolution), allowedResolutions, defaults.maxResolution),
            maxFps = pick(prefs.getInt("max_fps", defaults.maxFps), allowedFps, defaults.maxFps),
            maxAudioChannels = pick(prefs.getInt("max_audio_channels", defaults.maxAudioChannels), allowedChannels, defaults.maxAudioChannels),
            resizeMode = when (prefs.getInt("resize_mode", defaults.resizeMode)) { AspectRatioFrameLayout.RESIZE_MODE_FILL, AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM; else -> defaults.resizeMode },
            seekSeconds = nearestVideoPlayerChoice(prefs.getInt("seek_seconds", defaults.seekSeconds), allowedSeek),
            controlsSeconds = nearestVideoPlayerChoice(prefs.getInt("controls_seconds", defaults.controlsSeconds), allowedControllerTimers),
            keepScreenOn = prefs.getBoolean("keep_screen_on", defaults.keepScreenOn),
            autoPip = prefs.getBoolean("auto_pip", defaults.autoPip),
            mediaNotification = prefs.getBoolean("video_media_notification", defaults.mediaNotification),
            rotationMode = pick(prefs.getString("rotation", defaults.rotationMode).orEmpty().let { if (it == "reverse_landscape") "landscape" else it }, allowedRotations.map { it.first }, defaults.rotationMode),
            immersiveMode = pick(prefs.getString("immersive_mode", defaults.immersiveMode).orEmpty(), allowedImmersive.map { it.first }, defaults.immersiveMode),
            lockOnOpen = prefs.getBoolean("lock_on_open", defaults.lockOnOpen),
            pipEnabled = prefs.getBoolean("pip_enabled", defaults.pipEnabled),
            preferredAudio = language("preferred_audio"),
            preferredText = language("preferred_text"),
            captions = VideoCaptionMode.entries.firstOrNull { it.name == prefs.getString("captions", defaults.captions.name) } ?: defaults.captions,
            captionScale = prefs.getFloat("caption_scale", defaults.captionScale).let { value -> if (value.isFinite()) allowedScale.minBy { kotlin.math.abs(it - value) } else defaults.captionScale },
            captionPaddingPercent = nearestVideoPlayerChoice(prefs.getInt("caption_padding", defaults.captionPaddingPercent), allowedPadding),
            embeddedStyle = prefs.getBoolean("caption_embedded_style", defaults.embeddedStyle),
        )
    }

    fun write(options: VideoPlaybackOptions) {
        prefs.edit()
            .putFloat("speed", options.speed)
            .putBoolean("resume", options.resume)
            .putBoolean("autoplay_next", options.autoplay)
            .putInt("max_resolution", options.maxResolution)
            .putInt("max_fps", options.maxFps)
            .putInt("max_audio_channels", options.maxAudioChannels)
            .putInt("resize_mode", options.resizeMode)
            .putInt("seek_seconds", options.seekSeconds)
            .putInt("controls_seconds", options.controlsSeconds)
            .putBoolean("keep_screen_on", options.keepScreenOn)
            .putBoolean("auto_pip", options.autoPip)
            .putBoolean("video_media_notification", options.mediaNotification)
            .putString("rotation", options.rotationMode)
            .putString("immersive_mode", options.immersiveMode)
            .putBoolean("lock_on_open", options.lockOnOpen)
            .putBoolean("pip_enabled", options.pipEnabled)
            .putString("preferred_audio", options.preferredAudio)
            .putString("preferred_text", options.preferredText)
            .putString("captions", options.captions.name)
            .putFloat("caption_scale", options.captionScale)
            .putInt("caption_padding", options.captionPaddingPercent)
            .putBoolean("caption_embedded_style", options.embeddedStyle)
            .apply()
    }

    private val resumes: Boolean get() = prefs.getBoolean("resume", true)

    fun position(uri: Uri): Long = if (resumes) prefs.getLong(positionKey(uri), 0L).coerceAtLeast(0L) else 0L
    fun savePosition(uri: Uri, position: Long) {
        if (resumes) prefs.edit().putLong(positionKey(uri), position.coerceAtLeast(0L)).apply()
    }
    fun clearPosition(uri: Uri) { prefs.edit().remove(positionKey(uri)).apply() }

    /** Keep the resume state even when the user has temporarily disabled automatic resume. */
    fun migratePosition(oldUri: Uri, newUri: Uri) {
        val old = positionKey(oldUri)
        val target = positionKey(newUri)
        if (old == target || !prefs.contains(old) || prefs.contains(target)) return
        prefs.edit().putLong(target, prefs.getLong(old, 0L)).remove(old).apply()
    }

    private fun positionKey(uri: Uri): String = "position." + MessageDigest.getInstance("SHA-256")
        .digest(uri.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

internal fun nearestVideoPlayerChoice(value: Int, allowed: List<Int>): Int = allowed.minBy { kotlin.math.abs(it.toLong() - value) }
