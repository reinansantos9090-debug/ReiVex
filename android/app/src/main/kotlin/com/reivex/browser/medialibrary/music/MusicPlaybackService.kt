package com.reivex.browser.medialibrary.music

import android.app.PendingIntent
import android.content.Intent
import android.media.audiofx.Equalizer
import android.os.Bundle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.reivex.browser.medialibrary.localMediaDataSources
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class MusicEqualizerState(val presets: List<String> = emptyList(), val active: Int? = null)

@UnstableApi
class MusicPlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var equalizer: Equalizer? = null
    private var equalizerAudioSession = C.AUDIO_SESSION_ID_UNSET

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this).setMediaSourceFactory(DefaultMediaSourceFactory(localMediaDataSources(this))).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            setHandleAudioBecomingNoisy(true)
            addListener(object : Player.Listener {
                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    bindEqualizer(audioSessionId)
                }
            })
        }
        val sessionBuilder = MediaSession.Builder(this, player).setCallback(object : MediaSession.Callback {
            override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                if (controller.packageName == packageName) return super.onConnect(session, controller)
                val controls = Player.Commands.Builder().addAllCommands()
                    .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS).remove(Player.COMMAND_SET_MEDIA_ITEM).build()
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailablePlayerCommands(controls).build()
            }
        })
        packageManager.getLaunchIntentForPackage(packageName)?.let { target ->
            sessionBuilder.setSessionActivity(PendingIntent.getActivity(
                this, 0, target.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ))
        }
        session = sessionBuilder.build()
        onPresetRequested = { requested ->
            val effect = equalizer
            if (effect != null) runCatching {
                if (requested == null) effect.enabled = false
                else if (requested in equalizerState.value.presets.indices) {
                    effect.usePreset(requested.toShort())
                    effect.enabled = true
                }
                equalizerState.value = equalizerState.value.copy(
                    active = effect.currentPreset.toInt().takeIf { effect.enabled && it in equalizerState.value.presets.indices },
                )
            }
        }
        bindEqualizer(player.audioSessionId)
    }

    private fun bindEqualizer(id: Int) {
        if (id == equalizerAudioSession) return
        equalizerAudioSession = id
        equalizer?.release()
        equalizer = null
        equalizerState.value = MusicEqualizerState()
        if (id == C.AUDIO_SESSION_ID_UNSET || id <= 0) return
        val effect = runCatching { Equalizer(0, id) }.getOrNull() ?: return
        val names = runCatching {
            List(effect.numberOfPresets.toInt().coerceIn(0, 64)) { effect.getPresetName(it.toShort()) }
        }.getOrNull()
        if (names.isNullOrEmpty()) {
            effect.release()
            return
        }
        equalizer = effect
        equalizerState.value = MusicEqualizerState(names)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        onPresetRequested = null
        equalizer?.release()
        equalizer = null
        equalizerState.value = MusicEqualizerState()
        session?.let { current -> current.player.release(); current.release() }
        session = null
        super.onDestroy()
    }

    companion object {
        private val equalizerState = MutableStateFlow(MusicEqualizerState())
        internal val equalizerStates = equalizerState.asStateFlow()
        private var onPresetRequested: ((Int?) -> Unit)? = null

        // Service and Compose UI share the main looper; no externally callable binder command.
        internal fun setPreset(index: Int?) { onPresetRequested?.invoke(index) }
    }
}
