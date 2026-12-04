package com.reivex.browser.settings

import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.reivex.browser.medialibrary.video.OnlineVideoMetadataPreference
import com.reivex.browser.medialibrary.video.OnlineVideoMetadataToggle
import com.reivex.browser.medialibrary.video.OptionToggle
import com.reivex.browser.medialibrary.video.VideoGestureOptions
import com.reivex.browser.medialibrary.video.VideoGesturePreferences
import com.reivex.browser.medialibrary.video.VideoPlayerOptionsDialog
import com.reivex.browser.medialibrary.video.VideoPlayerPreferences

/** Same persisted settings as the in-player controls, reachable from the app's settings search. */
@Composable
internal fun VideoPlaybackSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val player = remember(context) { VideoPlayerPreferences(context) }
    val gestures = remember(context) { VideoGesturePreferences(context) }
    val metadata = remember(context) { OnlineVideoMetadataPreference(context) }
    var options by remember(player) { mutableStateOf(player.read()) }
    var gestureOptions by remember(gestures) { mutableStateOf(gestures.read()) }
    var online by remember(metadata) { mutableStateOf(metadata.enabled) }
    var editor by rememberSaveable { mutableStateOf(false) }

    SettingsNavLayout("Player de vídeo", onBack = onBack) {
        SettingsSectionLabel("Reprodução")
        SettingsFlatRow(Icons.Filled.Tune, "Controles e preferências",
            "Gestos, proporção, velocidade, legendas, áudio e miniplayer.") { editor = true }
        SettingsSectionLabel("Biblioteca")
        OnlineVideoMetadataToggle(online) {
            online = it
            metadata.enabled = it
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
}
