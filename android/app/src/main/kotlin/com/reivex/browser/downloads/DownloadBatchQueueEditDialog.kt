package com.reivex.browser.downloads

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexAlertDialog
import java.util.Calendar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DownloadBatchQueueEditDialog(
    items: List<DownloadItem>,
    groups: List<DownloadQueueGroup>,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onSave: (List<DownloadBatchEditTarget>, DownloadBatchEdit) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selection by remember { mutableStateOf(emptyMap<String, DownloadBatchEditTarget>()) }
    var query by remember { mutableStateOf("") }
    var edit by remember { mutableStateOf(DownloadBatchEdit()) }
    var folderLabel by remember { mutableStateOf("Não alterar") }
    var folderBusy by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf<String?>(null) }
    val rows = remember(items, query) { items.filter { it.name.contains(query.trim(), ignoreCase = true) } }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            try {
                folderBusy = true
                val label = withContext(Dispatchers.IO) {
                    persistDownloadTree(context, uri)
                    downloadTreeName(context, uri.toString()).orEmpty().ifBlank { "Pasta escolhida" }
                }
                edit = edit.copy(destination = uri.toString())
                folderLabel = label
                help = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                help = "Não foi possível usar essa pasta."
            } finally { folderBusy = false }
        }
    }

    fun pickTime() {
        val picked = Calendar.getInstance().apply {
            edit.earliestStart?.takeIf { it > System.currentTimeMillis() }?.let { timeInMillis = it }
        }
        DatePickerDialog(context, { _, year, month, day ->
            TimePickerDialog(context, { _, hour, min ->
                picked.set(year, month, day, hour, min, 0)
                picked.set(Calendar.MILLISECOND, 0)
                if (isValidBatchStart(picked.timeInMillis, System.currentTimeMillis())) {
                    edit = edit.copy(earliestStart = picked.timeInMillis)
                    help = null
                } else help = "Escolha um horário futuro."
            }, picked.get(Calendar.HOUR_OF_DAY), picked.get(Calendar.MINUTE), DateFormat.is24HourFormat(context)).show()
        }, picked.get(Calendar.YEAR), picked.get(Calendar.MONTH), picked.get(Calendar.DAY_OF_MONTH)).apply {
            datePicker.minDate = System.currentTimeMillis()
        }.show()
    }

    val controls = enabled && !folderBusy
    VexAlertDialog(
        title = { Text("Editar downloads em lote") },
        onDismissRequest = { if (!folderBusy) onDismiss() },
        text = {
            LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item {
                    Text("${selection.size} selecionados · até $MAX_QUEUE_BATCH_MOVE por vez")
                    Text("Mudanças não reiniciam downloads. Para mudar a pasta, o item não pode ter arquivo iniciado.")
                    OutlinedTextField(query, { query = it.take(120) }, label = { Text("Buscar pelo nome") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    help?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
                item {
                    val groupOptions = listOf(null to "Não alterar") + groups.map {
                        it.id to if (it.held) "${it.name} · inícios suspensos" else it.name
                    }
                    BatchQueueChoice("Fila", edit.queueId, groupOptions, controls) { edit = edit.copy(queueId = it) }
                    BatchQueueChoice("Prioridade", edit.priority,
                        listOf(null to "Não alterar") + DownloadQueuePriority.entries.map { it to it.label },
                        controls) { edit = edit.copy(priority = it) }
                    BatchQueueChoice("Velocidade", edit.rateKiB,
                        listOf(null to "Não alterar") + downloadableItemRates.map {
                            it to if (it == 0) "Sem limite individual" else "$it KiB/s"
                        }, controls) { edit = edit.copy(rateKiB = it) }
                    BatchQueueChoice("Conexões HTTP", edit.connections,
                        listOf(null to "Não alterar", 0 to "Usar configuração geral") +
                            downloadConnectionChoices.map { it to it.toString() },
                        controls) { edit = edit.copy(connections = it) }
                    var folderMenu by remember { mutableStateOf(false) }
                    Box {
                        TextButton(onClick = { folderMenu = true }, enabled = controls) {
                            Text("Pasta: $folderLabel", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        DropdownMenu(folderMenu, { folderMenu = false }) {
                            DropdownMenuItem(text = { Text("Não alterar") }, onClick = {
                                folderMenu = false; edit = edit.copy(destination = null); folderLabel = "Não alterar"
                            })
                            DropdownMenuItem(text = { Text("Downloads/ReiVex") }, onClick = {
                                folderMenu = false; edit = edit.copy(destination = ""); folderLabel = "Downloads/ReiVex"
                            })
                            DropdownMenuItem(text = { Text("Escolher pasta") }, onClick = {
                                folderMenu = false
                                try { folderPicker.launch(null) } catch (_: ActivityNotFoundException) {
                                    help = "O seletor de pastas do Android não está disponível."
                                }
                            })
                        }
                    }
                    var timeMenu by remember { mutableStateOf(false) }
                    Box {
                        val start = edit.earliestStart
                        val timeLabel = when (start) {
                            null -> "Não alterar"
                            0L -> "Remover agendamento"
                            else -> DateFormat.getMediumDateFormat(context).format(java.util.Date(start)) +
                                " às " + DateFormat.getTimeFormat(context).format(java.util.Date(start))
                        }
                        TextButton(onClick = { timeMenu = true }, enabled = controls) { Text("Início: $timeLabel") }
                        DropdownMenu(timeMenu, { timeMenu = false }) {
                            DropdownMenuItem(text = { Text("Não alterar") }, onClick = {
                                timeMenu = false; edit = edit.copy(earliestStart = null)
                            })
                            DropdownMenuItem(text = { Text("Remover agendamento") }, onClick = {
                                timeMenu = false; edit = edit.copy(earliestStart = 0L)
                            })
                            DropdownMenuItem(text = { Text("Escolher data e hora") }, onClick = {
                                timeMenu = false; pickTime()
                            })
                        }
                    }
                    Text("Selecione os downloads a editar", style = MaterialTheme.typography.titleSmall)
                }
                if (rows.isEmpty()) item { Text("Nenhum download elegível nesta visualização.") }
                items(rows, key = { it.id }) { item ->
                    val checked = selection.containsKey(item.id)
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                        checked, enabled = controls && (checked || selection.size < MAX_QUEUE_BATCH_MOVE),
                        role = Role.Checkbox,
                        onValueChange = { selection = if (it) selection + (item.id to DownloadBatchEditTarget.of(item))
                            else selection - item.id },
                    ), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, onCheckedChange = null)
                        Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = controls && selection.isNotEmpty() && edit.hasChanges, onClick = {
            onSave(selection.values.toList(), edit)
        }) { Text("Aplicar selecionados") } },
        dismissButton = { TextButton(enabled = !folderBusy, onClick = onDismiss) { Text("Cancelar") } },
    )
}

@Composable
private fun <T> BatchQueueChoice(
    label: String, selected: T?, options: List<Pair<T?, String>>, enabled: Boolean, onChange: (T?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(enabled = enabled, onClick = { expanded = true }) {
            Text("$label: ${options.firstOrNull { it.first == selected }?.second ?: "Não alterar"}",
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded, { expanded = false }) {
            options.forEach { (option, title) ->
                DropdownMenuItem(text = { Text(title) }, onClick = { expanded = false; onChange(option) })
            }
        }
    }
}
