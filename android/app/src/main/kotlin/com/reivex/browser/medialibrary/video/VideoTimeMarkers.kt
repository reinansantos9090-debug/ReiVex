package com.reivex.browser.medialibrary.video

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import com.reivex.browser.medialibrary.video.player.PlayerLocalMetadataStore
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

internal data class VideoBookmark(val positionMs: Long, val title: String)
internal data class VideoMarkerRange(val startMs: Long, val endMs: Long) {
    init { require(startMs >= 0L && endMs > startMs) }
    operator fun contains(positionMs: Long): Boolean = positionMs >= startMs && positionMs < endMs
}
internal enum class VideoMarkerKind(val label: String, val skipLabel: String) {
    OPENING("Abertura", "Pular abertura"), ENDING("Encerramento", "Pular encerramento"),
}

internal fun parseVideoMarkerTime(raw: String): Long? {
    val parts = raw.trim().split(':')
    if (parts.size !in 1..3 || parts.any { it.isEmpty() || it.length > 6 || !it.all(Char::isDigit) }) return null
    val values = parts.map { it.toLongOrNull() ?: return null }
    if (values.drop(1).any { it >= 60 }) return null
    return values.fold(0L) { value, n -> value * 60 + n }.takeIf { it <= 360_000L }?.times(1_000L)
}

internal class VideoBookmarkStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("reivex.media.video.markers.v1", Context.MODE_PRIVATE)

    fun read(uri: Uri): List<VideoBookmark> {
        val array = stored(uri).optJSONArray("marks") ?: return emptyList()
        return (0 until minOf(array.length(), MAX_ITEMS)).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val position = item.optLong("position", -1).takeIf { it >= 0L } ?: return@mapNotNull null
            VideoBookmark(position, item.optString("title").filterNot(Char::isISOControl).take(MAX_LABEL))
        }.sortedBy { it.positionMs }
    }

    fun save(uri: Uri, marks: List<VideoBookmark>) = change(uri) { item ->
        if (marks.isEmpty()) item.remove("marks")
        else {
            val array = JSONArray()
            marks.asSequence().filter { it.positionMs >= 0 }.distinctBy { it.positionMs }.take(MAX_ITEMS).forEach {
                array.put(JSONObject().put("position", it.positionMs).put("title",
                    it.title.filterNot(Char::isISOControl).trim().take(MAX_LABEL)))
            }
            item.put("marks", array)
        }
    }

    fun range(uri: Uri, kind: VideoMarkerKind): VideoMarkerRange? {
        val data = stored(uri).optJSONObject(kind.name) ?: return null
        return runCatching { VideoMarkerRange(data.getLong("start"), data.getLong("end")) }.getOrNull()
    }

    fun saveRange(uri: Uri, kind: VideoMarkerKind, range: VideoMarkerRange?) = change(uri) { item ->
        if (range == null) item.remove(kind.name)
        else item.put(kind.name, JSONObject().put("start", range.startMs).put("end", range.endMs))
    }

    fun migrateUri(oldUri: Uri, newUri: Uri) {
        if (!LocalVideoCatalog.isLocalReadableUri(oldUri) || !LocalVideoCatalog.isLocalReadableUri(newUri)) return
        val old = key(oldUri)
        val target = key(newUri)
        if (old == target) return
        synchronized(lock) {
            val raw = prefs.getString(old, null) ?: return
            if (!prefs.contains(target)) {
                prefs.edit().putString(target, raw).remove(old).apply()
            }
        }
    }

    private fun stored(uri: Uri): JSONObject {
        if (!LocalVideoCatalog.isLocalReadableUri(uri)) return JSONObject()
        return runCatching { JSONObject(prefs.getString(key(uri), "{}") ?: "{}") }.getOrDefault(JSONObject())
    }

    private fun change(uri: Uri, edit: (JSONObject) -> Unit) {
        if (!LocalVideoCatalog.isLocalReadableUri(uri)) return
        val itemKey = key(uri)
        synchronized(lock) {
            val item = stored(uri).apply { remove("modified") }
            edit(item)
            val editor = prefs.edit()
            if (item.length() == 0) editor.remove(itemKey)
            else {
                if (!prefs.contains(itemKey) && prefs.all.size >= MAX_VIDEOS) {
                    prefs.all.entries.sortedBy { (_, data) -> runCatching { JSONObject(data as String).optLong("modified") }.getOrDefault(0) }
                        .take(prefs.all.size - MAX_VIDEOS + 1).forEach { editor.remove(it.key) }
                }
                editor.putString(itemKey, item.put("modified", System.currentTimeMillis()).toString())
            }
            editor.apply()
        }
    }

    private fun key(uri: Uri): String = MessageDigest.getInstance("SHA-256")
        .digest(uri.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    companion object {
        private val lock = Any()
        internal const val MAX_ITEMS = 24
        internal const val MAX_LABEL = 80
        private const val MAX_VIDEOS = 100
    }
}

@Composable
internal fun VideoMarkersAction(
    player: Player,
    uri: Uri,
    onChanged: () -> Unit,
    openSignal: Int = 0,
    showButton: Boolean = true,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val store = remember(context) { VideoBookmarkStore(context) }
    val annotationStore = remember(context) { PlayerLocalMetadataStore(context) }
    var open by remember(uri) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(openSignal) { if (openSignal > 0) open = true }
    if (open) {
        var marks by remember(uri) { mutableStateOf(store.read(uri)) }
        var name by remember(uri) { mutableStateOf("") }
        var annotations by remember(uri) { mutableStateOf(annotationStore.get(uri.toString())) }
        var noteText by remember(uri) { mutableStateOf("") }
        var currentMoment by remember(uri) { mutableLongStateOf(player.currentPosition.coerceAtLeast(0)) }
        androidx.compose.runtime.LaunchedEffect(player, open) {
            while (open) {
                currentMoment = player.currentPosition.coerceAtLeast(0)
                delay(500)
            }
        }
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("Marcadores do vídeo") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    OutlinedTextField(value = name, onValueChange = { name = it.take(VideoBookmarkStore.MAX_LABEL) },
                        label = { Text("Nome opcional") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    TextButton(
                        onClick = {
                            val position = player.currentPosition.coerceAtLeast(0)
                            val mark = VideoBookmark(position, name.trim())
                            marks = (marks.filterNot { it.positionMs == position } + mark).sortedBy { it.positionMs }
                            store.save(uri, marks)
                            name = ""
                        },
                        enabled = marks.size < VideoBookmarkStore.MAX_ITEMS || marks.any { it.positionMs == currentMoment },
                    ) { Text("Salvar ponto em ${formatPlayerTime(currentMoment)}") }
                    VideoMarkerKind.entries.forEach { kind ->
                        VideoMarkerEditor(player, uri, kind, store, onChanged)
                    }
                    marks.forEach { mark ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = {
                                if (player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) player.seekTo(mark.positionMs)
                                open = false
                            }, modifier = Modifier.weight(1f)) {
                                Text(listOf(formatPlayerTime(mark.positionMs), mark.title).filter { it.isNotBlank() }.joinToString(" · "))
                            }
                            TextButton(onClick = {
                                marks = marks.filterNot { it == mark }
                                store.save(uri, marks)
                            }) { Text("Remover") }
                        }
                    }
                    HorizontalMarkerDivider()
                    Text("Anotações com horário")
                    OutlinedTextField(
                        value = noteText,
                        onValueChange = { noteText = it.take(500) },
                        label = { Text("Anotação") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(
                        onClick = {
                            annotations = annotationStore.addNote(uri.toString(), player.currentPosition, noteText)
                            noteText = ""
                        },
                        enabled = noteText.isNotBlank(),
                    ) { Text("Anotar em ${formatPlayerTime(currentMoment)}") }
                    annotations.notes.forEach { annotation ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = {
                                if (player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) {
                                    player.seekTo(annotation.timestampMs)
                                }
                                open = false
                            }, modifier = Modifier.weight(1f)) {
                                Text("${formatPlayerTime(annotation.timestampMs)} · ${annotation.text}")
                            }
                            TextButton(onClick = {
                                annotations = annotationStore.deleteNote(uri.toString(), annotation.id)
                            }) { Text("Remover") }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Concluído") } },
        )
    }
    if (showButton) TextButton(onClick = { open = true }) { Text("Marcadores") }
}

@Composable
private fun HorizontalMarkerDivider() {
    androidx.compose.material3.HorizontalDivider(Modifier.fillMaxWidth().padding(vertical = 8.dp))
}


@Composable
private fun VideoMarkerEditor(
    player: Player, uri: Uri, kind: VideoMarkerKind, store: VideoBookmarkStore, changed: () -> Unit,
) {
    val range = remember(uri, kind) { store.range(uri, kind) }
    var start by remember(uri, kind) { mutableStateOf(range?.let { formatPlayerTime(it.startMs) }.orEmpty()) }
    var end by remember(uri, kind) { mutableStateOf(range?.let { formatPlayerTime(it.endMs) }.orEmpty()) }
    var note by remember(uri, kind) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth()) {
        Text(kind.label)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(start, { start = it.take(14); note = null }, Modifier.weight(1f), label = { Text("Início") }, singleLine = true)
            OutlinedTextField(end, { end = it.take(14); note = null }, Modifier.weight(1f), label = { Text("Fim") }, singleLine = true)
        }
        Row {
            TextButton(onClick = {
                start = formatPlayerTime(player.currentPosition)
                note = null
            }) { Text("Marcar início aqui") }
            TextButton(onClick = {
                end = formatPlayerTime(player.currentPosition)
                note = null
            }) { Text("Marcar fim aqui") }
        }
        Row {
            TextButton(onClick = {
                val first = parseVideoMarkerTime(start)
                val last = parseVideoMarkerTime(end)
                if (first == null || last == null || first >= last || (player.duration > 0 && last > player.duration)) {
                    note = "Confira o intervalo e a duração do vídeo."
                } else {
                    store.saveRange(uri, kind, VideoMarkerRange(first, last))
                    changed()
                    note = "Intervalo salvo."
                }
            }) { Text("Salvar intervalo") }
            TextButton(onClick = {
                store.saveRange(uri, kind, null)
                changed()
                start = ""; end = ""; note = null
            }) { Text("Limpar") }
        }
        note?.let { Text(it) }
    }
}
