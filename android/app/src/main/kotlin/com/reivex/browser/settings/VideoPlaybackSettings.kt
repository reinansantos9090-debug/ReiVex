package com.reivex.browser.settings

import com.reivex.browser.ui.components.VexAlertDialog
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cached
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import android.text.format.Formatter
import com.reivex.browser.medialibrary.video.OptionToggle
import com.reivex.browser.medialibrary.video.VideoLibraryImageCache
import com.reivex.browser.medialibrary.video.VideoLibraryPreferences
import com.reivex.browser.medialibrary.video.VideoLibrarySortOrder
import com.reivex.browser.medialibrary.video.VideoGestureOptions
import com.reivex.browser.medialibrary.video.VideoGesturePreferences
import com.reivex.browser.medialibrary.video.VideoPlayerOptionsDialog
import com.reivex.browser.medialibrary.video.VideoPlayerPreferences
import com.reivex.browser.medialibrary.video.VideoPlaybackOptions
import com.reivex.browser.medialibrary.video.PlayerGestureSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Same persisted settings as the in-player controls, reachable from the app's settings search. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoPlaybackSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val player = remember(context) { VideoPlayerPreferences(context) }
    val gestures = remember(context) { VideoGesturePreferences(context) }
    val library = remember(context) { VideoLibraryPreferences(context) }
    var options by remember(player) { mutableStateOf(player.read()) }
    var gestureOptions by remember(gestures) { mutableStateOf(gestures.read()) }
    var thumbnails by remember(library) { mutableStateOf(library.thumbnailsEnabled) }
    var sortOrder by remember(library) { mutableStateOf(library.defaultSortOrder) }
    var continueWatching by remember(library) { mutableStateOf(library.continueWatching()) }
    var cacheBytes by remember { mutableLongStateOf(0L) }
    var clearingCache by remember { mutableStateOf(false) }
    var clearedMessage by remember { mutableStateOf<String?>(null) }
    var editor by rememberSaveable { mutableStateOf(false) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(context) {
        cacheBytes = VideoLibraryImageCache.sizeBytes()
    }

    SettingsNavLayout("Player de vídeo", onBack = onBack) {
        SettingsSectionLabel("Reprodução")
        SettingsFlatRow(Icons.Filled.Tune, "Controles e preferências",
            "Gestos, proporção, velocidade, legendas, áudio e miniplayer.") { editor = true }
        SettingsSectionLabel("Biblioteca")
        SettingsToggleRow("Miniaturas de vídeo", "Gerar prévias locais para os vídeos.", thumbnails) {
            thumbnails = it
            library.thumbnailsEnabled = it
        }
        Text("Ordenação padrão", Modifier.padding(start = 16.dp, top = 8.dp), style = androidx.compose.material3.MaterialTheme.typography.bodyMedium)
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            VideoLibrarySortOrder.entries.forEach { candidate ->
                FilterChip(selected = sortOrder == candidate, onClick = {
                    sortOrder = candidate
                    library.defaultSortOrder = candidate
                }, label = { Text(candidate.label) })
            }
        }
        SettingsToggleRow("Continuar assistindo", "Mostrar vídeos com reprodução em andamento.", continueWatching.enabled) {
            continueWatching = continueWatching.copy(enabled = it)
            library.setContinueWatching(continueWatching)
        }
        Text("Limite do Continuar assistindo", modifier = Modifier.padding(horizontal = 16.dp),
            style = androidx.compose.material3.MaterialTheme.typography.bodyMedium)
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(5, 10, 15, 20).forEach { limit ->
                FilterChip(selected = continueWatching.limit == limit, onClick = {
                    continueWatching = continueWatching.copy(limit = limit)
                    library.setContinueWatching(continueWatching)
                }, label = { Text(limit.toString()) }, enabled = continueWatching.enabled)
            }
        }
        SettingsSectionLabel("Miniaturas locais", "As prévias são extraídas dos próprios vídeos.")
        SettingsFlatRow(Icons.Filled.Cached, "Limpar cache de miniaturas", when {
            clearingCache -> "Limpando…"
            clearedMessage != null -> "$clearedMessage • ${Formatter.formatShortFileSize(context, cacheBytes)}"
            else -> Formatter.formatShortFileSize(context, cacheBytes)
        }) {
            if (!clearingCache) scope.launch {
                clearingCache = true
                clearedMessage = null
                try {
                    val removed = VideoLibraryImageCache.clear()
                    cacheBytes = VideoLibraryImageCache.sizeBytes()
                    clearedMessage = "${Formatter.formatShortFileSize(context, removed)} liberados"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    clearedMessage = "Não foi possível limpar o cache"
                } finally {
                    clearingCache = false
                }
            }
        }
        SettingsSectionLabel("Restaurar configurações")
        SettingsFlatRow(Icons.Filled.RestartAlt, "Restaurar padrões do player", "Redefine somente as opções de reprodução e gestos.") {
            confirmReset = true
        }
    }
    if (editor) {
        VideoPlayerOptionsDialog(options, player = null, sleepDeadline = 0L, onSleepMinutes = {},
            onChange = { next -> options = next; player.write(next) },
            onDismiss = { editor = false },
            extraPlaybackOptions = {
                OptionToggle("Controles na notificação", options.mediaNotification) {
                    options = options.copy(mediaNotification = it)
                    player.write(options)
                }
                if (Build.VERSION.SDK_INT >= 26 && context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
                    OptionToggle("Miniplayer automático ao sair", options.autoPip) {
                        options = options.copy(autoPip = it)
                        player.write(options)
                    }
                }
            },
            extraDisplayOptions = {
                VideoGestureOptions(gestureOptions) { next ->
                    gestureOptions = next
                    gestures.write(next)
                }
            })
    }
    if (confirmReset) VexAlertDialog(
        onDismissRequest = { confirmReset = false },
        title = { Text("Restaurar padrões do player?") },
        text = { Text("As preferências de reprodução e gestos voltarão aos valores padrão. O progresso, histórico, marcadores e preferências da biblioteca serão mantidos.") },
        confirmButton = {
            TextButton(onClick = {
                val defaults = VideoPlaybackOptions()
                val gestureDefaults = PlayerGestureSettings()
                player.write(defaults)
                gestures.write(gestureDefaults)
                options = defaults
                gestureOptions = gestureDefaults
                confirmReset = false
            }) { Text("Restaurar") }
        },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancelar") } },
    )
}
