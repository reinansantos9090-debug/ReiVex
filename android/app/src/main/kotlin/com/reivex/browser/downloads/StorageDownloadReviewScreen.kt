package com.reivex.browser.downloads

import android.os.CancellationSignal
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.filehub.StorageDownloadTriagePolicy
import com.reivex.browser.filehub.StorageDownloadTriagePolicy.Category
import com.reivex.browser.ui.components.VexScreenHeader
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

private const val MIB = 1_048_576L
private const val DAY_MS = 86_400_000L
private const val FILE_REVIEW_TIMEOUT_MS = 8_000L

private enum class ReviewCategory(val triage: Category?) { LARGE(Category.LARGE), OLDER(Category.OLDER), HEALTH(null) }

private data class ReviewedDownload(val item: DownloadItem, val health: DownloadFileHealth)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StorageDownloadReviewScreen(
    records: List<DownloadItem>, onBack: () -> Unit, startWithHealth: Boolean = false,
) {
    var duplicatesOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current.applicationContext
    var category by remember(startWithHealth) { mutableStateOf(if (startWithHealth) ReviewCategory.HEALTH else ReviewCategory.LARGE) }
    var threshold by remember { mutableStateOf(100) }
    var days by remember { mutableStateOf(30) }
    var revision by remember { mutableIntStateOf(0) }
    if (duplicatesOpen) {
        BackHandler { duplicatesOpen = false }
        StorageDuplicateReviewScreen(records, onBack = { duplicatesOpen = false })
        return
    }
    // A download progress tick must not restart storage checks or move rows. Refresh
    // intentionally, or capture the first available snapshot after the library loads.
    val checkedRecords = remember(revision, records.isEmpty()) { records.toList() }
    val selectedCategory = category
    val minimumBytes = threshold * MIB
    val selectedDays = days
    val result by produceState<List<ReviewedDownload>?>(
        null, checkedRecords, revision, selectedCategory, minimumBytes, selectedDays,
    ) {
        value = null
        val cutoff = System.currentTimeMillis() - selectedDays * DAY_MS
        value = coroutineScope {
            val signal = CancellationSignal()
            val watchdog = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                try {
                    delay(FILE_REVIEW_TIMEOUT_MS)
                } finally {
                    signal.cancel()
                }
            }
            try {
                runInterruptible(Dispatchers.IO) {
                    val byId = checkedRecords.associateBy(DownloadItem::id)
                    val ids = selectedCategory.triage?.let { triage ->
                        val candidates = checkedRecords.map {
                            StorageDownloadTriagePolicy.Record(
                                it.id, present = it.output.isNotBlank(), completed = it.state == "COMPLETE",
                                knownBytes = it.bytes.takeIf { count -> count > 0 },
                                completedAtEpochMillis = it.completedAtEpochMillis,
                            )
                        }
                        StorageDownloadTriagePolicy.select(candidates, StorageDownloadTriagePolicy.Options(
                            category = triage, minimumBytes = minimumBytes,
                            completedAtOrBeforeEpochMillis = cutoff,
                        ))
                    } ?: checkedRecords.asSequence()
                        .filter { it.state == "COMPLETE" && it.output.isNotBlank() }
                        .sortedWith(compareByDescending<DownloadItem> { it.completedAtEpochMillis }.thenBy { it.id })
                        .distinctBy { it.id }
                        .take(StorageDownloadTriagePolicy.MAX_RESULTS).map { it.id }.toList()
                    // Resolve only the selected registered outputs; never walk a folder or read files.
                    val rows = ids.mapNotNull { id ->
                        ensureActive()
                        val item = byId[id] ?: return@mapNotNull null
                        ReviewedDownload(item, inspectDownloadFile(context, item, signal))
                    }
                    if (selectedCategory == ReviewCategory.HEALTH) rows.sortedBy { it.health.ordinal } else rows
                }
            } finally {
                watchdog.cancel()
            }
        }
    }
    val dateFormat = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    Column(Modifier.fillMaxSize()) {
        com.reivex.browser.settings.SettingsHeader("Revisar downloads", "Arquivos de downloads concluídos", onBack) {
            TextButton(enabled = result != null, onClick = { revision++ }) { Text("Atualizar") }
        }
        FlowRow(Modifier.padding(horizontal = 16.dp)) {
            FilterChip(selected = category == ReviewCategory.LARGE, onClick = { category = ReviewCategory.LARGE }, label = { Text("Grandes") })
            FilterChip(selected = category == ReviewCategory.OLDER, onClick = { category = ReviewCategory.OLDER },
                label = { Text("Antigos") }, modifier = Modifier.padding(start = 8.dp))
            FilterChip(selected = category == ReviewCategory.HEALTH, onClick = { category = ReviewCategory.HEALTH },
                label = { Text("Verificação") }, modifier = Modifier.padding(start = 8.dp))
            TextButton(onClick = { duplicatesOpen = true }, modifier = Modifier.padding(start = 8.dp)) { Text("Duplicados") }
        }
        if (category != ReviewCategory.HEALTH) FlowRow(Modifier.padding(horizontal = 16.dp)) {
            if (category == ReviewCategory.LARGE) listOf(50, 100, 500).forEach { limit ->
                FilterChip(selected = limit == threshold, onClick = { threshold = limit }, label = { Text("$limit MiB") },
                    modifier = Modifier.padding(end = 6.dp))
            } else listOf(30, 90, 180).forEach { limit ->
                FilterChip(selected = limit == days, onClick = { days = limit }, label = { Text("$limit dias") },
                    modifier = Modifier.padding(end = 6.dp))
            }
        }
        if (category == ReviewCategory.OLDER) Text("Só entram downloads com data de conclusão registrada.",
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        if (category == ReviewCategory.HEALTH) Text(
            "Verifica até 200 downloads recentes. Tamanho igual não garante que o conteúdo seja o mesmo.",
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
        val rows = result
        if (rows == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (rows.isEmpty()) Text("Nenhum download concluído encontrado com esse filtro.", Modifier.padding(16.dp))
        else LazyColumn(Modifier.weight(1f)) {
            items(rows, key = { it.item.id }) { (item, health) ->
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(16.dp)),
                    headlineContent = { Text(item.name) },
                    supportingContent = {
                        val details = listOfNotNull(
                            item.bytes.takeIf { it > 0 }?.let { Formatter.formatFileSize(context, it) },
                            item.completedAtEpochMillis?.let { dateFormat.format(Date(it)) },
                        ).joinToString(" · ")
                        Column {
                            if (details.isNotEmpty()) Text(details)
                            Text(health.label())
                        }
                    },
                )
            }
        }
    }
}

internal fun DownloadFileHealth.label(): String = when (this) {
    DownloadFileHealth.MISSING_LOCAL -> "Arquivo não encontrado no local original"
    DownloadFileHealth.MOVED_OR_RENAMED -> "Arquivo movido ou renomeado no armazenamento"
    DownloadFileHealth.ACCESS_DENIED -> "Sem permissão para acessar o arquivo"
    DownloadFileHealth.SIZE_CHANGED -> "Tamanho diferente do registrado na conclusão"
    DownloadFileHealth.INDETERMINATE -> "Não foi possível verificar o acesso ao arquivo"
    DownloadFileHealth.NOT_CHECKED -> "Não verificado nesta consulta"
    DownloadFileHealth.SAME_SIZE -> "Mesmo tamanho registrado"
    DownloadFileHealth.SIZE_UNAVAILABLE -> "Arquivo acessível, tamanho não comparado"
}
