package com.reivex.browser.medialibrary.music

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.reivex.browser.ui.components.VexEmptyState
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.theme.ReiVexOriginalPlayerTheme
import com.reivex.browser.ui.components.VexAlertDialog
import kotlinx.coroutines.delay

private enum class MusicView(val label: String) {
    TRACKS("Faixas"), ARTISTS("Artistas"), ALBUMS("Álbuns"),
    FAVORITES("Favoritos"), PLAYLISTS("Playlists"), QUEUE("Fila de reprodução"),
}

@OptIn(ExperimentalMaterial3Api::class)
@UnstableApi
@Composable
internal fun MusicLibraryPane(selected: Uri?, files: List<Uri>, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { MusicLibraryStore(context) }
    var library by remember(store) { mutableStateOf(store.read()) }
    var tracks by remember { mutableStateOf<List<MusicTrack>?>(null) }
    var connection by remember { mutableStateOf<MediaController?>(null) }
    var connectionFailed by remember { mutableStateOf(false) }
    var playbackError by remember { mutableStateOf(false) }
    var eventVersion by remember { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var collection by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedStarted by rememberSaveable(selected) { mutableStateOf(false) }
    var view by rememberSaveable { mutableStateOf(MusicView.TRACKS) }
    var viewMenu by remember { mutableStateOf(false) }
    var repeatMenu by remember { mutableStateOf(false) }
    var presetMenu by remember { mutableStateOf(false) }
    var createPlaylist by remember { mutableStateOf(false) }
    var playlistName by rememberSaveable { mutableStateOf("") }
    var addTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var removeList by remember { mutableStateOf<LocalPlaylist?>(null) }
    val equalizer by MusicPlaybackService.equalizerStates.collectAsStateWithLifecycle()

    DisposableEffect(store) {
        val unsubscribe = store.observe { library = store.read() }
        library = store.read()
        onDispose(unsubscribe)
    }
    LaunchedEffect(context, files) { tracks = loadMusicTracks(context, files) }
    DisposableEffect(context) {
        val future = MediaController.Builder(context,
            SessionToken(context, ComponentName(context, MusicPlaybackService::class.java))).buildAsync()
        var open = true
        future.addListener({
            if (open) {
                connection = runCatching { future.get() }.getOrNull()
                connectionFailed = connection == null
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            open = false
            MediaController.releaseFuture(future)
        }
    }
    val player = connection
    DisposableEffect(player) {
        playbackError = player?.playerError != null
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                eventVersion++
                playbackError = player.playerError != null
            }
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }
    val all = tracks.orEmpty()
    val songMap = remember(all) { all.associateBy(MusicTrack::id) }
    val selectedList = library.playlists.firstOrNull { it.id == collection }
    val ordered = remember(all, view, collection, library, query) {
        val base = when (view) {
            MusicView.ARTISTS -> all.filter { it.artist == collection }
            MusicView.ALBUMS -> all.filter { albumKey(it) == collection }
            MusicView.FAVORITES -> all.filter { it.id in library.favorites }
            MusicView.PLAYLISTS -> selectedList?.tracks?.mapNotNull(songMap::get).orEmpty()
            MusicView.TRACKS, MusicView.QUEUE -> all
        }
        base.filter { it.matches(query) }
    }

    fun save(change: (MusicLibraryPreferences) -> MusicLibraryPreferences) {
        library = store.update(change)
    }
    fun actOnQueueItem(mediaId: String, shownIndex: Int, command: Int, action: MediaController.(Int) -> Unit) {
        val current = player ?: return
        if (!current.isCommandAvailable(Player.COMMAND_GET_TIMELINE) || !current.isCommandAvailable(command)) return
        val index = currentMusicQueueIndex(mediaId, shownIndex, current.mediaItemCount) {
            current.getMediaItemAt(it).mediaId
        } ?: return
        current.action(index)
    }
    fun start(track: MusicTrack, queue: List<MusicTrack>) {
        val actual = if (track in queue) queue else listOf(track)
        player?.apply {
            setMediaItems(actual.map(MusicTrack::mediaItem), actual.indexOf(track), 0L)
            prepare()
            play()
        }
    }
    LaunchedEffect(player, tracks, selected, selectedStarted) {
        if (player != null && selected != null && !selectedStarted) {
            val track = songMap[selected.toString()] ?: return@LaunchedEffect
            selectedStarted = true
            start(track, all)
        }
    }

    val queue = remember(player, eventVersion, view) {
        if (player == null || view != MusicView.QUEUE) emptyList() else List(player.mediaItemCount) { player.getMediaItemAt(it) }
    }

    val now = remember(player, eventVersion, songMap) { songMap[player?.currentMediaItem?.mediaId] }
    val currentMetadata = remember(player, eventVersion) { player?.mediaMetadata }
    val playing = remember(player, eventVersion) { player?.isPlaying == true }
    val shuffle = remember(player, eventVersion) { player?.shuffleModeEnabled == true }
    val repeatMode = remember(player, eventVersion) { player?.repeatMode ?: Player.REPEAT_MODE_OFF }
    val cover by key(now?.uri) {
        produceState<android.graphics.Bitmap?>(null) {
            now?.let { value = embeddedMusicCover(context, it.uri) }
        }
    }
    var position by remember { mutableLongStateOf(0) }
    var duration by remember { mutableLongStateOf(0) }
    LaunchedEffect(player, now) {
        position = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
        duration = player?.duration?.coerceAtLeast(0L) ?: 0L
        if (player != null) while (true) {
            delay(500)
            position = player.currentPosition.coerceAtLeast(0L)
            duration = player.duration.coerceAtLeast(0L)
        }
    }

    Column(Modifier.fillMaxSize()) {
        VexScreenHeader("Músicas", collection?.let { selectedList?.name ?: it.substringBefore('\u0000') }, onBack = onBack, actions = {
            Box {
                IconButton(onClick = { viewMenu = true }) { Icon(Icons.Filled.MoreVert, "Seções de músicas") }
                DropdownMenu(viewMenu, { viewMenu = false }) {
                    MusicView.entries.forEach { mode ->
                        DropdownMenuItem(text = { Text(mode.label) }, onClick = {
                            view = mode
                            collection = null
                            viewMenu = false
                        })
                    }
                    DropdownMenuItem(text = { Text("Nova playlist") }, onClick = {
                        createPlaylist = true
                        playlistName = ""
                        viewMenu = false
                    })
                    if (equalizer.presets.isNotEmpty()) DropdownMenuItem(text = { Text("Equalizador") }, onClick = {
                        viewMenu = false
                        presetMenu = true
                    })
                }
                DropdownMenu(presetMenu, { presetMenu = false }) {
                    DropdownMenuItem(text = { Text("Desligado") }, onClick = { MusicPlaybackService.setPreset(null); presetMenu = false })
                    equalizer.presets.forEachIndexed { index, preset ->
                        DropdownMenuItem(text = { Text(preset) },
                            leadingIcon = { if (equalizer.active == index) Icon(Icons.Filled.Check, "Selecionado") },
                            onClick = { MusicPlaybackService.setPreset(index); presetMenu = false })
                    }
                }
            }
        })
        if (connectionFailed) Text("Não foi possível conectar ao player.", Modifier.padding(horizontal = 16.dp))
        if (playbackError) Text("Não foi possível reproduzir esta faixa. Confira o arquivo e o formato.",
            Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
        if (now != null || currentMetadata?.title != null) {
            ReiVexOriginalPlayerTheme {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val art = cover
                    if (art != null) Image(art.asImageBitmap(), "Capa de álbum", Modifier.size(52.dp))
                    else Icon(Icons.Filled.Album, null, Modifier.size(44.dp))
                    Column(Modifier.weight(1f)) {
                        Text(now?.title ?: currentMetadata?.title?.toString().orEmpty(), style = MaterialTheme.typography.titleMedium)
                        Text(now?.artist ?: currentMetadata?.artist?.toString().orEmpty(), style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton(onClick = { player?.seekToPreviousMediaItem() }) { Icon(Icons.Filled.SkipPrevious, "Faixa anterior") }
                    IconButton(onClick = { if (playing) player?.pause() else player?.play() }) {
                        Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Pausar" else "Reproduzir")
                    }
                    IconButton(onClick = { player?.seekToNextMediaItem() }) { Icon(Icons.Filled.SkipNext, "Próxima faixa") }
                }
                if (duration > 0) Slider(
                    value = (position.toDouble() / duration).toFloat().coerceIn(0f, 1f),
                    onValueChange = { value -> player?.seekTo((duration * value).toLong()) },
                    modifier = Modifier.padding(horizontal = 18.dp),
                )
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { player?.shuffleModeEnabled = !shuffle }) {
                        Text(if (shuffle) "Aleatório ligado" else "Aleatório desligado")
                    }
                    Box {
                        TextButton(onClick = { repeatMenu = true }) {
                            Text(when (repeatMode) {
                                Player.REPEAT_MODE_ONE -> "Repetir faixa"
                                Player.REPEAT_MODE_ALL -> "Repetir fila"
                                else -> "Sem repetição"
                            })
                        }
                        DropdownMenu(repeatMenu, { repeatMenu = false }) {
                            listOf(Player.REPEAT_MODE_OFF to "Sem repetição", Player.REPEAT_MODE_ONE to "Repetir faixa",
                                Player.REPEAT_MODE_ALL to "Repetir fila").forEach { (mode, label) ->
                                DropdownMenuItem(text = { Text(label) }, onClick = { player?.repeatMode = mode; repeatMenu = false })
                            }
                        }
                    }
                }
            }
        }

        if (view != MusicView.QUEUE) OutlinedTextField(
            value = query, onValueChange = { query = it.take(160) }, label = { Text("Buscar em ${view.label.lowercase()}") },
            leadingIcon = { Icon(Icons.Filled.Search, null) }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
        if (tracks == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            if (view == MusicView.QUEUE) {
                items(queue.size) { index ->
                    val entry = queue[index]
                    ListItem(
                        headlineContent = { Text(entry.mediaMetadata.title?.toString().orEmpty().ifBlank { "Faixa" }) },
                        supportingContent = { Text(entry.mediaMetadata.artist?.toString().orEmpty()) },
                        leadingContent = { Icon(Icons.Filled.QueueMusic, null) },
                        trailingContent = { IconButton(onClick = {
                            actOnQueueItem(entry.mediaId, index, Player.COMMAND_CHANGE_MEDIA_ITEMS) { removeMediaItem(it) }
                        }) {
                            Icon(Icons.Filled.Close, "Remover faixa da fila")
                        } },
                        modifier = Modifier.clickable {
                            actOnQueueItem(entry.mediaId, index, Player.COMMAND_SEEK_TO_MEDIA_ITEM) {
                                seekToDefaultPosition(it)
                                if (isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) play()
                            }
                        },
                    )
                }
                if (queue.isEmpty()) item { VexEmptyState("Fila vazia", "Escolha uma faixa para começar.") }
            } else if (collection == null && view in setOf(MusicView.ARTISTS, MusicView.ALBUMS, MusicView.PLAYLISTS)) {
                val groups = when (view) {
                    MusicView.ARTISTS -> all.groupBy { it.artist }.map { (name, group) -> Triple(name, name, group.size) }
                    MusicView.ALBUMS -> all.groupBy(::albumKey).map { (id, group) ->
                        Triple(id, "${group.first().album} · ${group.first().artist}", group.size)
                    }
                    else -> library.playlists.map { Triple(it.id, it.name, it.tracks.count(songMap::containsKey)) }
                }.filter { it.second.contains(query.trim(), true) }.sortedBy { it.second.lowercase() }
                items(groups, key = { it.first }) { (id, name, count) ->
                    ListItem(
                        headlineContent = { Text(name) },
                        supportingContent = { Text(if (count == 1) "1 faixa" else "$count faixas") },
                        leadingContent = { Icon(if (view == MusicView.ALBUMS) Icons.Filled.Album else Icons.Filled.QueueMusic, null) },
                        trailingContent = { if (view == MusicView.PLAYLISTS) IconButton(onClick = {
                            removeList = library.playlists.firstOrNull { it.id == id }
                        }) { Icon(Icons.Filled.DeleteOutline, "Excluir playlist") } },
                        modifier = Modifier.clickable { collection = id; query = "" },
                    )
                }
                if (groups.isEmpty() && tracks != null) item { VexEmptyState("Nenhum resultado", "Tente outra busca ou veja suas faixas locais.") }
            } else {
                if (collection != null) item {
                    TextButton(onClick = { collection = null; query = "" }, modifier = Modifier.padding(horizontal = 16.dp)) {
                        Text("Ver ${view.label.lowercase()}")
                    }
                }
                items(ordered, key = MusicTrack::id) { track ->
                    val favorite = track.id in library.favorites
                    ListItem(
                        headlineContent = { Text(track.title) },
                        supportingContent = { Text("${track.artist} · ${track.album}") },
                        leadingContent = { Icon(Icons.Filled.MusicNote, null) },
                        trailingContent = {
                            Row {
                                IconButton(onClick = { save { it.setFavorite(track.id, !favorite) } }) {
                                    Icon(if (favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                                        if (favorite) "Remover dos favoritos" else "Salvar nos favoritos")
                                }
                                IconButton(onClick = {
                                    if (view == MusicView.PLAYLISTS && selectedList != null) save { it.remove(selectedList.id, track.id) }
                                    else addTrack = track
                                }) {
                                    val remove = view == MusicView.PLAYLISTS && selectedList != null
                                    Icon(if (remove) Icons.Filled.Remove else Icons.Filled.PlaylistAdd,
                                        if (remove) "Remover da playlist" else "Adicionar a playlist")
                                }
                            }
                        },
                        modifier = Modifier.clickable(enabled = player != null) { start(track, ordered) },
                    )
                }
                if (ordered.isEmpty() && tracks != null) item { VexEmptyState("Nenhuma faixa", "Baixe músicas ou tente outra busca.") }
            }
        }
    }
    if (createPlaylist) VexAlertDialog(
        onDismissRequest = { createPlaylist = false }, title = { Text("Nova playlist") },
        text = { OutlinedTextField(playlistName, { playlistName = it.take(80) }, label = { Text("Nome") }, singleLine = true) },
        confirmButton = { TextButton(onClick = { save { it.create(playlistName) }; createPlaylist = false },
            enabled = playlistName.isNotBlank()) { Text("Criar") } },
        dismissButton = { TextButton(onClick = { createPlaylist = false }) { Text("Cancelar") } },
    )
    addTrack?.let { track ->
        VexAlertDialog(onDismissRequest = { addTrack = null }, title = { Text("Adicionar “${track.title}”") },
            text = {
                LazyColumn(Modifier.heightIn(max = 220.dp)) {
                    items(library.playlists, key = LocalPlaylist::id) { list ->
                        TextButton(onClick = { save { it.add(list.id, track.id) }; addTrack = null }) { Text(list.name) }
                    }
                    if (library.playlists.isEmpty()) item { Text("Crie uma playlist primeiro.") }
                }
            },
            confirmButton = { TextButton(onClick = { addTrack = null; playlistName = ""; createPlaylist = true }) { Text("Nova playlist") } },
            dismissButton = { TextButton(onClick = { addTrack = null }) { Text("Voltar") } })
    }
    removeList?.let { target ->
        VexAlertDialog(onDismissRequest = { removeList = null }, title = { Text("Excluir playlist?") },
            text = { Text("A playlist “${target.name}” será excluída. As músicas serão mantidas.") },
            confirmButton = { TextButton(onClick = {
                save { state -> state.copy(playlists = state.playlists.filterNot { it.id == target.id }) }
                removeList = null
            }) { Text("Excluir playlist") } },
            dismissButton = { TextButton(onClick = { removeList = null }) { Text("Cancelar") } })
    }
}

// Separate compilations with the same album name by artist.
private fun albumKey(track: MusicTrack) = track.album + '\u0000' + track.artist
