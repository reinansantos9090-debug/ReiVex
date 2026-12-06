package com.reivex.browser.medialibrary.video

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.os.SystemClock
import android.util.Rational
import android.view.View
import androidx.activity.ComponentActivity
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import java.util.UUID

internal val LocalVideoPip = staticCompositionLocalOf<VideoPipHost?> { null }

@OptIn(UnstableApi::class)
@Composable
internal fun WithVideoPip(activity: ComponentActivity, content: @Composable () -> Unit) {
    val host = remember(activity) { VideoPipHost(activity) }
    DisposableEffect(host) {
        host.connect()
        onDispose { host.disconnect() }
    }
    CompositionLocalProvider(LocalVideoPip provides host, content = content)
}

/** One owner per activity; remote actions never target another tab or a released player. */
@UnstableApi
internal class VideoPipHost(private val activity: ComponentActivity) {
    val supported: Boolean = Build.VERSION.SDK_INT >= 26 &&
        activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    var inPip by mutableStateOf(Build.VERSION.SDK_INT >= 26 && activity.isInPictureInPictureMode)
        private set
    var fullscreen by mutableStateOf(false)
        private set

    fun setFullscreenMode(active: Boolean) { fullscreen = active }
    private var player: Player? = null
    private var view: View? = null
    private var autoEnter = false
    private var requestedUntil = 0L
    private var attached = false
    private var receiverRegistered = false
    private val action = activity.packageName + ".LOCAL_VIDEO_PIP." + UUID.randomUUID()
    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) { publish() }
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) { publish() }
        override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) { publish() }
    }
    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> publish() }
    private val modeListener = Consumer<PictureInPictureModeChangedInfo> { state ->
        inPip = state.isInPictureInPictureMode
        requestedUntil = 0L
    }
    private val leaveListener = Runnable {
        if (Build.VERSION.SDK_INT in 26..30 && autoEnter && player?.isPlaying == true) enter()
    }
    private val controls = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val current = player ?: return
            if (intent?.action != action || !inOrEnteringPip()) return
            when (intent.getIntExtra("action", -1)) {
                PLAY_TOGGLE -> if (current.isPlaying) current.pause() else current.play()
                NEXT -> if (current.hasNextMediaItem()) { current.seekToNextMediaItem(); current.play() }
                PREVIOUS -> if (current.hasPreviousMediaItem()) { current.seekToPreviousMediaItem(); current.play() }
            }
            publish()
        }
    }

    fun connect() {
        if (!supported || attached) return
        attached = true
        activity.addOnPictureInPictureModeChangedListener(modeListener)
        activity.addOnUserLeaveHintListener(leaveListener)
        receiverRegistered = runCatching {
            ContextCompat.registerReceiver(activity, controls, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess
    }

    fun disconnect() {
        if (!attached) return
        player?.let(::unbind)
        activity.removeOnPictureInPictureModeChangedListener(modeListener)
        activity.removeOnUserLeaveHintListener(leaveListener)
        if (receiverRegistered) runCatching { activity.unregisterReceiver(controls) }
        receiverRegistered = false
        attached = false
    }

    fun bind(player: Player, autoEnter: Boolean) {
        if (!supported) return
        if (this.player != player) {
            this.player?.removeListener(playerListener)
            this.player = player
            player.addListener(playerListener)
        }
        this.autoEnter = autoEnter
        publish()
    }

    fun unbind(player: Player) {
        if (this.player != player) return
        player.removeListener(playerListener)
        this.player = null
        requestedUntil = 0L
        autoEnter = false
        setSourceView(null)
        publish()
    }

    fun setSourceView(view: View?) {
        if (!supported || this.view === view) return
        this.view?.removeOnLayoutChangeListener(layoutListener)
        this.view = view
        view?.addOnLayoutChangeListener(layoutListener)
        publish()
    }

    fun inOrEnteringPip(): Boolean = supported && (inPip || activity.isInPictureInPictureMode ||
        requestedUntil > SystemClock.elapsedRealtime())

    fun enter(): Boolean {
        if (Build.VERSION.SDK_INT < 26 || !supported || player == null || view?.isShown != true) return false
        requestedUntil = SystemClock.elapsedRealtime() + 1500
        return runCatching { activity.enterPictureInPictureMode(params()) }.getOrDefault(false)
            .also { if (!it) requestedUntil = 0L }
    }

    private fun publish() {
        if (Build.VERSION.SDK_INT >= 26 && supported) runCatching { activity.setPictureInPictureParams(params()) }
    }

    @RequiresApi(26)
    private fun params(): PictureInPictureParams {
        val current = player
        val builder = PictureInPictureParams.Builder()
        val bounds = Rect()
        val hasView = view?.getGlobalVisibleRect(bounds) == true && !bounds.isEmpty
        if (hasView && !inPip) builder.setSourceRectHint(bounds)
        if (current != null) {
            val size = current.videoSize
            builder.setAspectRatio(Rational(videoPipAspectNumerator(size.width, size.height,
                size.pixelWidthHeightRatio), 1000))
            if (receiverRegistered) {
                val actions = buildList {
                    if (current.hasPreviousMediaItem()) add(remote(PREVIOUS, android.R.drawable.ic_media_previous, "Anterior"))
                    add(remote(PLAY_TOGGLE, if (current.isPlaying) android.R.drawable.ic_media_pause
                        else android.R.drawable.ic_media_play, if (current.isPlaying) "Pausar" else "Reproduzir"))
                    if (current.hasNextMediaItem()) add(remote(NEXT, android.R.drawable.ic_media_next, "Próximo"))
                }
                builder.setActions(actions.take(activity.maxNumPictureInPictureActions))
            }
        } else {
            builder.setActions(emptyList())
        }
        if (Build.VERSION.SDK_INT >= 31) builder.setAutoEnterEnabled(autoEnter && hasView && current?.isPlaying == true)
        return builder.build()
    }

    @RequiresApi(26)
    private fun remote(id: Int, icon: Int, label: String): RemoteAction {
        val target = Intent(action).setPackage(activity.packageName).putExtra("action", id)
        val pending = PendingIntent.getBroadcast(activity, id, target,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return RemoteAction(Icon.createWithResource(activity, icon), label, label, pending)
    }

    private companion object {
        const val PLAY_TOGGLE = 0
        const val NEXT = 1
        const val PREVIOUS = 2
    }
}


internal fun videoPipAspectNumerator(width: Int, height: Int, pixelRatio: Float): Int {
    val ratio = if (width > 0 && height > 0 && pixelRatio.isFinite() && pixelRatio > 0)
        width.toDouble() * pixelRatio / height else 16.0 / 9
    return (ratio.coerceIn(0.43, 2.32) * 1000).toInt()
}
