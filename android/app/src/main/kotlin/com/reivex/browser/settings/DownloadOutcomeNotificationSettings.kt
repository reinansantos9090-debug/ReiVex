package com.reivex.browser.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.AltRoute
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.downloads.DownloadOutcomeChannels
import com.reivex.browser.downloads.DownloadAlertEvent
import com.reivex.browser.downloads.DownloadAlertCustomization
import com.reivex.browser.downloads.DownloadNoticeDisplay
import com.reivex.browser.downloads.DownloadNoticeField
import com.reivex.browser.downloads.DownloadDrainAction
import com.reivex.browser.downloads.DownloadQueueDrainActions
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep

@Composable
internal fun DownloadOutcomeNotificationSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    var separate by remember { mutableStateOf(DownloadOutcomeChannels.userOptedIn(context)) }
    var failure by remember { mutableStateOf(false) }
    var queueFinished by remember { mutableStateOf(DownloadOutcomeChannels.queueFinishedEnabled(context)) }
    var alertEachIntercept by remember { mutableStateOf(DownloadOutcomeChannels.alertEachIntercept(context)) }
    var alertEditor by remember { mutableStateOf<DownloadAlertEvent?>(null) }
    val fieldsStore = remember(context) { DownloadNoticeDisplay(context) }
    var shownFields by remember(fieldsStore) { mutableStateOf(fieldsStore.fields) }
    var alertRevision by remember { mutableStateOf(0) }

    alertEditor?.let { selected ->
        DownloadAlertEditor(selected) {
            alertEditor = null
            alertRevision++
        }
    }

    fun open(intent: () -> Intent) {
        failure = runCatching { context.startActivity(intent()) }.isFailure
    }
    SettingsNavLayout("Notificações", onBack = onBack) {
        SettingsFlatRow(Icons.Rounded.Notifications, "Permissões e categorias no Android") {
            open {
                if (Build.VERSION.SDK_INT >= 26) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            }
        }
        SettingsSectionLabel("Interceptação de links")
        SettingsToggleRow(
            "Avisar a cada link novo", "Mesmo quando o aviso do link anterior ainda estiver visível.",
            alertEachIntercept, icon = Icons.Rounded.Link,
        ) { value ->
            DownloadOutcomeChannels.setAlertEachIntercept(context, value)
            alertEachIntercept = value
        }
        DownloadAlertControls(DownloadAlertEvent.INTERCEPTION, Icons.Rounded.Link, alertRevision, ::open) { alertEditor = DownloadAlertEvent.INTERCEPTION }
        SettingsSectionLabel("Resultado dos downloads")
        DownloadAlertControls(DownloadAlertEvent.SUCCESS, Icons.Rounded.TaskAlt, alertRevision, ::open) { alertEditor = DownloadAlertEvent.SUCCESS }
        if (Build.VERSION.SDK_INT >= 26) {
            SettingsToggleRow("Separar notificações de falha", "Permite configurar o som e a vibração de falhas sem alterar o progresso.",
                separate, icon = Icons.Rounded.AltRoute) { value ->
                failure = runCatching {
                    if (value) DownloadOutcomeChannels.ensureFailure(context)
                    DownloadOutcomeChannels.setOptIn(context, value)
                    separate = value
                }.isFailure
            }
        }
        if (Build.VERSION.SDK_INT < 26 || separate)
            DownloadAlertControls(DownloadAlertEvent.FAILURE, Icons.Rounded.ErrorOutline, alertRevision, ::open) { alertEditor = DownloadAlertEvent.FAILURE }

        SettingsSectionLabel("Conclusão da fila")
        SettingsToggleRow("Avisar quando a fila terminar",
            "Avisa ao terminar a fila de downloads HTTP, sem torrents, se não houver tarefas em espera ou pausadas.",
            queueFinished, icon = Icons.Rounded.DoneAll) { value ->
            failure = runCatching {
                if (value) DownloadOutcomeChannels.ensureEvent(context, DownloadAlertEvent.QUEUE)
                DownloadOutcomeChannels.setQueueFinishedEnabled(context, value)
                queueFinished = value
            }.isFailure
        }
        if (queueFinished) DownloadAlertControls(DownloadAlertEvent.QUEUE, Icons.Rounded.DoneAll, alertRevision, ::open) { alertEditor = DownloadAlertEvent.QUEUE }

        SettingsSectionLabel("Ações após concluir a fila", "Não altera a tela caso o ReiVex esteja em segundo plano.")
        QueueDrainControl(DownloadDrainAction.CLOSE_INTERFACE, "Fechar a tela de downloads",
            "Fecha somente a janela de Downloads visível que não esteja sendo editada.", Icons.Rounded.Close)
        QueueDrainControl(DownloadDrainAction.CLEAR_PROGRESS, "Limpar avisos de progresso da fila",
            "Não apaga notificações de conclusão, falha ou outras atividades.", Icons.Rounded.DeleteSweep)
        SettingsSectionLabel("Informações nas notificações",
            "Os controles de cada aviso não mudam o download nem a notificação obrigatória do Android.")
        DownloadNoticeField.entries.forEach { field ->
            SettingsToggleRow(field.label, "", field in shownFields, icon = Icons.Rounded.Tune) { visible ->
                fieldsStore.set(field, visible)
                shownFields = fieldsStore.fields
            }
        }
        val deviceGuidance = if (Build.VERSION.SDK_INT >= 26)
            "Falhas separadas e conclusão da fila começam sem toque ou vibração. Escolha o comportamento nas categorias do Android."
            else "No Android 7, escolha o toque e a vibração de cada evento aqui mesmo."
        Text("$deviceGuidance O Não Perturbe e o silenciamento de avisos continuam valendo.",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            style = MaterialTheme.typography.bodySmall)
        if (failure) Text("Não foi possível abrir ou salvar essa opção.", Modifier.padding(16.dp),
            color = MaterialTheme.colorScheme.error)
    }
}


@Composable
private fun DownloadAlertControls(
    event: DownloadAlertEvent, icon: ImageVector, revision: Int,
    open: (() -> Intent) -> Unit, onAdvanced: () -> Unit,
) {
    val context = LocalContext.current
    val personalized = remember(event, revision) { DownloadAlertCustomization.hasProfile(context, event) }
    SettingsFlatRow(Icons.Rounded.Tune, "Personalizar: ${event.label}",
        if (personalized) "Configuração personalizada" else "Toque, padrão de vibração e opções de alerta", onClick = onAdvanced)
    if (Build.VERSION.SDK_INT >= 26) {
        SettingsFlatRow(icon, "Som e vibração no Android: ${event.label}") {
            open {
                DownloadOutcomeChannels.ensureEvent(context, event)
                DownloadOutcomeChannels.settings(context, DownloadAlertCustomization.settingsChannelId(context, event))
            }
        }
    } else if (!personalized) {
        var sound by remember(event) { mutableStateOf(DownloadOutcomeChannels.legacyAlert(context, event, sound = true)) }
        var vibration by remember(event) { mutableStateOf(DownloadOutcomeChannels.legacyAlert(context, event, sound = false)) }
        SettingsToggleRow("Som: ${event.label}", "", sound, icon = Icons.Rounded.VolumeUp) {
            sound = it
            DownloadOutcomeChannels.setLegacyAlert(context, event, sound = true, enabled = it)
        }
        SettingsToggleRow("Vibração: ${event.label}", "", vibration, icon = Icons.Filled.Vibration) {
            vibration = it
            DownloadOutcomeChannels.setLegacyAlert(context, event, sound = false, enabled = it)
        }
    }
}


@Composable
private fun QueueDrainControl(action: DownloadDrainAction, title: String, detail: String, icon: ImageVector) {
    val context = LocalContext.current
    var enabled by remember(context, action) { mutableStateOf(DownloadQueueDrainActions.enabledAt(context, action) > 0L) }
    SettingsToggleRow(title, detail, checked = enabled, icon = icon) {
        DownloadQueueDrainActions.setEnabled(context, action, it)
        enabled = it
    }
}
