package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Checkbox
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
    javaScriptBlocked: Boolean = false,
    thirdPartyCookiesBlocked: Boolean = false,
    profileBlocksThirdPartyCookies: Boolean = false,
    onControlsChange: ((BrowserSiteControlRules) -> Unit)? = null,
    onOpenInNewTab: (() -> Unit)? = null,
) {
    val controls = BrowserSiteControlRules(javaScriptBlocked, imagesDisabled, thirdPartyCookiesBlocked)
    fun changeImages(disabled: Boolean) {
        if (onControlsChange == null) onImagesDisabledChange(disabled)
        else onControlsChange(controls.copy(blockImages = disabled))
    }
    VexAlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (onControlsChange != null) "Controles deste site" else "Versão deste site") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(origin, style = MaterialTheme.typography.bodyMedium)
                Text(
                    "A preferência vale para este endereço HTTPS e para o perfil atual.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (onControlsChange != null) {
                    Text("Versão do site", style = MaterialTheme.typography.titleSmall)
                }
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
                    RadioButton(selected = !imagesDisabled, onClick = { changeImages(false) })
                    TextButton(onClick = { changeImages(false) }) { Text("Usar padrão") }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    RadioButton(selected = imagesDisabled, onClick = { changeImages(true) })
                    TextButton(onClick = { changeImages(true) }) { Text("Desativar carregamento automático") }
                }
                if (onControlsChange == null) {
                    Text(
                        "A regra afeta o carregamento automático nesta origem HTTPS e perfil. Imagens já carregadas podem continuar visíveis. Alguns caminhos do WebView aplicam a regra depois que a página começa a carregar.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Checkbox(
                            checked = javaScriptBlocked,
                            onCheckedChange = { onControlsChange(controls.copy(blockJavaScript = it)) },
                        )
                        TextButton(onClick = { onControlsChange(controls.copy(blockJavaScript = !javaScriptBlocked)) }) {
                            Text("Desativar JavaScript")
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Checkbox(
                            checked = thirdPartyCookiesBlocked,
                            onCheckedChange = { onControlsChange(controls.copy(blockThirdPartyCookies = it)) },
                        )
                        TextButton(
                            onClick = {
                                onControlsChange(controls.copy(blockThirdPartyCookies = !thirdPartyCookiesBlocked))
                            },
                        ) { Text("Bloquear cookies de terceiros") }
                    }
                    if (profileBlocksThirdPartyCookies) {
                        Text(
                            "O perfil já bloqueia cookies de terceiros.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        "As regras entram em vigor ao abrir ou recarregar a página pelo ReiVex. " +
                            "Em algumas navegações, a regra só é aplicada depois que o carregamento começa. " +
                            "Um bloqueio pode continuar nesta guia ao seguir links. " +
                            "Abra o endereço em uma nova guia para voltar aos padrões após remover a regra.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val defaults = BrowserSiteControlRules()
                    if (controls != defaults) {
                        TextButton(onClick = { onControlsChange(defaults) }) { Text("Restaurar controles do perfil") }
                    }
                }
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
                TextButton(onClick = onRefresh) {
                    Text(if (onControlsChange != null) "Recarregar esta página" else "Atualizar esta página")
                }
                if (onOpenInNewTab != null) {
                    TextButton(onClick = onOpenInNewTab) { Text("Abrir em nova guia") }
                }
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
