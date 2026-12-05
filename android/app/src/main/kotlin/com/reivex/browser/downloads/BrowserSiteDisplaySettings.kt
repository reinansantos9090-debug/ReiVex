package com.reivex.browser.downloads

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun BrowserSiteDisplaySettings(
    origin: String,
    selectedMode: BrowserSiteDisplayMode,
    tabOverride: Boolean?,
    desktopAvailable: Boolean,
    imagesDisabled: Boolean,
    selectedTextScale: Int?,
    onTextScaleChange: (Int?) -> Unit,
    onModeChange: (BrowserSiteDisplayMode) -> Unit,
    onImagesDisabledChange: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onClearTabOverride: () -> Unit,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Versão deste site") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(origin, style = MaterialTheme.typography.bodyMedium)
                Text(
                    "A preferência vale para este endereço HTTPS e para o perfil atual.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BrowserSiteDisplayMode.entries.forEach { mode ->
                    val label = when (mode) {
                        BrowserSiteDisplayMode.PROFILE_DEFAULT -> "Padrão do perfil"
                        BrowserSiteDisplayMode.MOBILE -> "Versão móvel"
                        BrowserSiteDisplayMode.DESKTOP -> "Versão para computador"
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        val enabled = mode != BrowserSiteDisplayMode.DESKTOP || desktopAvailable
                        RadioButton(selected = selectedMode == mode, enabled = enabled, onClick = { onModeChange(mode) })
                        TextButton(enabled = enabled, onClick = { onModeChange(mode) }) { Text(label) }
                    }
                }
                Text("Imagens da página", style = MaterialTheme.typography.titleSmall)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    RadioButton(selected = !imagesDisabled, onClick = { onImagesDisabledChange(false) })
                    TextButton(onClick = { onImagesDisabledChange(false) }) { Text("Usar padrão") }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    RadioButton(selected = imagesDisabled, onClick = { onImagesDisabledChange(true) })
                    TextButton(onClick = { onImagesDisabledChange(true) }) { Text("Desativar carregamento automático") }
                }
                Text("Aplica-se ao carregamento automático de imagens nesta origem HTTPS e perfil. Não é bloqueador de segurança ou rastreadores; imagens já carregadas ou em cache podem continuar visíveis. Navegações dinâmicas e alguns caminhos do WebView podem não ser interceptados.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Tamanho do texto", style = MaterialTheme.typography.titleSmall)
                (listOf<Int?>(null) + BROWSER_TEXT_SCALE_CHOICES).forEach { scale ->
                    val label = if (scale == null) "Usar padrão do perfil" else "$scale%"
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        RadioButton(selected = selectedTextScale == scale, onClick = { onTextScaleChange(scale) })
                        TextButton(onClick = { onTextScaleChange(scale) }) { Text(label) }
                    }
                }
                Text("Aplica-se após esta origem HTTPS carregar. Mudar o tamanho não recarrega a página.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = onRefresh) { Text("Atualizar esta página") }
                if (tabOverride != null) {
                    Text(
                        "Esta guia está fixada na versão ${if (tabOverride) "para computador" else "móvel"} e tem prioridade sobre a regra do site.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = onClearTabOverride, modifier = Modifier.padding(start = 4.dp)) {
                        Text("Usar preferência do site nesta guia")
                    }
                } else {
                    Text(
                        "A guia segue esta regra. Padrão do perfil remove a preferência salva para este site.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Fechar") } },
    )
}
