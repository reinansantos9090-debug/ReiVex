package com.reivex.browser.downloads

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.MaterialTheme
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
import com.reivex.browser.settings.SettingsActionRow
import com.reivex.browser.settings.SettingsRadioRow
import com.reivex.browser.settings.SettingsSectionLabel
import com.reivex.browser.settings.SettingsToggleRow
import com.reivex.browser.ui.components.VexAlertDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun DownloadServiceControlsSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember(context) { mutableStateOf(DownloadManualService.admits(context)) }
    var idle by remember(context) { mutableStateOf(DownloadManualService.idleDelay(context)) }
    var stopAsSoonAsDrained by remember(context) { mutableStateOf(DownloadManualService.stopAsSoonAsDrained(context)) }
    var confirm by remember { mutableStateOf<DownloadServiceCommand?>(null) }
    var idlePicker by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }

    fun control(command: DownloadServiceCommand) {
        if (busy) return
        busy = true
        error = false
        scope.launch {
            try {
                DownloadManualService.control(context, command)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = true
            } finally {
                enabled = DownloadManualService.admits(context)
                busy = false
            }
        }
    }

    SettingsSectionLabel("Serviço de downloads HTTP",
        if (enabled) "Fila habilitada, respeitando rede, energia e horários." else "Serviço parado. A fila e o progresso foram mantidos.")
    SettingsActionRow("Iniciar serviço", "Retoma tarefas elegíveis, sem retomar pausas manuais.",
        enabled = !enabled && !busy, icon = Icons.Rounded.PlayArrow) { control(DownloadServiceCommand.START) }
    SettingsActionRow("Parar serviço", "Suspende transferências HTTP e novos inícios, sem apagar arquivos.",
        enabled = enabled && !busy, icon = Icons.Rounded.PowerSettingsNew) { confirm = DownloadServiceCommand.STOP }
    SettingsActionRow("Reiniciar serviço", "Reagenda a mesma fila, aproveitando os dados verificados.",
        enabled = !busy, icon = Icons.Rounded.Refresh) { confirm = DownloadServiceCommand.RESTART }
    SettingsActionRow("Encerrar serviço ocioso", idle.label, enabled = !busy, icon = Icons.Rounded.Timer) { idlePicker = true }
    SettingsToggleRow("Encerrar assim que a fila terminar",
        "Dispensa a espera ociosa quando não houver downloads pendentes ou pausados.",
        checked = stopAsSoonAsDrained, enabled = !busy, icon = Icons.Rounded.PowerSettingsNew,
    ) {
        DownloadManualService.setStopAsSoonAsDrained(context, it)
        stopAsSoonAsDrained = it
    }
    if (error) Text("Não foi possível concluir o comando. Confira o estado do serviço e tente novamente.",
        color = MaterialTheme.colorScheme.error)

    confirm?.let { command ->
        VexAlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (command == DownloadServiceCommand.STOP) "Parar serviço?" else "Reiniciar serviço?") },
            text = { Text("Os downloads em andamento podem ser interrompidos; a fila, os arquivos e os dados parciais são preservados.") },
            confirmButton = { TextButton(onClick = { confirm = null; control(command) }) { Text("Confirmar") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancelar") } },
        )
    }
    if (idlePicker) VexAlertDialog(
        onDismissRequest = { idlePicker = false },
        title = { Text("Encerrar serviço ocioso") },
        text = {
            Column(Modifier.selectableGroup()) {
                Text("Quando não há transferência elegível, o worker é encerrado sem manter o ReiVex executando em segundo plano.")
                DownloadIdleDelay.entries.forEach { delay ->
                    SettingsRadioRow(delay.label, selected = idle == delay) {
                        DownloadManualService.setIdleDelay(context, delay)
                        idle = delay
                        idlePicker = false
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { idlePicker = false }) { Text("Fechar") } },
    )
}
