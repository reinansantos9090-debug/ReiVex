package com.reivex.browser.medialibrary.video

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import android.view.LayoutInflater
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.PlayerView
import com.reivex.browser.medialibrary.localMediaDataSources
import com.reivex.browser.R
import com.reivex.browser.medialibrary.video.player.LocalSubtitleResolver
import com.reivex.browser.medialibrary.video.player.LocalPlayerExtractors
import com.reivex.browser.medialibrary.video.player.PlayerContentRequest
import com.reivex.browser.medialibrary.video.player.PlayerSubtitleContent
import com.reivex.browser.medialibrary.video.player.ReiVexNativePlayerControls
import com.reivex.browser.medialibrary.video.player.ReiVexNativePlayerOptionsPanel
import com.reivex.browser.medialibrary.video.player.ReiVexNativePlayerUiState
import com.reivex.browser.medialibrary.video.player.VideoQueueUpdate
import com.reivex.browser.medialibrary.video.player.subtitleConfigurationUpdateIndices
import com.reivex.browser.medialibrary.video.player.videoQueueUpdate
import com.reivex.browser.medialibrary.video.player.PlayerTimeFormatter
import com.reivex.browser.medialibrary.video.player.playerTechnicalLine
import com.reivex.browser.medialibrary.video.player.selectedPlayerTrackLabel
import com.reivex.browser.medialibrary.video.player.showPlayerSpeedSelection
import com.reivex.browser.medialibrary.video.player.showPlayerSleepTimerSelection
import com.reivex.browser.medialibrary.video.player.showPlayerHistory
import com.reivex.browser.downloads.DownloadSnapshots
import com.reivex.browser.downloads.ProgressiveReadPausedException
import com.reivex.browser.downloads.ProgressiveReadUnavailableException
import com.reivex.browser.downloads.ProgressiveReadUnsupportedException
import com.reivex.browser.downloads.ProgressiveUnavailableReason
import com.reivex.browser.downloads.confirmedVideoBytes
import com.reivex.browser.downloads.localProgressiveUnavailableMessage
import com.reivex.browser.torrent.TorrentQueue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import com.reivex.browser.ui.components.VexEmptyState
import com.reivex.browser.ui.components.VexScreenHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

internal fun shouldCloseVideoOptionsPanelOnBack(panelVisible: Boolean, inPictureInPicture: Boolean): Boolean =
    panelVisible && !inPictureInPicture

/**
 * Local-only video library. The host should pass completed, authorized content URIs.
 * Supply [selected] to open a particular local item; otherwise this renders the library.
 */
@Composable
internal fun LocalVideoPlayer(
    context: Context,
    request: PlayerContentRequest,
    historyItems: List<LocalVideo>,
    options: VideoPlaybackOptions,
    sleepDeadline: Long,
    gestures: PlayerGestureSettings,
    onLock: () -> Unit,
    onOptionsChanged: (VideoPlaybackOptions) -> Unit,
    onGesturesChanged: (PlayerGestureSettings) -> Unit,
    onSleepMinutes: (Int?) -> Unit,
    onExitPlayer: () -> Unit,
    playingUri: Uri?,
    playbackError: String?,
    fullscreen: Boolean,
    onPlayingItem: (MediaItem?) -> Unit,
    onPlayer: (Player?) -> Unit,
    onVideoSurface: (View?) -> Unit,
    onSettings: () -> Unit,
    onHistorySelect: (Uri) -> Unit,
    onPipError: () -> Unit,
    onViewed: (Uri) -> Unit,
    onError: (String?) -> Unit,
) {
    val normalizedRequest = remember(request) { request.normalized() } ?: return
    val playlist = remember(normalizedRequest) { normalizedRequest.items.map { it.toLocalVideo() } }
    val current = playlist.firstOrNull { it.uri.toString() == normalizedRequest.selectedContentUri } ?: return
    var discoveredSubtitles by remember(normalizedRequest.items) {
        mutableStateOf<Map<Uri, List<PlayerSubtitleContent>>>(emptyMap())
    }
    LaunchedEffect(context, normalizedRequest.items) {
        discoveredSubtitles = withContext(Dispatchers.IO) {
            normalizedRequest.items.associate { item ->
                val uri = Uri.parse(item.contentUri).normalizeScheme()
                uri to runCatching {
                    LocalSubtitleResolver.resolve(context, uri).map { subtitle ->
                        PlayerSubtitleContent(
                            contentUri = subtitle.uri.toString(),
                            mimeType = subtitle.mimeType,
                            language = subtitle.language,
                            label = subtitle.displayName,
                            isDefault = subtitle.isDefault,
                            videoContentUri = uri.toString(),
                        )
                    }
                }.getOrDefault(emptyList())
            }
        }
    }
    val subtitleConfigurations = remember(normalizedRequest, discoveredSubtitles) {
        (normalizedRequest.subtitles + discoveredSubtitles.values.flatten())
            .groupBy { it.videoContentUri }
            .mapNotNull { (owner, tracks) ->
                owner?.let(Uri::parse)?.let { uri ->
                    uri to tracks.distinctBy { it.contentUri }.mapNotNull { it.toMedia3Configuration() }
                }
            }.toMap()
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val pip = LocalVideoPip.current
    val localPlayerExtractors = LocalPlayerExtractors.current
    val inPip = pip?.inPip == true
    ApplyLocalVideoWindow(fullscreen, inPip, options.rotationMode, options.immersiveMode)
    DisposableEffect(pip, fullscreen) {
        pip?.setFullscreenMode(fullscreen)
        onDispose { pip?.setFullscreenMode(false) }
    }
    val currentState = rememberUpdatedState(current)
    val viewedCallback = rememberUpdatedState(onViewed)
    val errorCallback = rememberUpdatedState(onError)
    var progressiveStall by remember(context) { mutableStateOf<ProgressivePlayerStall?>(null) }
    val readyBookmark = remember(context, localPlayerExtractors) { VideoReadyBookmark() }
    val playingItemCallback = rememberUpdatedState(onPlayingItem)
    val allowedUrls = remember(context) { AtomicReference<Set<Uri>>(emptySet()) }
    val player = remember(context, localPlayerExtractors) {
        val localSources = localMediaDataSources(context)
        val restrictedSources = DataSource.Factory {
            val source = localSources.createDataSource()
            object : DataSource by source {
                override fun open(dataSpec: DataSpec): Long {
                    if (dataSpec.uri !in allowedUrls.get()) throw IOException("A mídia aponta para uma fonte não autorizada.")
                    return source.open(dataSpec)
                }
            }
        }
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(restrictedSources, localPlayerExtractors.create(context)))
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .build().apply {
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    val cause = generateSequence<Throwable>(error) { it.cause }.take(12).firstOrNull {
                        it is ProgressiveReadPausedException || it is ProgressiveReadUnavailableException ||
                            it is ProgressiveReadUnsupportedException
                    }
                    val reason = when (cause) {
                        is ProgressiveReadPausedException -> ProgressiveUnavailableReason.PAUSED
                        is ProgressiveReadUnavailableException -> cause.reason
                        is ProgressiveReadUnsupportedException -> cause.reason
                        else -> null
                    }
                    val uri = this@apply.currentMediaItem?.localConfiguration?.uri
                        ?.takeIf { it.isProgressivePlaybackUri(context.packageName) }
                    progressiveStall = if (uri != null &&
                        reason in setOf(ProgressiveUnavailableReason.PAUSED, ProgressiveUnavailableReason.READ_TIMEOUT)
                    ) {
                        val id = uri.pathSegments.first()
                        val http = if (id == "torrent") null
                            else DownloadSnapshots.items.value.firstOrNull { it.id == id }
                        ProgressivePlayerStall(uri, http?.confirmedVideoBytes() ?: 0L)
                    } else null
                    errorCallback.value(reason?.let(::localProgressiveUnavailableMessage)
                        ?: "Não foi possível reproduzir este arquivo neste dispositivo.")
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    val stall = progressiveStall
                    if (stall != null && mediaItem?.localConfiguration?.uri != stall.uri) {
                        progressiveStall = null
                        errorCallback.value(null)
                    }
                    playingItemCallback.value(mediaItem)
                }

                override fun onRenderedFirstFrame() {
                    val active = this@apply.currentMediaItem?.localConfiguration?.uri ?: return
                    readyBookmark.record(active, this@apply.currentPosition)
                }

                @OptIn(UnstableApi::class)
                override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                    if (oldPosition.mediaItemIndex == newPosition.mediaItemIndex) return
                    val previousUri = oldPosition.mediaItem?.localConfiguration?.uri
                        ?.takeIf(LocalVideoCatalog::isLocalReadableUri) ?: return
                    val prefs = VideoPlayerPreferences(context)
                    if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) prefs.clearPosition(previousUri)
                    else if (oldPosition.positionMs > 0L) prefs.savePosition(previousUri, oldPosition.positionMs)
                }
            })
        }
    }
    fun retryStalledPlayback(present: ExoPlayer): Boolean {
        val stall = progressiveStall ?: return false
        if (present.currentMediaItem?.localConfiguration?.uri != stall.uri || present.playerError == null) return false
        progressiveStall = null
        errorCallback.value(null)
        // Reopen only the Media3 source at its current seek position. The transfer belongs to the worker.
        present.prepare()
        return true
    }
    LaunchedEffect(player, progressiveStall) {
        val stall = progressiveStall ?: return@LaunchedEffect
        val id = stall.uri.pathSegments.first()
        val recovery = if (id == "torrent") {
            val torrent = stall.uri.pathSegments.getOrNull(1) ?: return@LaunchedEffect
            val jobs = TorrentQueue.get(context).jobs
            val baseline = jobs.value.firstOrNull { it.id == torrent }?.downloaded ?: 0L
            val ready = setOf("READY", "SAVED")
            val terminal = setOf("ERROR")
            jobs.map { list ->
                val job = list.firstOrNull { it.id == torrent }
                progressiveReadRecovery(
                    itemExists = job != null,
                    state = job?.phase?.name.orEmpty(),
                    bytes = job?.downloaded ?: 0L,
                    baselineBytes = baseline,
                    readyStates = ready,
                    terminalStates = terminal,
                )
            }.first { it != ProgressiveReadRecovery.WAIT }
        } else {
            val ready = setOf("COMPLETE")
            val terminal = setOf("ERROR", "CORRUPT", "CANCELLED")
            DownloadSnapshots.items.map { list ->
                val item = list.firstOrNull { it.id == id }
                progressiveReadRecovery(
                    itemExists = item != null,
                    state = item?.state.orEmpty(),
                    bytes = item?.confirmedVideoBytes() ?: 0L,
                    baselineBytes = stall.httpBaselineBytes,
                    readyStates = ready,
                    terminalStates = terminal,
                )
            }.first { it != ProgressiveReadRecovery.WAIT }
        }
        if (progressiveStall !== stall) return@LaunchedEffect
        if (recovery == ProgressiveReadRecovery.RETRY && retryStalledPlayback(player)) return@LaunchedEffect
        progressiveStall = null
        if (player.currentMediaItem?.localConfiguration?.uri == stall.uri && player.playerError != null) {
            errorCallback.value(localProgressiveUnavailableMessage(ProgressiveUnavailableReason.FAILED))
        }
    }
    val playlistAllowlist = remember(playlist, subtitleConfigurations) {
        localVideoAllowlist(playlist, subtitleConfigurations, null)
    }
    SideEffect {
        val nextAllowed = playlistAllowlist + localVideoAllowlist(emptyList(), emptyMap(), player.currentMediaItem)
        if (allowedUrls.get() != nextAllowed) allowedUrls.set(nextAllowed)
    }
    BindLocalVideoSession(player, showNotification = options.mediaNotification)
    var position by remember(player) { mutableLongStateOf(0L) }
    var duration by remember(player) { mutableLongStateOf(0L) }
    var bufferedPosition by remember(player) { mutableLongStateOf(0L) }
    val progress = remember(context) { VideoPlayerPreferences(context) }
    val lastRequestedUri = remember(player) { mutableStateOf(current.uri.toString()) }
    LaunchedEffect(player, current.uri, playlist, subtitleConfigurations) {
        val localPlaylist = playlist.filter { LocalVideoCatalog.isLocalReadableUri(it.uri) }
        val mediaItems = localPlaylist.map { video ->
            MediaItem.Builder().setUri(video.uri)
                .setMimeType(video.mimeType?.substringBefore(';')?.takeIf { it.startsWith("video/") })
                .setMediaMetadata(MediaMetadata.Builder().setTitle(video.displayName).build())
                .setSubtitleConfigurations(subtitleConfigurations[video.uri].orEmpty()
                    .filter { LocalVideoCatalog.isLocalReadableUri(it.uri) })
                .build()
        }
        val selectedUri = current.uri.toString()
        val selectionChanged = lastRequestedUri.value != selectedUri
        val initial = player.mediaItemCount == 0
        val activeItem = player.currentMediaItem
        val existingUris = (0 until player.mediaItemCount).mapNotNull { index ->
            player.getMediaItemAt(index).localConfiguration?.uri
                ?.takeIf(LocalVideoCatalog::isLocalReadableUri)?.toString()
        }
        val requestedUris = localPlaylist.map { it.uri.toString() }
        val queueUpdate = videoQueueUpdate(existingUris, requestedUris)
        val snapshot = VideoPlaybackSnapshot(
            mediaUri = activeItem?.localConfiguration?.uri
                ?.takeIf(LocalVideoCatalog::isLocalReadableUri)?.toString(),
            positionMs = player.currentPosition.coerceAtLeast(0L),
            playWhenReady = player.playWhenReady,
        )
        val resumeAt = if (options.resume) progress.position(current.uri) else 0L
        val replacement = resolveVideoQueueReplacement(
            snapshot = snapshot,
            selectedUri = selectedUri,
            queueUris = localPlaylist.map { it.uri.toString() },
            selectionChanged = selectionChanged,
            initial = initial,
            initialPositionMs = resumeAt,
        )
        fun refreshExistingSubtitles(): Boolean {
            val existingItems = (0 until player.mediaItemCount).map(player::getMediaItemAt)
            val changed = subtitleConfigurationUpdateIndices(existingItems, mediaItems)
            if (changed.isEmpty()) return false
            allowedUrls.set(localVideoAllowlist(localPlaylist, subtitleConfigurations, activeItem))
            if (player.currentMediaItemIndex in changed && replacement != null) {
                // Updating a MergingMediaSource in place does not rebuild its subtitle children.
                // Only rebuild the active playback if its own subtitle sources changed.
                val trackSelectionParameters = player.trackSelectionParameters
                player.setMediaItems(mediaItems, replacement.mediaItemIndex, replacement.positionMs)
                player.trackSelectionParameters = trackSelectionParameters
                player.prepare()
                player.playWhenReady = replacement.playWhenReady
                return true
            }
            for (index in changed) {
                // Objectively replace the source, not just MediaItem metadata. Keep the active
                // media source in the queue when only an inactive item's subtitles changed.
                player.addMediaItem(index + 1, mediaItems[index])
                player.removeMediaItem(index)
            }
            return false
        }
        if (initial && replacement != null) {
            // Restoring an old view does not restore an old reader failure.
            errorCallback.value(null)
            allowedUrls.set(localVideoAllowlist(localPlaylist, subtitleConfigurations, activeItem))
            player.setMediaItems(mediaItems, replacement.mediaItemIndex, replacement.positionMs)
            player.prepare()
            player.playWhenReady = replacement.playWhenReady
        } else if (queueUpdate == VideoQueueUpdate.ADD) {
            allowedUrls.set(localVideoAllowlist(localPlaylist, subtitleConfigurations, activeItem))
            var liveUris = existingUris.toMutableList()
            requestedUris.forEachIndexed { index, uri ->
                if (liveUris.getOrNull(index) == uri) return@forEachIndexed
                val item = mediaItems.getOrNull(index) ?: return@forEachIndexed
                player.addMediaItem(index, item)
                liveUris.add(index, uri)
            }
            if (!refreshExistingSubtitles() && selectionChanged && replacement != null) {
                player.seekTo(replacement.mediaItemIndex, replacement.positionMs)
                player.playWhenReady = replacement.playWhenReady
            }
        } else if (queueUpdate == VideoQueueUpdate.REPLACE && replacement != null) {
            allowedUrls.set(localVideoAllowlist(localPlaylist, subtitleConfigurations, activeItem))
            player.setMediaItems(mediaItems, replacement.mediaItemIndex, replacement.positionMs)
            player.prepare()
            player.playWhenReady = replacement.playWhenReady
        } else if (!refreshExistingSubtitles() && selectionChanged && replacement != null) {
            player.seekTo(replacement.mediaItemIndex, replacement.positionMs)
            player.playWhenReady = replacement.playWhenReady
        }
        lastRequestedUri.value = selectedUri
    }

    LaunchedEffect(player) {
        val recorded = HashSet<Uri>()
        var lastActiveUri: Uri? = null
        var playedTicks = 0
        var lastClearedUri: Uri? = null
        var checkpoint = SystemClock.elapsedRealtime()
        while (isActive) {
            val currentPosition = player.currentPosition.coerceAtLeast(0L)
            position = currentPosition
            val currentDuration = player.duration.takeIf { it > 0L } ?: 0L
            duration = currentDuration
            bufferedPosition = player.bufferedPosition.coerceAtLeast(position)
            val activeUri = player.currentMediaItem?.localConfiguration?.uri
            if (activeUri != null && player.playbackState == Player.STATE_READY) {
                readyBookmark.record(activeUri, currentPosition)
            }
            if (lastActiveUri != activeUri) {
                lastActiveUri = activeUri
                playedTicks = 0
                lastClearedUri = null
            }
            val progressUpdate = activeUri?.takeIf(LocalVideoCatalog::isLocalReadableUri)?.let {
                videoProgressUpdate(currentDuration, currentPosition, player.playbackState == Player.STATE_ENDED)
            }
            if (progressUpdate == VideoProgressUpdate.Clear && activeUri != null) {
                if (activeUri != lastClearedUri) progress.clearPosition(activeUri)
                lastClearedUri = activeUri
            } else if (progressUpdate != null) {
                lastClearedUri = null
            }
            if (player.isPlaying && ++playedTicks >= 5) {
                activeUri?.takeIf(LocalVideoCatalog::isLocalReadableUri)
                    ?.takeIf { recorded.add(it) }?.let(viewedCallback.value)
                val now = SystemClock.elapsedRealtime()
                if (activeUri != null && now - checkpoint >= 15_000L && currentPosition > 0L) {
                    checkpoint = now
                    when (progressUpdate) {
                        is VideoProgressUpdate.Save -> progress.savePosition(activeUri, progressUpdate.positionMs)
                        VideoProgressUpdate.Clear -> progress.clearPosition(activeUri)
                        VideoProgressUpdate.Keep, null -> Unit
                    }
                }
            }
            delay(750)
        }
    }
    LaunchedEffect(player, options.maxResolution, options.maxFps, options.maxAudioChannels) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(Int.MAX_VALUE, options.maxResolution.takeIf { it > 0 } ?: Int.MAX_VALUE)
            .setMaxVideoFrameRate(options.maxFps.takeIf { it > 0 } ?: Int.MAX_VALUE)
            .setMaxAudioChannelCount(options.maxAudioChannels.takeIf { it > 0 } ?: Int.MAX_VALUE)
            .build()
    }
    LaunchedEffect(player, options.preferredAudio) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setPreferredAudioLanguage(options.preferredAudio.ifBlank { null }).build()
    }
    LaunchedEffect(player, options.preferredText, options.captions) {
        val prefs = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, options.captions == VideoCaptionMode.OFF)
            .setSelectUndeterminedTextLanguage(options.captions == VideoCaptionMode.ON)
        if (options.captions == VideoCaptionMode.AUTO && options.preferredText.isBlank()) {
            prefs.setPreferredTextLanguageAndRoleFlagsToCaptioningManagerSettings(context)
        } else {
            prefs.setPreferredTextLanguage(options.preferredText.ifBlank { null })
                .setPreferredTextRoleFlags(if (options.captions == VideoCaptionMode.ON) C.ROLE_FLAG_CAPTION or C.ROLE_FLAG_SUBTITLE else 0)
        }
        player.trackSelectionParameters = prefs.build()
    }
    DisposableEffect(player, options.captions, options.preferredText) {
        // "Ativadas" must also work when older local subtitle tracks have neither
        // a language nor the default/forced track flags. Manual Off still wins.
        val fallback = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                if (options.captions != VideoCaptionMode.ON) return
                val current = player.trackSelectionParameters
                if (C.TRACK_TYPE_TEXT in current.disabledTrackTypes) return
                val textGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
                if (textGroups.any { group -> (0 until group.length).any(group::isTrackSelected) }) return
                val supported = textGroups.flatMap { group ->
                    (0 until group.length).filter { group.isTrackSupported(it) }.map { group to it }
                }
                val preferred = options.preferredText.substringBefore('-')
                val chosen = supported.firstOrNull { (group, index) -> preferred.isNotEmpty() &&
                    group.getTrackFormat(index).language?.substringBefore('-')?.equals(preferred, ignoreCase = true) == true
                } ?: supported.firstOrNull() ?: return
                val override = TrackSelectionOverride(chosen.first.mediaTrackGroup, chosen.second)
                if (current.overrides[chosen.first.mediaTrackGroup] == override) return
                player.trackSelectionParameters = current.buildUpon().setOverrideForType(override).build()
            }
        }
        player.addListener(fallback)
        onDispose { player.removeListener(fallback) }
    }
    LaunchedEffect(player, options.speed) { player.setPlaybackSpeed(options.speed) }
    LaunchedEffect(player, options.seekSeconds, options.autoplay) {
        player.setSeekBackIncrementMs(options.seekSeconds * 1_000L)
        player.setSeekForwardIncrementMs(options.seekSeconds * 1_000L)
        player.setPauseAtEndOfMediaItems(!options.autoplay)
    }
    LaunchedEffect(player, duration) {
        if (duration > 0L && player.currentPosition > duration) {
            player.seekTo(resumePositionFor(player.currentPosition, duration))
        }
    }
    fun savePosition() {
        val videoUri = videoProgressTargetUri(player.currentMediaItem?.localConfiguration?.uri, currentState.value.uri)
        if (!LocalVideoCatalog.isLocalReadableUri(videoUri)) return
        val total = player.duration
        val unverifiedSeek = videoUri.isProgressivePlaybackUri(context.packageName) &&
            player.playbackState in setOf(Player.STATE_BUFFERING, Player.STATE_IDLE)
        val safePosition = readyBookmark.positionFor(
            videoUri, player.currentPosition, awaitingProgressiveData = unverifiedSeek,
        ) ?: return // Keep the preceding persisted position if this session never reached a readable frame.
        when (val update = videoProgressUpdate(total, safePosition, player.playbackState == Player.STATE_ENDED)) {
            VideoProgressUpdate.Keep -> Unit
            VideoProgressUpdate.Clear -> progress.clearPosition(videoUri)
            is VideoProgressUpdate.Save -> progress.savePosition(videoUri, update.positionMs)
        }
    }
    LaunchedEffect(player, pip, options.pipEnabled && options.autoPip) { pip?.bind(player, autoEnter = options.pipEnabled && options.autoPip) }
    DisposableEffect(player, lifecycle, pip) {
        onPlayer(player)
        onPlayingItem(player.currentMediaItem)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) savePosition()
            if (event == Lifecycle.Event.ON_STOP && pip?.inOrEnteringPip() != true) {
                player.pause()
                savePosition()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            onPlayer(null)
            onVideoSurface(null)
            savePosition()
            lifecycle.removeObserver(observer)
            pip?.unbind(player)
            player.release()
        }
    }
    var showControls by remember(player) { mutableStateOf(true) }
    var moreVisible by remember(player) { mutableStateOf(false) }
    var controlInteractionVersion by remember(player) { mutableIntStateOf(0) }
    var optionsPanelResetSignal by remember(player) { mutableIntStateOf(0) }
    var queueDialogSignal by remember(player) { mutableIntStateOf(0) }
    var markersDialogSignal by remember(player) { mutableIntStateOf(0) }
    var informationDialogSignal by remember(player) { mutableIntStateOf(0) }
    var feedback by remember(player) { mutableStateOf<String?>(null) }
    fun touchControls() {
        showControls = true
        controlInteractionVersion++
    }
    LaunchedEffect(progressiveStall) {
        if (progressiveStall != null) touchControls()
    }
    BackHandler(enabled = shouldCloseVideoOptionsPanelOnBack(moreVisible, inPip)) {
        moreVisible = false
        touchControls()
    }
    LaunchedEffect(controlInteractionVersion, showControls, gestures.locked, inPip, options.controlsSeconds) {
        if (!showControls || gestures.locked || inPip || options.controlsSeconds <= 0) return@LaunchedEffect
        delay(options.controlsSeconds * 1_000L)
        showControls = false
        moreVisible = false
    }
    LaunchedEffect(feedback) {
        if (feedback != null) {
            delay(1_100L)
            feedback = null
        }
    }
    val currentPlayer = rememberUpdatedState(player)
    val currentGestures = rememberUpdatedState(gestures)
    val gestureWindow = context.videoActivity()?.window
    DisposableEffect(gestureWindow, gestures.brightnessEnabled) {
        val before = gestureWindow?.attributes?.screenBrightness ?: -1f
        onDispose {
            if (gestureWindow != null && gestures.brightnessEnabled) runCatching {
                gestureWindow.attributes = gestureWindow.attributes.apply { screenBrightness = before }
            }
        }
    }
    val systemVolume = remember(context, player) {
        VideoGestureVolume(context.getSystemService(android.media.AudioManager::class.java))
    }
    val gestureCallbacks = VideoGestureCallbacks(
        onBrightnessDelta = { delta ->
            if (gestureWindow != null) runCatching {
                val params = gestureWindow.attributes
                params.screenBrightness = ((params.screenBrightness.takeIf { it >= 0f } ?: 0.5f) + delta).coerceIn(0.05f, 1f)
                gestureWindow.attributes = params
                feedback = "Brilho ${(params.screenBrightness * 100f).toInt()}%"
            }
        },
        onVolumeDelta = { delta ->
            val applied = systemVolume.change(delta)
            if (applied != null) feedback = "Volume ${applied}%"
            else if (delta.isFinite()) {
                val present = currentPlayer.value
                present.volume = (present.volume + delta).coerceIn(0f, 1f)
                feedback = "Volume do vídeo ${(present.volume * 100f).toInt()}%"
            }
        },
        onSeekPreview = { seekMs -> feedback = formatPlayerTime(seekMs) },
        onSeekCommit = { seekMs ->
            val present = currentPlayer.value
            if (present.isCurrentMediaItemSeekable && seekMs >= 0) {
                val target = seekMs.coerceAtMost(present.duration.takeIf { it >= 0 } ?: seekMs)
                present.seekTo(target)
                retryStalledPlayback(present)
                feedback = formatPlayerTime(target)
            }
        },
        onApplySpeed = { value -> currentPlayer.value.setPlaybackSpeed(value); feedback = "${value}×" },
        onRestoreSpeed = { feedback = null },
        onFeedback = { value -> feedback = value },
        onTap = {
            if (gestures.locked) {
                showControls = true
            } else {
                showControls = !showControls
                if (!showControls) moreVisible = false
            }
            controlInteractionVersion++
        },
    )
    val localView = LocalView.current
    val safeInsets = ViewCompat.getRootWindowInsets(localView)?.getInsets(
        WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
    )
    val selectedVideoSize = player.videoSize
    val resolution = selectedVideoSize.takeIf { it.width > 0 && it.height > 0 }
        ?.let { "${it.width}×${it.height}" }
    val episodeLabel = current.episode?.let { "Episódio ${formatEpisode(it)}" } ?: "Episódio"
    val selectedTrackState = ReiVexNativePlayerUiState(
        title = player.currentMediaItem?.mediaMetadata?.title?.toString()?.ifBlank { null } ?: current.displayName,
        episodeLabel = listOfNotNull(episodeLabel, resolution).joinToString(" • "),
        technicalLine = playerTechnicalLine(player),
        positionMs = position,
        durationMs = duration,
        bufferedPositionMs = bufferedPosition,
        isPlaying = player.isPlaying,
        isBuffering = player.playbackState == Player.STATE_BUFFERING,
        hasRenderedFirstFrame = player.playbackState != Player.STATE_IDLE && selectedVideoSize.width > 0,
        ended = player.playbackState == Player.STATE_ENDED,
        // A stalled seek is recoverable: leave the progress bar and controls usable.
        errorVisible = playbackError != null && progressiveStall == null,
        controlsVisible = showControls,
        locked = gestures.locked,
        canNext = player.hasNextMediaItem(),
        canPrevious = player.hasPreviousMediaItem(),
        aspectLabel = allowedResize.firstOrNull { it.first == options.resizeMode }?.second ?: "Ajustar",
        sleepTimerLabel = if (sleepDeadline > SystemClock.elapsedRealtime()) {
            PlayerTimeFormatter.format(sleepDeadline - SystemClock.elapsedRealtime())
        } else "Desativado",
        playbackSpeed = player.playbackParameters.speed,
        audioTrackLabel = selectedPlayerTrackLabel(player, C.TRACK_TYPE_AUDIO),
        subtitleTrackLabel = selectedPlayerTrackLabel(player, C.TRACK_TYPE_TEXT),
        audioTrackSelectionEnabled = player.currentTracks.groups.any { it.type == C.TRACK_TYPE_AUDIO && it.isSupported },
        subtitleTrackSelectionEnabled = player.currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT && it.isSupported },
        autoplayNext = options.autoplay,
        horizontalSeekEnabled = gestures.horizontalSeekEnabled,
        volumeGesturesEnabled = gestures.volumeEnabled,
        brightnessGesturesEnabled = gestures.brightnessEnabled,
        doubleTapEnabled = gestures.doubleTapEnabled,
        longPressEnabled = gestures.longPressEnabled,
        safeTopPx = safeInsets?.top ?: 0,
        safeBottomPx = safeInsets?.bottom ?: 0,
    )
    Box(
        modifier = if (fullscreen || inPip) Modifier.fillMaxSize()
            else Modifier.fillMaxWidth().heightIn(max = 520.dp).aspectRatio(16f / 9f),
    ) {
        AndroidView(
            modifier = Modifier.matchParentSize(),
            factory = { viewContext ->
                (LayoutInflater.from(viewContext).inflate(R.layout.native_player_view, null, false) as VideoGesturePlayerView).apply {
                    updateGestureBindings({ currentPlayer.value }, { currentGestures.value }, gestureCallbacks)
                    this.player = player
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    useController = false
                }
            },
            update = { view ->
                view.updateGestureBindings({ currentPlayer.value }, { currentGestures.value }, gestureCallbacks)
                view.player = player
                pip?.setSourceView(view)
                onVideoSurface(view.videoSurfaceView)
                view.useController = false
                view.resizeMode = options.resizeMode
                view.keepScreenOn = options.keepScreenOn
                view.subtitleView?.apply {
                    setUserDefaultStyle()
                    setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * options.captionScale)
                    setBottomPaddingFraction(options.captionPaddingPercent / 100f)
                    setApplyEmbeddedStyles(options.embeddedStyle)
                    setApplyEmbeddedFontSizes(options.embeddedStyle)
                }
            },
            onRelease = { pip?.setSourceView(null); it.player = null; it.keepScreenOn = false },
        )
        if (!inPip) {
            ReiVexNativePlayerControls(
                state = selectedTrackState,
                seekSeconds = options.seekSeconds.toLong(),
                onBack = { onExitPlayer(); touchControls() },
                onPlayPause = {
                    if (progressiveStall != null) {
                        player.play()
                        retryStalledPlayback(player)
                    } else if (player.isPlaying) player.pause() else player.play()
                    touchControls()
                },
                onSeekRelative = { delta ->
                    val target = (player.currentPosition + delta).coerceIn(0L, player.duration.takeIf { it > 0L } ?: Long.MAX_VALUE)
                    player.seekTo(target)
                    retryStalledPlayback(player)
                    feedback = formatPlayerTime(target)
                    touchControls()
                },
                onSeekTo = { target ->
                    if (player.duration > 0L) {
                        player.seekTo(target.coerceIn(0L, player.duration))
                        retryStalledPlayback(player)
                    }
                    touchControls()
                },
                onToggleLock = { onLock(); touchControls() },
                onResize = { moreVisible = false; queueDialogSignal++; touchControls() },
                onSource = {
                    moreVisible = !moreVisible
                    if (moreVisible) optionsPanelResetSignal++
                    touchControls()
                },
                onNext = {
                    if (player.hasNextMediaItem()) {
                        player.seekTo(player.nextMediaItemIndex, 0L)
                        player.play()
                    }
                    touchControls()
                },
            )
            if (moreVisible && !gestures.locked) {
                BoxWithConstraints(Modifier.matchParentSize()) {
                    val panelWidth = minOf(410.dp, (maxWidth - 24.dp).coerceAtLeast(240.dp))
                    val panelHeight = minOf(380.dp, (maxHeight - 72.dp).coerceAtLeast(220.dp))
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(top = 56.dp, end = 8.dp)
                            .width(panelWidth).heightIn(max = panelHeight)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {},
                            ),
                    ) {
                        ReiVexNativePlayerOptionsPanel(
                            state = selectedTrackState,
                            showPictureInPicture = options.pipEnabled && pip?.supported == true,
                            resetSignal = optionsPanelResetSignal,
                            onPrevious = {
                                if (player.hasPreviousMediaItem()) {
                                    player.seekTo(player.previousMediaItemIndex, 0L)
                                    player.play()
                                }
                                touchControls()
                            },
                            onNext = {
                                if (player.hasNextMediaItem()) {
                                    player.seekTo(player.nextMediaItemIndex, 0L)
                                    player.play()
                                }
                                touchControls()
                            },
                            onPlaybackSpeed = {
                                showPlayerSpeedSelection(context, player.playbackParameters.speed) { speed ->
                                    player.setPlaybackSpeed(speed)
                                    onOptionsChanged(options.copy(speed = speed))
                                    feedback = String.format(Locale.US, "%.2fx", speed)
                                    touchControls()
                                }
                            },
                            onSleepTimer = {
                                showPlayerSleepTimerSelection(context) { minutes ->
                                    onSleepMinutes(minutes)
                                    touchControls()
                                }
                            },
                            onRestart = {
                                player.seekTo(0L)
                                readyBookmark.clear()
                                retryStalledPlayback(player)
                                progress.clearPosition(videoProgressTargetUri(player.currentMediaItem?.localConfiguration?.uri, current.uri))
                                feedback = "00:00"
                                touchControls()
                            },
                            onHistory = {
                                moreVisible = false
                                showPlayerHistory(context, historyItems) { onHistorySelect(it) }
                            },
                            onMarkers = { markersDialogSignal++; moreVisible = false; touchControls() },
                            onAutoplayChanged = { enabled ->
                                onOptionsChanged(options.copy(autoplay = enabled))
                                touchControls()
                            },
                            onGesturesChanged = { enabled ->
                                onGesturesChanged(gestures.copy(horizontalSeekEnabled = enabled))
                                touchControls()
                            },
                            onVolumeGestureChanged = { enabled ->
                                onGesturesChanged(gestures.copy(volumeEnabled = enabled))
                                touchControls()
                            },
                            onBrightnessGestureChanged = { enabled ->
                                onGesturesChanged(gestures.copy(brightnessEnabled = enabled))
                                touchControls()
                            },
                            onDoubleTapChanged = { enabled ->
                                onGesturesChanged(gestures.copy(doubleTapEnabled = enabled))
                                touchControls()
                            },
                            onLongPressChanged = { enabled ->
                                onGesturesChanged(gestures.copy(longPressEnabled = enabled))
                                touchControls()
                            },
                            onPictureInPicture = {
                                moreVisible = false
                                if (pip?.enter() != true) onPipError()
                            },
                            onInformation = { informationDialogSignal++; moreVisible = false; touchControls() },
                            onSettings = { moreVisible = false; onSettings(); touchControls() },
                        )
                    }
                }
            }
        }
        val stalled = progressiveStall
        if (!inPip) (if (fullscreen || stalled != null) playbackError ?: feedback else feedback)?.let { message ->
            Surface(Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
                shape = MaterialTheme.shapes.large) {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(message, Modifier.padding(vertical = 2.dp))
                    if (stalled != null && !gestures.locked) {
                        TextButton(onClick = {
                            val position = readyBookmark.positionFor(stalled.uri, 0L, awaitingProgressiveData = true) ?: 0L
                            player.seekTo(position)
                            retryStalledPlayback(player)
                            touchControls()
                        }) { Text("Voltar ao trecho disponível") }
                    }
                }
            }
        }
    }
    VideoEpisodeQueueAction(player, playlist, onSelect = { touchControls() },
        openSignal = queueDialogSignal, showButton = false)
    playingUri?.let { uri ->
        VideoMarkersAction(player, uri, onChanged = {}, openSignal = markersDialogSignal, showButton = false)
        VideoPlaybackInfoAction(player, openSignal = informationDialogSignal, showButton = false)
    }
    if (fullscreen || inPip) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(formatPlayerTime(position), style = MaterialTheme.typography.bodySmall)
        Text(formatPlayerTime(duration), style = MaterialTheme.typography.bodySmall)
    }
    playlist.getOrNull(player.currentMediaItemIndex + 1)?.let { next ->
        Text("Próximo: ${next.displayName}", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun formatEpisode(value: Double): String =
    if (value % 1.0 == 0.0) value.toInt().toString() else value.toString()

private fun formatBytes(value: Long): String {
    var amount = value.toDouble()
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var unit = 0
    while (amount >= 1024.0 && unit < units.lastIndex) { amount /= 1024.0; unit++ }
    return String.format(Locale.ROOT, "%.1f %s", amount, units[unit])
}

private fun localVideoAllowlist(
    playlist: List<LocalVideo>,
    subtitles: Map<Uri, List<MediaItem.SubtitleConfiguration>>,
    activeItem: MediaItem?,
): Set<Uri> = buildSet {
    playlist.forEach { video ->
        if (LocalVideoCatalog.isLocalReadableUri(video.uri)) add(video.uri)
        subtitles[video.uri].orEmpty().forEach { subtitle ->
            if (LocalVideoCatalog.isLocalReadableUri(subtitle.uri)) add(subtitle.uri)
        }
    }
    activeItem?.localConfiguration?.let { active ->
        if (LocalVideoCatalog.isLocalReadableUri(active.uri)) add(active.uri)
        active.subtitleConfigurations.forEach { subtitle ->
            if (LocalVideoCatalog.isLocalReadableUri(subtitle.uri)) add(subtitle.uri)
        }
    }
}

/** Snapshot and target for a queue replacement, kept independent of ExoPlayer for policy tests. */
internal data class VideoPlaybackSnapshot(
    val mediaUri: String?,
    val positionMs: Long,
    val playWhenReady: Boolean,
)

internal data class VideoQueueReplacement(
    val mediaItemIndex: Int,
    val positionMs: Long,
    val playWhenReady: Boolean,
)

internal fun resolveVideoQueueReplacement(
    snapshot: VideoPlaybackSnapshot,
    selectedUri: String,
    queueUris: List<String>,
    selectionChanged: Boolean,
    initial: Boolean,
    initialPositionMs: Long,
): VideoQueueReplacement? {
    if (queueUris.isEmpty()) return null
    val targetUri = if (initial || selectionChanged) selectedUri else snapshot.mediaUri ?: return null
    val targetIndex = queueUris.indexOf(targetUri)
    if (targetIndex < 0) return null
    val startsNewSelection = initial || selectionChanged
    return VideoQueueReplacement(
        mediaItemIndex = targetIndex,
        positionMs = if (startsNewSelection) initialPositionMs.coerceAtLeast(0L) else snapshot.positionMs.coerceAtLeast(0L),
        playWhenReady = if (startsNewSelection) true else snapshot.playWhenReady,
    )
}
