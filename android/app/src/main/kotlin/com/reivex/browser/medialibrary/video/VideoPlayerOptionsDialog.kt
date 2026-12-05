package com.reivex.browser.medialibrary.video

import android.net.Uri
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import com.reivex.browser.ui.components.VexToggle
import kotlinx.coroutines.delay
import java.util.Locale

private enum class PlayerOptionsPage(val label: String) { PLAYBACK("Reprodução"), SOUND("Áudio e legendas"), DISPLAY("Tela") }
private val timerChoices = listOf(0, 15, 30, 45, 60, 90)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoPlayerOptionsDialog(
    options: VideoPlaybackOptions,
    player: Player?,
    sleepDeadline: Long,
    onSleepMinutes: (Int) -> Unit,
    onChange: (VideoPlaybackOptions) -> Unit,
    onDismiss: () -> Unit,
    startWithTracks: Boolean = false,
    onRestarted: (Uri?) -> Unit = {},
    extraPlaybackOptions: @Composable () -> Unit = {},
    extraDisplayOptions: @Composable () -> Unit = {},
) {
    var page by rememberSaveable(startWithTracks) {
        mutableStateOf(if (startWithTracks) PlayerOptionsPage.SOUND else PlayerOptionsPage.PLAYBACK)
    }
    var trackView by remember { mutableIntStateOf(C.TRACK_TYPE_UNKNOWN) }
    var customTimer by rememberSaveable { mutableStateOf(false) }
    var customMinutes by rememberSaveable { mutableStateOf("") }
    var remaining by remember(sleepDeadline) { mutableLongStateOf(remainingVideoSleepMs(sleepDeadline)) }
    LaunchedEffect(sleepDeadline) {
        while (remaining > 0L) {
            delay(1_000)
            remaining = remainingVideoSleepMs(sleepDeadline)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Configurações do player") },
        text = {
            Column(Modifier.heightIn(max = 510.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PlayerOptionsPage.entries.forEach { candidate ->
                        FilterChip(selected = page == candidate, onClick = { page = candidate }, label = { Text(candidate.label) })
                    }
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (page) {
                        PlayerOptionsPage.PLAYBACK -> {
                            OptionToggle("Reproduzir o próximo episódio", options.autoplay) { onChange(options.copy(autoplay = it)) }
                            OptionToggle("Retomar do último ponto", options.resume) { onChange(options.copy(resume = it)) }
                            OptionToggle("Controles do vídeo nas notificações", options.mediaNotification) {
                                onChange(options.copy(mediaNotification = it))
                            }
                            OptionChoices("Velocidade", options.speed, allowedSpeeds, { "${it.toString().trimEnd('0').trimEnd('.')}×" }) {
                                onChange(options.copy(speed = it))
                            }
                            OptionChoices("Avançar ou voltar", options.seekSeconds, allowedSeek, { "$it s" }) { onChange(options.copy(seekSeconds = it)) }
                            if (player != null) {
                                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                                TextButton(
                                    onClick = {
                                        val activeUri = player.currentMediaItem?.localConfiguration?.uri
                                        player.seekTo(0L)
                                        onRestarted(activeUri)
                                        onDismiss()
                                    },
                                    enabled = player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM),
                                ) { Text("Reiniciar vídeo") }
                                OptionChoices(
                                    title = if (remaining > 0L) "Temporizador: ${formatPlayerTime(remaining)}" else "Temporizador",
                                    selected = if (remaining == 0L) 0 else (remaining / 60_000f + 0.99f).toInt(),
                                    values = timerChoices,
                                    label = { if (it == 0) "Desligado" else "$it min" },
                                    onSelect = onSleepMinutes,
                                )
                                TextButton(onClick = {
                                    customMinutes = ((remaining + 59_999L) / 60_000L).takeIf { it > 0 }?.toString().orEmpty()
                                    customTimer = true
                                }) { Text("Personalizar temporizador") }
                            }
                            extraPlaybackOptions()
                        }
                        PlayerOptionsPage.SOUND -> {
                            if (player != null) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { trackView = C.TRACK_TYPE_AUDIO }) { Text("Faixa de áudio") }
                                    TextButton(onClick = { trackView = C.TRACK_TYPE_TEXT }) { Text("Faixa de legendas") }
                                }
                            }
                            LanguageChoices("Idioma preferido do áudio", options.preferredAudio) { onChange(options.copy(preferredAudio = it)) }
                            OptionChoices("Legendas", options.captions, VideoCaptionMode.entries, { it.label }) { onChange(options.copy(captions = it)) }
                            LanguageChoices("Idioma preferido da legenda", options.preferredText) { onChange(options.copy(preferredText = it)) }
                            OptionChoices("Tamanho das legendas", options.captionScale, allowedScale, { "${(it * 100).toInt()}%" }) {
                                onChange(options.copy(captionScale = it))
                            }
                            OptionChoices("Margem inferior das legendas", options.captionPaddingPercent, allowedPadding, { "$it%" }) {
                                onChange(options.copy(captionPaddingPercent = it))
                            }
                            OptionToggle("Preservar estilo original da legenda", options.embeddedStyle) { onChange(options.copy(embeddedStyle = it)) }
                            OptionChoices("Preferir até este número de canais", options.maxAudioChannels, allowedChannels, { if (it == 0) "Automático" else it.toString() }) {
                                onChange(options.copy(maxAudioChannels = it))
                            }
                        }
                        PlayerOptionsPage.DISPLAY -> {
                            OptionChoices("Enquadramento", options.resizeMode, allowedResize.map { it.first },
                                { value -> allowedResize.first { it.first == value }.second }) { onChange(options.copy(resizeMode = it)) }
                            OptionChoices("Ocultar controles após", options.controlsSeconds, allowedControllerTimers, { if (it == 0) "Nunca" else "$it s" }) {
                                onChange(options.copy(controlsSeconds = it))
                            }
                            OptionChoices("Preferir resolução até", options.maxResolution, allowedResolutions, { if (it == 0) "Automática" else "${it}p" }) {
                                onChange(options.copy(maxResolution = it))
                            }
                            OptionChoices("Preferir taxa de quadros até", options.maxFps, allowedFps, { if (it == 0) "Automática" else "$it fps" }) {
                                onChange(options.copy(maxFps = it))
                            }
                            OptionChoices("Orientação em tela cheia", options.rotationMode, allowedRotations.map { it.first },
                                { value -> allowedRotations.first { it.first == value }.second }) { onChange(options.copy(rotationMode = it)) }
                            OptionChoices("Modo imersivo", options.immersiveMode, allowedImmersive.map { it.first },
                                { mode -> allowedImmersive.first { it.first == mode }.second }) { onChange(options.copy(immersiveMode = it)) }
                            OptionToggle("Bloqueio dos controles ao abrir", options.lockOnOpen) { onChange(options.copy(lockOnOpen = it)) }
                            OptionToggle("Picture-in-Picture", options.pipEnabled) { onChange(options.copy(pipEnabled = it)) }
                            OptionToggle("Manter a tela ligada", options.keepScreenOn) { onChange(options.copy(keepScreenOn = it)) }
                            extraDisplayOptions()
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Concluído") } },
    )
    if (customTimer && player != null) {
        val minutes = customMinutes.toIntOrNull()?.takeIf { it in 1..600 }
        AlertDialog(
            onDismissRequest = { customTimer = false },
            title = { Text("Temporizador personalizado") },
            text = { OutlinedTextField(customMinutes, { customMinutes = it.filter { c -> c in '0'..'9' }.take(3) },
                label = { Text("Minutos (1 a 600)") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)) },
            confirmButton = { TextButton(enabled = minutes != null, onClick = {
                minutes?.let(onSleepMinutes)
                customTimer = false
            }) { Text("Iniciar") } },
            dismissButton = { TextButton(onClick = { customTimer = false }) { Text("Cancelar") } },
        )
    }
    if (trackView != C.TRACK_TYPE_UNKNOWN && player != null) {
        ActualTrackDialog(player, trackView, options) { trackView = C.TRACK_TYPE_UNKNOWN }
    }
}

@Composable
internal fun OptionToggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        VexToggle(checked = value, onCheckedChange = onChange)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> OptionChoices(title: String, selected: T, values: List<T>, label: (T) -> String, onSelect: (T) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            values.forEach { option ->
                FilterChip(
                    selected = option == selected, onClick = { onSelect(option) },
                    label = { Text(label(option)) },
                )
            }
        }
    }
}

@Composable
private fun LanguageChoices(title: String, selected: String, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = languageOptions.firstOrNull { it.first == selected }?.second ?: languageOptions.first().second
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { open = true }) { Text(label) }
    }
    if (open) AlertDialog(
        title = { Text(title) },
        onDismissRequest = { open = false },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                languageOptions.forEach { (code, name) ->
                    TextButton(onClick = { onChange(code); open = false }) {
                        Text(if (code == selected) "✓ $name" else name)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Voltar") } },
    )
}

@Composable
private fun ActualTrackDialog(player: Player, type: Int, options: VideoPlaybackOptions, onDismiss: () -> Unit) {
    var tracks by remember(player) { mutableStateOf(player.currentTracks) }
    var params by remember(player) { mutableStateOf(player.trackSelectionParameters) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onTracksChanged(value: Tracks) { tracks = value }
            override fun onTrackSelectionParametersChanged(trackSelectionParameters: TrackSelectionParameters) {
                params = trackSelectionParameters
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    val groups = tracks.groups.filter { it.type == type }
    val manual = params.overrides.values.any { it.type == type }
    val disabled = type in params.disabledTrackTypes
    fun applyOverride(group: Tracks.Group, index: Int) {
        if (!player.isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)) return
        player.trackSelectionParameters = params.buildUpon()
            .setTrackTypeDisabled(type, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
            .build()
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (type == C.TRACK_TYPE_AUDIO) "Faixa de áudio" else "Faixa de legendas") },
        text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                TextButton(onClick = {
                    player.trackSelectionParameters = params.buildUpon()
                        .clearOverridesOfType(type)
                        .setTrackTypeDisabled(type, type == C.TRACK_TYPE_TEXT && options.captions == VideoCaptionMode.OFF)
                        .build()
                    onDismiss()
                }) { Text(if (!disabled && !manual) "✓ Automática" else "Automática") }
                if (type == C.TRACK_TYPE_TEXT) TextButton(onClick = {
                    player.trackSelectionParameters = params.buildUpon()
                        .clearOverridesOfType(type).setTrackTypeDisabled(type, true).build()
                    onDismiss()
                }) { Text(if (disabled) "✓ Sem legendas" else "Sem legendas") }
                var number = 0
                groups.forEach { group ->
                    repeat(group.length) { index ->
                        val format = group.getTrackFormat(index)
                        val label = trackLabel(format, ++number)
                        TextButton(onClick = { applyOverride(group, index) }, enabled = group.isTrackSupported(index)) {
                            Text(if (group.isTrackSelected(index)) "✓ $label" else label)
                        }
                    }
                }
                if (number == 0) Text("Nenhuma faixa desse tipo no arquivo atual.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Voltar") } },
    )
}

private fun trackLabel(format: Format, number: Int): String {
    val language = format.language?.takeUnless { it == "und" }?.let { value ->
        Locale.forLanguageTag(value).getDisplayName(Locale.forLanguageTag("pt-BR")).ifBlank { value }
    }
    return listOfNotNull(
        format.label?.ifBlank { null },
        language,
        format.channelCount.takeIf { it > 0 }?.let { if (it == 1) "1 canal" else "$it canais" },
        format.sampleMimeType?.substringAfterLast('/')?.uppercase(Locale.ROOT),
    ).distinct().joinToString(" · ").ifBlank { "Faixa $number" }
}

internal fun remainingVideoSleepMs(deadline: Long, now: Long = SystemClock.elapsedRealtime()): Long =
    if (deadline > now) deadline - now else 0L

internal fun formatPlayerTime(milliseconds: Long): String {
    val seconds = (milliseconds / 1_000).coerceAtLeast(0)
    val hours = seconds / 3_600
    return if (hours > 0) "%d:%02d:%02d".format(hours, seconds % 3_600 / 60, seconds % 60)
    else "%d:%02d".format(seconds / 60, seconds % 60)
}

@Composable
internal fun VideoEpisodeQueueAction(
    player: Player,
    queue: List<LocalVideo>,
    onSelect: () -> Unit,
    openSignal: Int = 0,
    showButton: Boolean = true,
) {
    if (queue.size < 2) return
    var open by remember(player, queue) { mutableStateOf(false) }
    LaunchedEffect(openSignal) { if (openSignal > 0) open = true }
    if (showButton) TextButton(onClick = { open = true }) { Text("Fila de episódios") }
    if (open) {
        var index by remember(player) { mutableIntStateOf(player.currentMediaItemIndex) }
        DisposableEffect(player) {
            val listener = object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                    index = player.currentMediaItemIndex
                }
            }
            player.addListener(listener)
            onDispose { player.removeListener(listener) }
        }
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("Fila de episódios") },
            text = {
                androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 410.dp)) {
                    items(queue.size) { row ->
                        val entry = queue[row]
                        TextButton(onClick = {
                            player.seekTo(row, C.TIME_UNSET)
                            player.play()
                            open = false
                            onSelect()
                        }, modifier = Modifier.fillMaxWidth(),
                            enabled = player.isCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM)) {
                            Text(if (row == index) "✓ " + entry.displayName else entry.displayName)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Concluído") } },
        )
    }
}

@Composable
internal fun VideoPlaybackInfoAction(player: Player, openSignal: Int = 0, showButton: Boolean = true) {
    var open by remember(player) { mutableStateOf(false) }
    LaunchedEffect(openSignal) { if (openSignal > 0) open = true }
    if (showButton) TextButton(onClick = { open = true }) { Text("Informações técnicas") }
    if (!open) return
    var tracks by remember(player) { mutableStateOf(player.currentTracks) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onTracksChanged(value: Tracks) { tracks = value }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Informações técnicas") },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Motor de reprodução: Media3 (ExoPlayer)")
                if (player.duration > 0L) Text("Duração: " + formatPlayerTime(player.duration))
                tracks.groups.forEach { group ->
                    for (index in 0 until group.length) {
                        if (!group.isTrackSelected(index)) continue
                        val format = group.getTrackFormat(index)
                        val kind = when (group.type) {
                            C.TRACK_TYPE_VIDEO -> "Vídeo"
                            C.TRACK_TYPE_AUDIO -> "Áudio"
                            C.TRACK_TYPE_TEXT -> "Legenda"
                            else -> continue
                        }
                        val facts = listOfNotNull(
                            format.codecs ?: format.sampleMimeType,
                            if (format.width > 0 && format.height > 0) format.width.toString() + " × " + format.height else null,
                            format.frameRate.takeIf { it > 0f }?.let { String.format(Locale.ROOT, "%.2f fps", it) },
                            format.channelCount.takeIf { it > 0 }?.let { it.toString() + " canais" },
                            format.language?.takeUnless { it == "und" },
                        ).joinToString(" · ")
                        if (facts.isNotBlank()) Text("$kind: $facts")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Concluído") } },
    )
}
