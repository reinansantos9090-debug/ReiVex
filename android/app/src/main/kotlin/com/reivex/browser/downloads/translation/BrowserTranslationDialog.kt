package com.reivex.browser.downloads.translation

import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BrowserTranslationDialog(
    state: BrowserTranslationUiState,
    onSource: (String) -> Unit,
    onTarget: (String) -> Unit,
    onTranslate: () -> Unit,
    onAskSettings: () -> Unit,
    onConfirmSettings: () -> Unit,
    onDismissSettings: () -> Unit,
    onCheckAgain: () -> Unit,
    onClose: () -> Unit,
) {
    if (!state.visible) return
    VexAlertDialog(
        onDismissRequest = onClose,
        title = { Text("Traduzir página") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                LanguagePicker("De", state.sourceTag, if (state.translating) emptyList() else state.sources, onSource)
                LanguagePicker("Para", state.targetTag, if (state.translating) emptyList() else state.targets, onTarget)
                when {
                    state.checking || state.translating -> CircularProgressIndicator()
                    state.error != null -> Text(state.error)
                    state.availability is PlatformTranslationAvailability.ApiUnsupported ->
                        Text("A tradução do sistema requer Android 12 ou posterior.")
                    state.availability is PlatformTranslationAvailability.ServiceUnavailable ->
                        Text("Este dispositivo não oferece tradução do sistema.")
                    state.availability is PlatformTranslationAvailability.PairUnavailable ->
                        Text("Este par de idiomas não está disponível.")
                    state.availability is PlatformTranslationAvailability.Downloading ->
                        Text("O Android ainda está preparando este modelo de idioma.")
                    state.availability is PlatformTranslationAvailability.DownloadRequired ->
                        Text("O modelo precisa ser baixado nas configurações do Android.")
                    state.availability is PlatformTranslationAvailability.ServiceError ->
                        Text("Não foi possível verificar o serviço de tradução.")
                }
                if (state.availability == PlatformTranslationAvailability.Downloading ||
                    state.availability is PlatformTranslationAvailability.DownloadRequired
                ) TextButton(onClick = onCheckAgain) { Text("Verificar novamente") }
            }
        },
        confirmButton = {
            when (state.availability) {
                is PlatformTranslationAvailability.DownloadRequired -> if (state.availability.settingsIntent != null)
                    TextButton(onClick = onAskSettings) { Text("Abrir configurações") }
                else -> Button(
                    onClick = onTranslate,
                    enabled = BrowserTranslationUiPolicy.canTranslate(state),
                ) { Text("Traduzir página") }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Fechar") } },
    )
    if (state.confirmSettings) VexAlertDialog(
        onDismissRequest = onDismissSettings,
        title = { Text("Abrir configurações de tradução?") },
        text = { Text("O Android pode baixar o modelo de idioma. O ReiVex envia o texto da página apenas ao serviço local do dispositivo.") },
        confirmButton = {
            TextButton(onClick = onConfirmSettings) { Text("Continuar") }
        },
        dismissButton = { TextButton(onClick = onDismissSettings) { Text("Cancelar") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanguagePicker(label: String, selected: String, options: List<String>, onSelect: (String) -> Unit) {
    var expanded by remember(label) { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
        OutlinedTextField(
            value = selected.takeIf(String::isNotBlank)?.let(::languageLabel) ?: "Escolha um idioma",
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = options.isNotEmpty()).fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { tag ->
                DropdownMenuItem(text = { Text(languageLabel(tag)) }, onClick = { expanded = false; onSelect(tag) })
            }
        }
    }
}

private fun languageLabel(tag: String): String =
    java.util.Locale.forLanguageTag(tag).getDisplayName(java.util.Locale.getDefault()).ifBlank { tag }
