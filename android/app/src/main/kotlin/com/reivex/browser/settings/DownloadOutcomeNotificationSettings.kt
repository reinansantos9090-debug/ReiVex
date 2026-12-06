package com.reivex.browser.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.reivex.browser.downloads.DownloadOutcomeChannels
import com.reivex.browser.downloads.DownloadOutcomeNotificationPolicy

@Composable
internal fun DownloadOutcomeNotificationSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    var separate by remember { mutableStateOf(DownloadOutcomeChannels.userOptedIn(context)) }
    var failure by remember { mutableStateOf(false) }
    var splitBlock by remember { mutableStateOf<DownloadOutcomeNotificationPolicy.SplitBlock?>(null) }
    fun refreshSplitBlock() {
        if (Build.VERSION.SDK_INT >= 26 && separate) {
            runCatching { DownloadOutcomeChannels.splitBlock(context) }
                .onSuccess { splitBlock = it }
                .onFailure { failure = true }
        } else splitBlock = null
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refreshSplitBlock() }
    fun open(intent: () -> Intent) {
        failure = runCatching { context.startActivity(intent()) }.isFailure
    }
    SettingsNavLayout("Notificações", onBack = onBack) {
        TextButton(onClick = {
            open {
                if (Build.VERSION.SDK_INT >= 26) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            }
        }) { Text("Permissões e categorias no Android") }
        if (Build.VERSION.SDK_INT >= 26) {
            SettingsSectionLabel("Resultado dos downloads")
            TextButton(onClick = {
                open {
                    DownloadOutcomeChannels.ensureOriginal(context)
                    DownloadOutcomeChannels.settings(context, DownloadOutcomeNotificationPolicy.SUCCESS_CHANNEL_ID)
                }
            }) { Text("Som e vibração de downloads concluídos") }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("Separar notificações de falha", Modifier.weight(1f))
                Switch(checked = separate, onCheckedChange = { value ->
                    failure = runCatching {
                        if (value) {
                            DownloadOutcomeChannels.ensureOriginal(context)
                            DownloadOutcomeChannels.ensureFailure(context)
                        }
                        DownloadOutcomeChannels.setOptIn(context, value)
                        separate = value
                    }.isFailure
                    if (!failure) refreshSplitBlock()
                })
            }
            if (separate) TextButton(onClick = {
                open { DownloadOutcomeChannels.settings(context, DownloadOutcomeNotificationPolicy.FAILURE_CHANNEL_ID) }
            }) { Text("Som e vibração de falhas de download") }
            if (separate) {
                val explanation = when (splitBlock) {
                    DownloadOutcomeNotificationPolicy.SplitBlock.QUIET_STATUS ->
                        "As falhas estão silenciadas. Para receber avisos, desative “Silenciar avisos extras” nas configurações de Download Inteligente."
                    DownloadOutcomeNotificationPolicy.SplitBlock.APP_NOTIFICATIONS_DISABLED ->
                        "O Android não permite avisos do ReiVex. Consulte “Permissões e categorias no Android”."
                    DownloadOutcomeNotificationPolicy.SplitBlock.LEGACY_CHANNEL_RESTRICTED ->
                        "O canal separado não substitui o silêncio do canal Downloads. Em versões antigas do Android, o ReiVex mantém esse silêncio quando não consegue verificar a sua escolha."
                    null -> null
                }
                if (explanation != null) Text(explanation, Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.bodySmall)
                if (splitBlock == DownloadOutcomeNotificationPolicy.SplitBlock.LEGACY_CHANNEL_RESTRICTED) {
                    TextButton(onClick = {
                        open {
                            DownloadOutcomeChannels.ensureOriginal(context)
                            DownloadOutcomeChannels.settings(context, DownloadOutcomeNotificationPolicy.ACTIVE_CHANNEL_ID)
                        }
                    }) { Text("Abrir canal Downloads no Android") }
                }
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
