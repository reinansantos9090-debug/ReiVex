package com.reivex.browser.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexAlertDialog

internal data class BrowserSiteManagerEntry(
    val mode: BrowserSiteDisplayMode,
    val textScale: Int?,
    val rules: BrowserSiteControlRules,
    val popupAllowed: Boolean,
    val ignoresNetworkFilter: Boolean,
    val detectionDisabled: Boolean,
)

@Composable
internal fun BrowserSiteManagerDialog(
    profile: String,
    currentOrigin: String?,
    savedOrigins: List<String>,
    selectedOrigin: String?,
    selected: BrowserSiteManagerEntry?,
    profileBlocksCookies: Boolean,
    desktopAvailable: Boolean,
    detectionAvailable: Boolean,
    message: String?,
    onChoose: (String?) -> Unit,
    onDisplayChange: (BrowserSiteDisplayMode) -> Unit,
    onTextScale: (Int?) -> Unit,
    onRestrictions: (BrowserSiteControlRules) -> Unit,
    onPopup: (Boolean) -> Unit,
    onAd: (Boolean) -> Unit,
    onDetectionDisabled: (Boolean) -> Unit,
    onProfiles: () -> Unit,
    onProfileDisplay: () -> Unit,
    onBrowserCredentials: () -> Unit,
    onDownloadAuthentication: () -> Unit,
    onTransferRules: (String) -> Unit,
    onCookies: () -> Unit,
    onClose: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    val inputOrigin = remember(input) { BrowserSiteManagerPolicy.addressOrigin(input) }
    VexAlertDialog(
        onDismissRequest = onClose,
        title = { Text("Gerenciador de sites") },
        text = {
            LazyColumn(Modifier.heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    Text("Perfil: $profile", style = MaterialTheme.typography.titleSmall)
                    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
                if (selectedOrigin == null || selected == null) {
                    item {
                        Text("Este painel reúne origens HTTPS com regras salvas neste perfil. Não consulta sites, cookies, histórico ou senhas.")
                        OutlinedTextField(input, { input = it.take(600) }, label = { Text("Endereço HTTPS") },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                            isError = input.isNotBlank() && inputOrigin == null)
                        TextButton(enabled = inputOrigin != null, onClick = {
                            inputOrigin?.let { origin -> input = ""; onChoose(origin) }
                        }) { Text("Revisar site") }
                        if (currentOrigin != null) TextButton(onClick = { onChoose(currentOrigin) }) {
                            Text("Site aberto: $currentOrigin")
                        }
                    }
                    item {
                        Text("Sites com regras salvas", style = MaterialTheme.typography.titleSmall)
                        if (savedOrigins.isEmpty()) Text("Nenhuma regra de site salva neste perfil.")
                    }
                    items(savedOrigins, key = { it }) { origin ->
                        TextButton(onClick = { onChoose(origin) }) { Text(origin) }
                    }
                    item {
                        Text("Opções deste perfil", style = MaterialTheme.typography.titleSmall)
                        TextButton(onClick = onProfiles) { Text("Perfis de navegação") }
                        TextButton(onClick = onProfileDisplay) { Text("Visualização e User-Agent") }
                        TextButton(onClick = onCookies) { Text("Política de cookies de terceiros") }
                        TextButton(onClick = onBrowserCredentials) { Text("Credenciais do perfil atual") }
                        TextButton(onClick = onDownloadAuthentication) { Text("Autenticação por link de download") }
                        Text("A autenticação por link pertence ao gerenciador de downloads, não à sessão do navegador.")
                    }
                } else {
                    item {
                        TextButton(onClick = { onChoose(null) }) { Text("Voltar aos sites") }
                        Text(selectedOrigin, style = MaterialTheme.typography.titleSmall)
                        TextButton(enabled = detectionAvailable, onClick = { onTransferRules(selectedOrigin) }) {
                            Text("Conexões, velocidade, proxy e pasta dos downloads")
                        }
                        Text("As regras valem para este endereço e porta. Reabra ou recarregue a guia para aplicar; um WebView já restrito pode exigir nova guia.")
                    }
                    item {
                        Text("Versão do site", style = MaterialTheme.typography.titleSmall)
                        BrowserSiteDisplayMode.entries.forEach { mode ->
                            val enabled = mode != BrowserSiteDisplayMode.DESKTOP || desktopAvailable
                            val label = when (mode) {
                                BrowserSiteDisplayMode.PROFILE_DEFAULT -> "Padrão do perfil"
                                BrowserSiteDisplayMode.MOBILE -> "Versão móvel"
                                BrowserSiteDisplayMode.DESKTOP -> "Versão para computador"
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected.mode == mode, onClick = { onDisplayChange(mode) }, enabled = enabled)
                                TextButton(enabled = enabled, onClick = { onDisplayChange(mode) }) { Text(label) }
                            }
                        }
                    }
                    item {
                        Text("Tamanho do texto", style = MaterialTheme.typography.titleSmall)
                        (listOf<Int?>(null) + BROWSER_TEXT_SCALE_CHOICES).forEach { scale ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected.textScale == scale, onClick = { onTextScale(scale) })
                                TextButton(onClick = { onTextScale(scale) }) { Text(scale?.let { "$it%" } ?: "Padrão do perfil") }
                            }
                        }
                    }
                    item {
                        Text("Controles do site", style = MaterialTheme.typography.titleSmall)
                        SiteManagerToggle("Desativar JavaScript", selected.rules.blockJavaScript) {
                            onRestrictions(selected.rules.copy(blockJavaScript = it))
                        }
                        SiteManagerToggle("Desativar carregamento automático de imagens", selected.rules.blockImages) {
                            onRestrictions(selected.rules.copy(blockImages = it))
                        }
                        SiteManagerToggle("Bloquear cookies de terceiros", selected.rules.blockThirdPartyCookies) {
                            onRestrictions(selected.rules.copy(blockThirdPartyCookies = it))
                        }
                        if (profileBlocksCookies) Text("O perfil já bloqueia cookies de terceiros.")
                    }
                    item {
                        val eligible = selectedOrigin == currentOrigin
                        Text("Permissões e detecção", style = MaterialTheme.typography.titleSmall)
                        SiteManagerToggle("Permitir pop-ups com interação", selected.popupAllowed,
                            enabled = eligible || selected.popupAllowed, onChange = onPopup)
                        SiteManagerToggle("Ignorar filtros de rede deste site", selected.ignoresNetworkFilter,
                            enabled = eligible || selected.ignoresNetworkFilter, onChange = onAd)
                        if (!eligible) Text("Abra esta origem para conceder novas exceções. As existentes podem ser revogadas daqui.")
                        SiteManagerToggle("Desativar sugestões de download", selected.detectionDisabled,
                            enabled = detectionAvailable, onChange = onDetectionDisabled)
                        if (!detectionAvailable) Text("Este perfil não encaminha downloads ao gerenciador.")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Fechar") } },
    )
}

@Composable
private fun SiteManagerToggle(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = onChange, enabled = enabled)
        TextButton(enabled = enabled, onClick = { onChange(!checked) }) { Text(label) }
    }
}
