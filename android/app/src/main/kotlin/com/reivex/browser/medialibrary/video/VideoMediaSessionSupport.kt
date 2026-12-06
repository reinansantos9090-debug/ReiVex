package com.reivex.browser.medialibrary.video

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import androidx.media3.session.SessionResult
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

private const val VIDEO_CHANNEL = "reivex.local.video.playback"
private val notificationSequence = AtomicInteger(7000)

/** System media keys and optional controls while this local viewer owns a live player. */
@UnstableApi
@Composable
internal fun BindLocalVideoSession(player: Player, showNotification: Boolean = false) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val pip = LocalVideoPip.current
    val visibleNotification by rememberUpdatedState(showNotification)
    val pipMode by rememberUpdatedState(pip?.inPip == true)

    DisposableEffect(player, context, lifecycle, showNotification) {
        val nonce = UUID.randomUUID().toString()
        val action = context.packageName + ".VIDEO_NOTIFICATION." + nonce
        val notificationId = notificationSequence.getAndIncrement()
        val manager = context.getSystemService(NotificationManager::class.java)
        val openApp = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, notificationId, it.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        fun visible() = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || pipMode
        val session = runCatching {
            MediaSession.Builder(context, player).setId("reivex-video-$nonce").setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                    val commands = Player.Commands.Builder().addAllCommands().remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                        .remove(Player.COMMAND_SET_MEDIA_ITEM).build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session).setAvailablePlayerCommands(commands).build()
                }

                override fun onPlayerCommandRequest(session: MediaSession, controller: MediaSession.ControllerInfo,
                    playerCommand: Int): Int = if (playerCommand == Player.COMMAND_PLAY_PAUSE && !visible())
                    SessionResult.RESULT_ERROR_INVALID_STATE else SessionResult.RESULT_SUCCESS
            }).apply { openApp?.let(::setSessionActivity) }.build()
        }.getOrNull()

        fun pending(command: String, index: Int): PendingIntent = PendingIntent.getBroadcast(context,
            (notificationId * 10) + index, Intent(action).setPackage(context.packageName).putExtra("command", command),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        var listening = false
        fun update() {
            if (!visibleNotification || !listening || !visible() || session == null ||
                player.currentMediaItem == null || player.playbackState == Player.STATE_IDLE) {
                manager?.cancel(notificationId)
                return
            }
            if (Build.VERSION.SDK_INT >= 26) manager?.createNotificationChannel(
                NotificationChannel(VIDEO_CHANNEL, "Reprodução de vídeo", NotificationManager.IMPORTANCE_LOW))
            val playing = player.isPlaying
            val builder = NotificationCompat.Builder(context, VIDEO_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("Reprodução de vídeo")
                .setContentText(player.mediaMetadata.title?.toString()?.take(100).orEmpty().ifBlank { "Arquivo local" })
                .setCategory(NotificationCompat.CATEGORY_TRANSPORT).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setOnlyAlertOnce(true).setOngoing(playing).setContentIntent(openApp)
            val compact = ArrayList<Int>(3)
            if (player.hasPreviousMediaItem()) {
                builder.addAction(android.R.drawable.ic_media_previous, "Anterior", pending("previous", 1))
                compact.add(0)
            }
            builder.addAction(if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (playing) "Pausar" else "Reproduzir", pending("toggle", 2))
            compact.add(compact.size)
            if (player.hasNextMediaItem()) {
                builder.addAction(android.R.drawable.ic_media_next, "Próximo", pending("next", 3))
                compact.add(compact.size)
            }
            builder.setStyle(MediaStyleNotificationHelper.MediaStyle(session).setShowActionsInCompactView(*compact.toIntArray()))
            runCatching { manager?.notify(notificationId, builder.build()) }
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != action || !visible()) return
                when (intent.getStringExtra("command")) {
                    "toggle" -> if (player.isPlaying) player.pause() else player.play()
                    "previous" -> if (player.hasPreviousMediaItem()) player.seekToPreviousMediaItem()
                    "next" -> if (player.hasNextMediaItem()) player.seekToNextMediaItem()
                }
            }
        }
        if (showNotification) listening = runCatching {
            ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess
        val playerListener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_MEDIA_METADATA_CHANGED)) update()
            }
        }
        val observer = LifecycleEventObserver { _, _ -> update() }
        player.addListener(playerListener)
        lifecycle.addObserver(observer)
        update()
        onDispose {
            lifecycle.removeObserver(observer)
            player.removeListener(playerListener)
            if (listening) runCatching { context.unregisterReceiver(receiver) }
            manager?.cancel(notificationId)
            session?.release()
        }
    }
}
