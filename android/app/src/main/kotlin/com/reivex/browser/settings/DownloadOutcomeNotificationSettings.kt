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
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Vibration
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
import com.reivex.browser.downloads.DownloadOutcomeNotificationPolicy

@Composable
internal fun DownloadOutcomeNotificationSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    var separate by remember { mutableStateOf(DownloadOutcomeChannels.userOptedIn(context)) }
    var failure by remember { mutableStateOf(false) }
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
        if (Build.VERSION.SDK_INT >= 26) {
            SettingsSectionLabel("Resultado dos downloads")
            SettingsFlatRow(Icons.Rounded.TaskAlt, "Som e vibração de downloads concluídos") {
                open {
                    DownloadOutcomeChannels.ensureOriginal(context)
                    DownloadOutcomeChannels.settings(context, DownloadOutcomeNotificationPolicy.SUCCESS_CHANNEL_ID)
                }
            }
            SettingsToggleRow("Separar notificações de falha", "", separate, icon = Icons.Rounded.AltRoute) { value ->
                failure = runCatching {
                    if (value) DownloadOutcomeChannels.ensureFailure(context)
                    DownloadOutcomeChannels.setOptIn(context, value)
                    separate = value
                }.isFailure
            }
            if (separate) SettingsFlatRow(Icons.Rounded.ErrorOutline, "Som e vibração de falhas de download") {
                open { DownloadOutcomeChannels.settings(context, DownloadOutcomeNotificationPolicy.FAILURE_CHANNEL_ID) }
            }
            Text("O canal de falhas começa sem som ou vibração. O Android aplica suas escolhas e o Não Perturbe. " +
                "O silenciamento de avisos de download continua valendo.",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall)
        }
        if (failure) Text("Não foi possível abrir ou salvar essa opção.", Modifier.padding(16.dp),
            color = MaterialTheme.colorScheme.error)
    }
}
