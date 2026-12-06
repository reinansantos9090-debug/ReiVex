package com.reivex.browser.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.downloads.BrowserPackageFilterPresetPolicy.Preset
import com.reivex.browser.downloads.BrowserPackageFilterPresetPolicy.Settings
import com.reivex.browser.downloads.BrowserPackageFilterPresetStore.Change
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BrowserPackageFilterPresetsDialog(
    profileId: String,
    currentFilters: Settings?,
    isCurrentScope: () -> Boolean,
    onApply: (Settings) -> Unit,
    onDismiss: () -> Unit,
) {
    val app = LocalContext.current.applicationContext
    val store = remember(app, profileId) { BrowserPackageFilterPresetStore(app, profileId) }
    val scope = rememberCoroutineScope()
    val checkScope by rememberUpdatedState(isCurrentScope)
    var presets by remember(store) { mutableStateOf<List<Preset>?>(null) }
    var busy by remember(store) { mutableStateOf(true) }
    var error by remember(store) { mutableStateOf<String?>(null) }
    var name by remember(store) { mutableStateOf("") }

    LaunchedEffect(store) {
        if (!checkScope()) return@LaunchedEffect
        val saved = withContext(Dispatchers.IO) { store.read() }
        if (!checkScope()) return@LaunchedEffect
        presets = saved
        busy = false
        if (saved == null) error = "Os filtros salvos deste perfil estão indisponíveis."
    }

    fun edit(action: () -> Change) {
        if (busy || presets == null || !checkScope()) return
        busy = true
        error = null
        scope.launch {
            val (outcome, saved) = withContext(Dispatchers.IO) {
                val result = action()
                result to store.read()
            }
            if (!checkScope()) {
                onDismiss()
                return@launch
            }
            busy = false
            presets = saved
            if (outcome == Change.SAVED) name = ""
            error = when (outcome) {
                Change.SAVED, Change.REMOVED -> null
                Change.INVALID -> "Confira o nome e os filtros antes de salvar."
                Change.DUPLICATE -> "Já existe um conjunto com esse nome."
                Change.LIMIT -> "Remova um conjunto para salvar outro."
                Change.UNAVAILABLE -> "Não foi possível atualizar os filtros salvos deste perfil."
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Filtros salvos") },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Só neste perfil. A busca por nome, o domínio e a seleção de arquivos não são salvos.",
                    style = MaterialTheme.typography.bodySmall)
                if (presets?.isEmpty() == true) Text("Nenhum filtro salvo neste perfil.")
                presets?.forEach { preset ->
                    Text(preset.name, style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(enabled = !busy, onClick = {
                            if (checkScope()) onApply(preset.filters)
                        }) { Text("Aplicar") }
                        TextButton(enabled = !busy, onClick = {
                            edit { store.remove(preset.name) }
                        }) { Text("Remover") }
                    }
                    HorizontalDivider()
                }
                OutlinedTextField(value = name, onValueChange = {
                    name = it.take(BrowserPackageFilterPresetPolicy.MAX_NAME)
                }, label = { Text("Nome do conjunto") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (currentFilters == null) Text("Corrija os filtros ou use um código de codec reconhecido para salvá-los.",
                    style = MaterialTheme.typography.bodySmall)
                if (busy) Text("Aguarde…", style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && presets != null && currentFilters != null &&
                    BrowserPackageFilterPresetPolicy.name(name) != null,
                onClick = {
                    val filters = currentFilters ?: return@TextButton
                    val submitted = name
                    edit { store.save(submitted, filters) }
                },
            ) { Text("Salvar filtros atuais") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}
