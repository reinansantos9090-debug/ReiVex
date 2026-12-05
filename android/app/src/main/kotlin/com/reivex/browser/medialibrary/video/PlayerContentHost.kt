package com.reivex.browser.medialibrary.video

import android.net.Uri
import android.os.SystemClock
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.reivex.browser.medialibrary.localMediaExtractorsFactory
import com.reivex.browser.medialibrary.video.player.LocalPlayerExtractors
import com.reivex.browser.medialibrary.video.player.LocalPlayerExtractorsFactory
import com.reivex.browser.medialibrary.video.player.PlayerContentRequest
import kotlinx.coroutines.delay

/**
 * Full-screen local player entry point for a host that already owns an authorized content list.
 * The boundary is plain content metadata; Media3 and app catalog models stay inside ReiVex.
 * Re-publishing the same inventory, or appending to it, keeps the active decoder and position.
 */
@UnstableApi
@Composable
fun ReiVexPlayerContent(
    request: PlayerContentRequest,
    modifier: Modifier = Modifier,
    onExit: () -> Unit,
    onError: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val normalized = remember(request) { request.normalized() }
    if (normalized == null) {
        androidx.compose.material3.Text("Não foi possível abrir este arquivo local.", modifier)
        return
    }
    val playlist = remember(normalized.items) { normalized.items.map { it.toLocalVideo() } }
    var selectedUri by rememberSaveable(normalized.selectedContentUri) {
        mutableStateOf(normalized.selectedContentUri)
    }
    LaunchedEffect(normalized.items) {
        if (playlist.none { it.uri.toString() == selectedUri }) {
            selectedUri = normalized.selectedContentUri
        }
    }
    val effectiveRequest = remember(normalized, selectedUri) {
        normalized.copy(selectedContentUri = selectedUri).normalized()
    } ?: return

    val playerPrefs = remember(context) { VideoPlayerPreferences(context) }
    var options by remember(playerPrefs) { mutableStateOf(playerPrefs.read()) }
    val gesturePrefs = remember(context) { VideoGesturePreferences(context) }
    var gestures by remember(gesturePrefs) { mutableStateOf(gesturePrefs.read()) }
    var locked by rememberSaveable { mutableStateOf(options.lockOnOpen) }
    var activePlayer by remember { mutableStateOf<Player?>(null) }
    var activeSurface by remember { mutableStateOf<View?>(null) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var errorMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var sleepDeadline by rememberSaveable { mutableLongStateOf(0L) }
    var historyVersion by remember { mutableIntStateOf(0) }
    val history = remember(context) { VideoPlaybackHistory(context) }
    val historyItems = remember(history, playlist, historyVersion) { history.recent(playlist, limit = 80) }
    val pip = LocalVideoPip.current
    val inPip = pip?.inPip == true
    LaunchedEffect(inPip) { if (inPip) settingsOpen = false }
    LaunchedEffect(activePlayer, sleepDeadline) {
        val current = activePlayer ?: return@LaunchedEffect
        if (sleepDeadline > 0L) {
            delay(remainingVideoSleepMs(sleepDeadline))
            current.pause()
            sleepDeadline = 0L
        }
    }

    BackHandler(!settingsOpen, onBack = onExit)
    CompositionLocalProvider(LocalPlayerExtractors provides LocalPlayerExtractorsFactory(::localMediaExtractorsFactory)) {
        Box(modifier.fillMaxSize()) {
        LocalVideoPlayer(
            context = context,
            request = effectiveRequest,
            historyItems = historyItems,
            options = options,
            sleepDeadline = sleepDeadline,
            gestures = gestures.copy(locked = locked, inPictureInPicture = inPip),
            onLock = { locked = !locked },
            onOptionsChanged = { next -> options = next; playerPrefs.write(next) },
            onGesturesChanged = { next ->
                gestures = next.copy(locked = false, inPictureInPicture = false)
                gesturePrefs.write(next)
            },
            onSleepMinutes = { minutes ->
                sleepDeadline = if (minutes != null && minutes > 0) {
                    SystemClock.elapsedRealtime() + minutes * 60_000L
                } else 0L
            },
            onExitPlayer = onExit,
            playingUri = Uri.parse(effectiveRequest.selectedContentUri),
            playbackError = errorMessage,
            fullscreen = true,
            onPlayingItem = { item ->
                val uri = item?.localConfiguration?.uri?.toString()
                if (uri != null && playlist.any { it.uri.toString() == uri }) selectedUri = uri
            },
            onPlayer = { activePlayer = it },
            onVideoSurface = { activeSurface = it },
            onSettings = { settingsOpen = true },
            onHistorySelect = { uri ->
                if (playlist.any { it.uri == uri }) selectedUri = uri.toString()
            },
            onPipError = { errorMessage = "O miniplayer não pôde ser aberto. Verifique se está permitido pelo Android." },
            onViewed = { uri -> history.record(uri); historyVersion++ },
            onError = { message -> errorMessage = message; message?.let(onError) },
        )
    }

    }

    if (settingsOpen && !inPip && !locked) {
        val uri = activePlayer?.currentMediaItem?.localConfiguration?.uri
        VideoPlayerOptionsDialog(
            options = options,
            player = activePlayer,
            sleepDeadline = sleepDeadline,
            onSleepMinutes = { minutes ->
                sleepDeadline = if (minutes > 0) SystemClock.elapsedRealtime() + minutes * 60_000L else 0L
            },
            onChange = { next -> options = next; playerPrefs.write(next) },
            onDismiss = { settingsOpen = false },
            startWithTracks = true,
            onRestarted = { activeUri ->
                activeUri?.takeIf(LocalVideoCatalog::isLocalReadableUri)?.let(playerPrefs::clearPosition)
            },
            extraPlaybackOptions = {
                val current = activePlayer
                if (current != null) {
                    VideoEpisodeQueueAction(current, playlist, onSelect = { settingsOpen = false })
                    uri?.let { VideoMarkersAction(current, it, onChanged = {}) }
                    VideoPlaybackInfoAction(current)
                    VideoFrameSaveAction(activeSurface)
                    VideoGestureOptions(gestures) { next ->
                        gestures = next
                        gesturePrefs.write(next)
                    }
                }
            },
            extraDisplayOptions = {
                if (pip?.supported == true) {
                    OptionToggle("Abrir miniplayer automaticamente ao sair", options.autoPip) { enabled ->
                        options = options.copy(autoPip = enabled)
                        playerPrefs.write(options)
                    }
                }
            },
        )
    }
}
