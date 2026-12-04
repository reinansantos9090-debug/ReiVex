package com.reivex.browser.medialibrary.video

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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

/**
 * Local-only video library. The host should pass completed, authorized content URIs.
 * Supply [selected] to open a particular local item; otherwise this renders the library.
 */
@Composable
internal fun VideoLibraryPane(
    selected: Uri? = null,
    files: List<Uri>,
    onBack: () -> Unit,
    subtitles: Map<Uri, List<MediaItem.SubtitleConfiguration>> = emptyMap(),
) {
    val context = LocalContext.current
    val pip = LocalVideoPip.current
    val inPip = pip?.inPip == true
    var catalog by remember { mutableStateOf<List<LocalVideo>>(emptyList()) }
    var catalogLoading by remember { mutableStateOf(true) }
    LaunchedEffect(context, files) {
        catalogLoading = true
        try {
            catalog = withContext(Dispatchers.IO) { LocalVideoCatalog.from(context.contentResolver, files) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } finally {
            catalogLoading = false
        }
    }
    val prefs = remember(context) { VideoPlayerPreferences(context) }
    var options by remember(prefs) { mutableStateOf(prefs.read()) }
    var activePlayer by remember { mutableStateOf<Player?>(null) }
    var activeSurface by remember { mutableStateOf<View?>(null) }
    val gesturePrefs = remember(context) { VideoGesturePreferences(context) }
    var gestures by remember(gesturePrefs) { mutableStateOf(gesturePrefs.read()) }
    var locked by remember { mutableStateOf(false) }
    var markerVersion by remember { mutableStateOf(0) }
    var sleepDeadline by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(activePlayer, sleepDeadline) {
        val player = activePlayer ?: return@LaunchedEffect
        if (sleepDeadline > 0L) {
            delay(remainingVideoSleepMs(sleepDeadline))
            player.pause()
            sleepDeadline = 0L
        }
    }
    val metadataPreference = remember(context) { OnlineVideoMetadataPreference(context) }
    var metadataEnabled by rememberSaveable { mutableStateOf(metadataPreference.enabled) }
    val history = remember(context) { VideoPlaybackHistory(context) }
    var historyVersion by remember { mutableStateOf(0) }
    var recent by remember { mutableStateOf<List<LocalVideo>>(emptyList()) }
    LaunchedEffect(catalog, historyVersion) {
        recent = withContext(Dispatchers.IO) { history.recent(catalog, limit = 80) }
    }
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    var selectedUri by rememberSaveable(selected?.toString()) { mutableStateOf(selected?.takeIf(LocalVideoCatalog::isLocalReadableUri)?.toString()) }
    var selectedCollection by rememberSaveable { mutableStateOf<String?>(null) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(inPip) { if (inPip) settingsOpen = false }
    val chrome = !(fullscreen || inPip)
    var errorMessage by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(selected) {
        if (selected != null && LocalVideoCatalog.isLocalReadableUri(selected)) {
            selectedUri = selected.toString()
            selectedCollection = null
            showHistory = false
        }
    }
    fun back() {
        when {
            fullscreen -> fullscreen = false
            selectedUri != null -> {
                selectedUri = null; errorMessage = null; sleepDeadline = 0L; locked = false
            }
            selectedCollection != null -> selectedCollection = null
            showHistory -> showHistory = false
            else -> onBack()
        }
    }
    BackHandler(enabled = fullscreen || selectedUri != null || selectedCollection != null || showHistory) { back() }

    val collections = remember(catalog) {
        catalog.groupBy { it.groupTitle.lowercase(Locale.ROOT) }
    }
    val current = selectedUri?.let { raw -> catalog.firstOrNull { it.uri.toString() == raw } }
        ?: selectedUri?.takeIf { !catalogLoading }?.let { raw ->
            val uri = Uri.parse(raw)
            LocalVideoCatalog.parse(uri.lastPathSegment?.substringAfterLast('/') ?: "Vídeo", null, uri, null)
        }
    val episodes = selectedCollection?.let { title -> collections[title].orEmpty() }
    var playingItem by remember(current?.uri) { mutableStateOf<MediaItem?>(null) }
    val playingName = playingItem?.mediaMetadata?.title?.toString() ?: current?.displayName
    val playingUri = playingItem?.localConfiguration?.uri ?: current?.uri
    val queue = remember(current, collections) {
        current?.let { episodePlaybackQueue(it, collections[it.groupTitle.lowercase(Locale.ROOT)].orEmpty()) }
            ?: emptyList()
    }

    Column(Modifier.fillMaxSize()) {
        if (chrome) VexScreenHeader(
            title = playingName ?: episodes?.firstOrNull()?.groupTitle ?: if (showHistory) "Histórico de reprodução" else "Vídeos",
            subtitle = when {
                current != null -> "Reprodução local"
                selectedCollection != null -> "Temporadas e episódios"
                else -> "${catalog.size} vídeos locais"
            },
            onBack = if (selectedUri != null || selectedCollection != null || showHistory) ::back else onBack,
            actions = {
                if (!locked && pip?.supported == true && activePlayer != null) IconButton(onClick = {
                    if (!pip.enter()) errorMessage = "O miniplayer não pôde ser aberto. Verifique se está permitido pelo Android."
                }) { Icon(Icons.Filled.PictureInPictureAlt, "Abrir miniplayer") }
                if (!locked) IconButton(onClick = { settingsOpen = true }) {
                    Icon(Icons.Filled.Settings, contentDescription = "Configurações do player")
                }
            },
        )
        if (chrome) OnlineVideoMetadataToggle(enabled = metadataEnabled) { enabled ->
            metadataEnabled = enabled
            metadataPreference.enabled = enabled
        }
        when {
            current != null -> {
                val display = if (!chrome) Modifier.fillMaxSize()
                    else Modifier.weight(1f).verticalScroll(rememberScrollState())
                Column(display) {
                    LocalVideoPlayer(
                        context = context,
                        current = current,
                        playlist = queue,
                        options = options,
                        gestures = gestures.copy(locked = locked, inPictureInPicture = inPip),
                        onLock = { locked = !locked },
                        playingUri = playingUri,
                        markerVersion = markerVersion,
                        playbackError = errorMessage,
                        fullscreen = fullscreen,
                        onFullscreenChange = { fullscreen = it },
                        onPlayingItem = { playingItem = it },
                        onPlayer = { activePlayer = it },
                        onVideoSurface = { activeSurface = it },
                        onSettings = { settingsOpen = true },
                        onPipError = { errorMessage = "O miniplayer não pôde ser aberto. Verifique se está permitido pelo Android." },
                        onViewed = { uri -> history.record(uri); historyVersion++ },
                        subtitles = subtitles,
                        onError = { errorMessage = it },
                    )
                    if (chrome) {
                        errorMessage?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            color = MaterialTheme.colorScheme.error) }
                        // Do not search on a best-effort label inferred from a raw URI.
                        val metadataVideo = catalog.firstOrNull { it.uri == playingUri } ?: current
                        VideoMetadataDetails(metadataVideo, metadataVideo.isEpisode,
                            enabled = metadataEnabled && catalog.any { it.uri == metadataVideo.uri })
                    }
                }
            }
            catalogLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            catalog.isEmpty() -> VexEmptyState(
                title = "Nenhum vídeo baixado",
                message = "Vídeos concluídos pelo ReiVex aparecem aqui. Downloads em andamento ficam fora da biblioteca.",
                modifier = Modifier.fillMaxSize().padding(24.dp),
            )
            selectedCollection != null -> {
                LazyColumn(
                    modifier = Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    episodes?.firstOrNull()?.let { sample ->
                        item(key = "metadata") { VideoMetadataDetails(sample, series = true, enabled = metadataEnabled) }
                    }
                    episodes.orEmpty().groupBy { it.season }.toList().sortedBy { it.first ?: -1 }
                        .forEach { (season, rows) ->
                            item(key = "season:$season") {
                                Text(
                                    season?.let { "Temporada $it" } ?: "Episódios",
                                    Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            items(rows, key = { it.uri.toString() }) { video ->
                                VideoRow(video) { selectedUri = video.uri.toString() }
                            }
                        }
                }
            }
            showHistory -> LazyColumn(
                modifier = Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(recent, key = { "full_history:" + it.uri }) { video ->
                    VideoRow(video) { selectedUri = video.uri.toString() }
                }
            }
            else -> LazyColumn(
                modifier = Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (recent.isNotEmpty()) {
                    item(key = "recent:title") {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("Vistos recentemente", Modifier.weight(1f),
                                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            TextButton(onClick = { showHistory = true }) { Text("Ver histórico") }
                        }
                    }
                    items(recent.take(5), key = { "recent:" + it.uri }) { video ->
                        VideoRow(video) { selectedUri = video.uri.toString() }
                    }
                }
                collections.forEach { (title, rows) ->
                    item(key = "collection:$title") {
                        VideoCollectionRow(rows.first().groupTitle, rows) {
                            if (rows.any { it.isEpisode } || rows.size > 1) selectedCollection = title
                            else selectedUri = rows.firstOrNull()?.uri?.toString()
                        }
                    }
                }
            }
        }
    }

    if (settingsOpen && !inPip && !locked) {
        VideoPlayerOptionsDialog(
            options = options,
            player = activePlayer,
            sleepDeadline = sleepDeadline,
            onSleepMinutes = { minutes -> sleepDeadline = if (minutes > 0) SystemClock.elapsedRealtime() + minutes * 60_000L else 0L },
            onChange = { next -> options = next; prefs.write(next) },
            onDismiss = { settingsOpen = false },
            extraPlaybackOptions = {
                val player = activePlayer
                val uri = playingUri
                if (player != null && uri != null) {
                    VideoEpisodeQueueAction(player, queue) { settingsOpen = false }
                    VideoMarkersAction(player, uri) { markerVersion++ }
                    VideoPlaybackInfoAction(player)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        VideoFrameSaveAction(activeSurface)
                        Text("Salvar cena", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                VideoGestureOptions(gestures) { next -> gestures = next; gesturePrefs.write(next) }
            },
            extraDisplayOptions = {
                if (pip?.supported == true) {
                    OptionToggle("Abrir miniplayer automaticamente ao sair", options.autoPip) { enabled ->
                        options = options.copy(autoPip = enabled)
                        prefs.write(options)
                    }
                }
            },
        )
    }
}

@Composable
private fun VideoCollectionRow(title: String, videos: List<LocalVideo>, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).clickable(onClick = onClick),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            LocalVideoPreview(videos.firstOrNull(), Modifier.size(width = 72.dp, height = 44.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val count = videos.count { it.isEpisode }
                Text(if (count > 0) "${videos.mapNotNull { it.season }.distinct().size} temporadas · $count episódios" else "Vídeo",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Filled.PlayArrow, contentDescription = "Abrir $title")
        }
    }
}

@Composable
private fun VideoRow(video: LocalVideo, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).clickable(onClick = onClick),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.small,
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            LocalVideoPreview(video, Modifier.size(width = 64.dp, height = 40.dp))
            Column(Modifier.weight(1f)) {
                Text(if (video.episode != null) "Episódio ${video.episode?.let(::formatEpisode)}" else video.displayName,
                    style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(video.season?.let { "Temporada $it" }, video.sizeBytes?.let(::formatBytes)).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Filled.PlayArrow, contentDescription = "Reproduzir ${video.displayName}")
        }
    }
}

@Composable
private fun LocalVideoPlayer(
    context: Context,
    current: LocalVideo,
    playlist: List<LocalVideo>,
    options: VideoPlaybackOptions,
    gestures: PlayerGestureSettings,
    onLock: () -> Unit,
    playingUri: Uri?,
    markerVersion: Int,
    playbackError: String?,
    fullscreen: Boolean,
    onFullscreenChange: (Boolean) -> Unit,
    onPlayingItem: (MediaItem?) -> Unit,
    onPlayer: (Player?) -> Unit,
    onVideoSurface: (View?) -> Unit,
    onSettings: () -> Unit,
    onPipError: () -> Unit,
    onViewed: (Uri) -> Unit,
    subtitles: Map<Uri, List<MediaItem.SubtitleConfiguration>>,
    onError: (String) -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val pip = LocalVideoPip.current
    val inPip = pip?.inPip == true
    ApplyLocalVideoWindow(fullscreen, inPip, options.rotationMode)
    DisposableEffect(pip, fullscreen) {
        pip?.setFullscreenMode(fullscreen)
        onDispose { pip?.setFullscreenMode(false) }
    }
    val currentState = rememberUpdatedState(current)
    val viewedCallback = rememberUpdatedState(onViewed)
    val errorCallback = rememberUpdatedState(onError)
    val playingItemCallback = rememberUpdatedState(onPlayingItem)
    val allowedUrls = remember(context) { AtomicReference<Set<Uri>>(emptySet()) }
    val player = remember(context) {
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
            .setMediaSourceFactory(DefaultMediaSourceFactory(restrictedSources))
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .build().apply {
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    errorCallback.value("Não foi possível reproduzir este arquivo neste dispositivo.")
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    playingItemCallback.value(mediaItem)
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
    val playlistAllowlist = remember(playlist, subtitles) { localVideoAllowlist(playlist, subtitles, null) }
    SideEffect {
        val nextAllowed = playlistAllowlist + localVideoAllowlist(emptyList(), emptyMap(), player.currentMediaItem)
        if (allowedUrls.get() != nextAllowed) allowedUrls.set(nextAllowed)
    }
    BindLocalVideoSession(player, showNotification = options.mediaNotification)
    var position by remember(player) { mutableLongStateOf(0L) }
    var duration by remember(player) { mutableLongStateOf(0L) }
    val progress = remember(context) { VideoPlayerPreferences(context) }
    val lastRequestedUri = remember(player) { mutableStateOf(current.uri.toString()) }
    LaunchedEffect(player, current.uri, playlist, subtitles) {
        val localPlaylist = playlist.filter { LocalVideoCatalog.isLocalReadableUri(it.uri) }
        val mediaItems = localPlaylist.map { video ->
            MediaItem.Builder().setUri(video.uri)
                .setMimeType(video.mimeType?.substringBefore(';')?.takeIf { it.startsWith("video/") })
                .setMediaMetadata(MediaMetadata.Builder().setTitle(video.displayName).build())
                .setSubtitleConfigurations(subtitles[video.uri].orEmpty()
                    .filter { LocalVideoCatalog.isLocalReadableUri(it.uri) })
                .build()
        }
        val selectedUri = current.uri.toString()
        val selectionChanged = lastRequestedUri.value != selectedUri
        val initial = player.mediaItemCount == 0
        val activeItem = player.currentMediaItem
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
        if (replacement != null) {
            allowedUrls.set(localVideoAllowlist(localPlaylist, subtitles, activeItem))
            player.setMediaItems(mediaItems, replacement.mediaItemIndex, replacement.positionMs)
            player.prepare()
            player.playWhenReady = replacement.playWhenReady
        }
        lastRequestedUri.value = selectedUri
    }
    LaunchedEffect(player) {
        val recorded = HashSet<Uri>()
        var lastActiveUri: Uri? = null
        var playedTicks = 0
        var checkpoint = SystemClock.elapsedRealtime()
        while (isActive) {
            position = player.currentPosition.coerceAtLeast(0L)
            duration = player.duration.takeIf { it > 0L } ?: 0L
            val activeUri = player.currentMediaItem?.localConfiguration?.uri
            if (lastActiveUri != activeUri) {
                lastActiveUri = activeUri
                playedTicks = 0
            }
            if (player.isPlaying && ++playedTicks >= 5) {
                activeUri?.takeIf(LocalVideoCatalog::isLocalReadableUri)
                    ?.takeIf { recorded.add(it) }?.let(viewedCallback.value)
                val now = SystemClock.elapsedRealtime()
                if (activeUri != null && now - checkpoint >= 15_000L && position > 0L) {
                    checkpoint = now
                    progress.savePosition(activeUri, position)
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
        val videoUri = player.currentMediaItem?.localConfiguration?.uri ?: currentState.value.uri
        if (!LocalVideoCatalog.isLocalReadableUri(videoUri)) return
        val total = player.duration
        val played = player.currentPosition
        if (total > 0 && played >= total - 5_000) progress.clearPosition(videoUri)
        else if (played > 0) progress.savePosition(videoUri, played)
    }
    LaunchedEffect(player, pip, options.autoPip) { pip?.bind(player, autoEnter = options.autoPip) }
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
    val markerStore = remember(context) { VideoBookmarkStore(context) }
    val ranges = remember(markerStore, playingUri, markerVersion) {
        playingUri?.let { uri ->
            VideoMarkerKind.entries.mapNotNull { kind -> markerStore.range(uri, kind)?.let { kind to it } }
        }.orEmpty()
    }
    val skip = ranges.firstOrNull { (_, segment) -> position in segment && (duration <= 0L || segment.endMs <= duration) }
    var showControls by remember(player) { mutableStateOf(false) }
    var feedback by remember(player) { mutableStateOf<String?>(null) }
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
                feedback = formatPlayerTime(target)
            }
        },
        onApplySpeed = { value -> currentPlayer.value.setPlaybackSpeed(value); feedback = "${value}×" },
        onRestoreSpeed = { value -> currentPlayer.value.setPlaybackSpeed(value); feedback = null },
        onFeedback = { value -> feedback = value },
        onTap = {},
    )
    Box(
        modifier = if (fullscreen || inPip) Modifier.fillMaxSize()
            else Modifier.fillMaxWidth().heightIn(max = 520.dp).aspectRatio(16f / 9f),
    ) {
        AndroidView(
            modifier = Modifier.matchParentSize(),
            factory = { viewContext ->
                VideoGesturePlayerView(viewContext, player = { currentPlayer.value }, settings = { currentGestures.value },
                    callbacks = gestureCallbacks).apply {
                    this.player = player
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    setShowSubtitleButton(true)
                    setShowNextButton(playlist.size > 1)
                    setShowPreviousButton(playlist.size > 1)
                    setFullscreenButtonClickListener { onFullscreenChange(it) }
                    setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
                        showControls = visibility == android.view.View.VISIBLE
                    })
                }
            },
            update = { view ->
                view.player = player
                pip?.setSourceView(view)
                onVideoSurface(view.videoSurfaceView)
                view.useController = !inPip && !gestures.locked
                view.resizeMode = options.resizeMode
                view.controllerShowTimeoutMs = options.controlsSeconds * 1_000
                view.keepScreenOn = options.keepScreenOn
                view.subtitleView?.apply {
                    setUserDefaultStyle()
                    setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * options.captionScale)
                    setBottomPaddingFraction(options.captionPaddingPercent / 100f)
                    setApplyEmbeddedStyles(options.embeddedStyle)
                    setApplyEmbeddedFontSizes(options.embeddedStyle)
                }
                view.setFullscreenButtonState(fullscreen)
            },
            onRelease = { pip?.setSourceView(null); it.player = null; it.keepScreenOn = false },
        )
        if (!inPip && (showControls || gestures.locked)) Surface(Modifier.align(Alignment.TopEnd).padding(8.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f), shape = MaterialTheme.shapes.large) {
            Row {
                IconButton(onClick = onLock) {
                    Icon(if (gestures.locked) Icons.Filled.Lock else Icons.Filled.LockOpen,
                        if (gestures.locked) "Desbloquear controles" else "Bloquear controles")
                }
                if (fullscreen && !gestures.locked && pip?.supported == true) IconButton(onClick = { if (!pip.enter()) onPipError() }) {
                    Icon(Icons.Filled.PictureInPictureAlt, "Abrir miniplayer")
                }
                if (fullscreen && !gestures.locked) IconButton(onClick = onSettings) {
                    Icon(Icons.Filled.Settings, "Configurações do player")
                }
            }
        }
        if (!inPip && !gestures.locked && skip != null && player.isCurrentMediaItemSeekable) {
            Surface(Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = if (showControls) 72.dp else 12.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f), shape = MaterialTheme.shapes.large) {
                TextButton(onClick = { player.seekTo(skip.second.endMs) }) { Text(skip.first.skipLabel) }
            }
        }
        if (!inPip) (if (fullscreen) playbackError ?: feedback else feedback)?.let { message -> Surface(
            Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
            shape = MaterialTheme.shapes.large,
        ) { Text(message, Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) } }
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
