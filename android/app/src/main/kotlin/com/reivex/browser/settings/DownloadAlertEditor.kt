package com.reivex.browser.settings

import android.app.Activity
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import com.reivex.browser.downloads.DownloadAlertCustomization
import com.reivex.browser.downloads.DownloadAlertEvent
import com.reivex.browser.downloads.DownloadAlertSound
import com.reivex.browser.downloads.DownloadAlertVibration
import com.reivex.browser.downloads.downloadVibrationPattern
import com.reivex.browser.ui.components.VexAlertDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DownloadAlertEditor(event: DownloadAlertEvent, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sound by remember(event) { mutableStateOf<DownloadAlertSound>(DownloadAlertSound.Keep) }
    var pickedLabel by remember(event) { mutableStateOf("") }
    var vibration by remember(event) { mutableStateOf(DownloadAlertVibration.KEEP) }
    var pattern by remember(event) { mutableStateOf("0 180") }
    val initialPopup = remember(event) { event == DownloadAlertEvent.SUCCESS && DownloadAlertCustomization.popup(context) }
    var popup by remember(event) { mutableStateOf(initialPopup) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val parsed = if (vibration == DownloadAlertVibration.CUSTOM) downloadVibrationPattern(pattern) else null
    val valid = vibration != DownloadAlertVibration.CUSTOM || parsed != null
    val changed = sound != DownloadAlertSound.Keep || vibration != DownloadAlertVibration.KEEP || popup != initialPopup

    val storage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            error = null
            sound = DownloadAlertSound.Picked(uri)
            pickedLabel = "Arquivo selecionado"
        }
    }
    val system = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val selected = IntentCompat.getParcelableExtra(result.data!!, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
            sound = if (selected == null) DownloadAlertSound.Silent else DownloadAlertSound.Picked(selected)
            pickedLabel = "Toque selecionado no Android"
            error = null
        }
    }

    VexAlertDialog(
        onDismissRequest = { if (!saving) onClose() },
        title = { Text(event.label) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (event == DownloadAlertEvent.SUCCESS) {
                    SettingsToggleRow("Pop-up de conclusão",
                        "Solicita um aviso no topo da tela, sem abrir janelas por cima de outros apps. O Android pode silenciá-lo.",
                        popup, enabled = !saving, icon = Icons.Rounded.DoneAll) { popup = it }
                }
                SettingsSectionLabel("Som")
                Column(Modifier.selectableGroup()) {
                    SettingsRadioRow("Manter som atual", selected = sound == DownloadAlertSound.Keep, enabled = !saving) {
                        sound = DownloadAlertSound.Keep
                    }
                    SettingsRadioRow("Sem som", selected = sound == DownloadAlertSound.Silent, enabled = !saving) {
                        sound = DownloadAlertSound.Silent
                    }
                    SettingsRadioRow("Toque padrão do Android", selected = sound == DownloadAlertSound.Default, enabled = !saving) {
                        sound = DownloadAlertSound.Default
                    }
                }
                SettingsActionRow("Escolher toque do sistema", enabled = !saving, icon = Icons.Rounded.VolumeUp) {
                    runCatching {
                        system.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true))
                    }.onFailure { error = "O seletor de toques do Android não está disponível." }
                }
                SettingsActionRow("Escolher áudio do armazenamento", "Até 4 MiB e 30 segundos.", enabled = !saving,
                    icon = Icons.Rounded.MusicNote) {
                    runCatching { storage.launch(arrayOf("audio/*", "application/ogg")) }
                        .onFailure { error = "Não foi possível abrir o seletor de áudio." }
                }
                if (sound is DownloadAlertSound.Picked) Text(pickedLabel)
                SettingsSectionLabel("Vibração")
                Column(Modifier.selectableGroup()) {
                    listOf(
                        DownloadAlertVibration.KEEP to "Manter vibração atual",
                        DownloadAlertVibration.NONE to "Sem vibração",
                        DownloadAlertVibration.SYSTEM to "Padrão do Android",
                        DownloadAlertVibration.CUSTOM to "Duração ou padrão personalizado",
                    ).forEach { (mode, label) ->
                        SettingsRadioRow(label, selected = vibration == mode, enabled = !saving) { vibration = mode }
                    }
                }
                if (vibration == DownloadAlertVibration.CUSTOM) {
                    OutlinedTextField(
                        value = pattern, onValueChange = { pattern = it.take(96) },
                        label = { Text("Milissegundos") }, enabled = !saving, singleLine = true, isError = !valid,
                        supportingText = { Text("Use um pulso (ex. 250) ou alternância pausa/pulso (ex. 0 180 90 280). Até 10.000 ms no total.") },
                    )
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving && valid && changed, onClick = {
                saving = true
                error = null
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            DownloadAlertCustomization.save(context, event, sound, vibration, parsed, popup)
                        }
                        onClose()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        error = failure.message?.takeIf { it.startsWith("O Android") || it.startsWith("Escolha") ||
                            it.startsWith("A categoria") || it.startsWith("Informe") }
                            ?: "Não foi possível aplicar. Confira se o Android permite a alteração e se o áudio é compatível."
                    } finally { saving = false }
                }
            }) { Text(if (saving) "Salvando…" else "Aplicar") }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onClose) { Text("Cancelar") } },
    )
}
