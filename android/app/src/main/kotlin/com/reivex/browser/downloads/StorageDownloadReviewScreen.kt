package com.reivex.browser.downloads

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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val MIB = 1_048_576L
private const val DAY_MS = 86_400_000L

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StorageDownloadReviewScreen(records: List<DownloadItem>, onBack: () -> Unit) {
    var duplicatesOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current.applicationContext
    var category by remember { mutableStateOf(Category.LARGE) }
    var threshold by remember { mutableStateOf(100) }
    var days by remember { mutableStateOf(30) }
    var revision by remember { mutableIntStateOf(0) }
    if (duplicatesOpen) {
        BackHandler { duplicatesOpen = false }
        StorageDuplicateReviewScreen(records, onBack = { duplicatesOpen = false })
        return
    }
    val checkedRecords = remember(revision) { records.toList() }
    val result by produceState<List<DownloadItem>?>(null, revision, category, threshold, days) {
        value = null
        val options = StorageDownloadTriagePolicy.Options(
            category = category,
            minimumBytes = threshold * MIB,
            completedAtOrBeforeEpochMillis = System.currentTimeMillis() - days * DAY_MS,
        )
        value = withContext(Dispatchers.IO) {
            val candidates = checkedRecords.map {
                StorageDownloadTriagePolicy.Record(
                    it.id, present = it.output.isNotBlank(), completed = it.state == "COMPLETE",
                    knownBytes = it.bytes.takeIf { byteCount -> byteCount > 0 },
                    completedAtEpochMillis = it.completedAtEpochMillis,
                )
            }
            val byId = checkedRecords.associateBy(DownloadItem::id)
            // Rank first, then verify read access to at most 200 matched download outputs.
            // No directory walks, broad grants or removals.
            StorageDownloadTriagePolicy.select(candidates, options).mapNotNull { id ->
                ensureActive()
                val item = byId[id] ?: return@mapNotNull null
                item.takeIf { runCatching { completedFileUri(context, item) }.getOrNull() != null }
            }
        }
    }
    val dateFormat = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    Column(Modifier.fillMaxSize()) {
        VexScreenHeader("Revisar downloads", "Arquivos concluídos e acessíveis", onBack) {
            TextButton(enabled = result != null, onClick = { revision++ }) { Text("Atualizar") }
        }
        FlowRow(Modifier.padding(horizontal = 16.dp)) {
            FilterChip(selected = category == Category.LARGE, onClick = { category = Category.LARGE }, label = { Text("Grandes") })
            FilterChip(selected = category == Category.OLDER, onClick = { category = Category.OLDER },
                label = { Text("Antigos") }, modifier = Modifier.padding(start = 8.dp))
            TextButton(onClick = { duplicatesOpen = true }, modifier = Modifier.padding(start = 8.dp)) { Text("Duplicados") }
        }
        FlowRow(Modifier.padding(horizontal = 16.dp)) {
            if (category == Category.LARGE) listOf(50, 100, 500).forEach { limit ->
                FilterChip(selected = limit == threshold, onClick = { threshold = limit }, label = { Text("$limit MiB") },
                    modifier = Modifier.padding(end = 6.dp))
            } else listOf(30, 90, 180).forEach { limit ->
                FilterChip(selected = limit == days, onClick = { days = limit }, label = { Text("$limit dias") },
                    modifier = Modifier.padding(end = 6.dp))
            }
        }
        if (category == Category.OLDER) Text("Só entram downloads com data de conclusão registrada.",
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        val rows = result
        if (rows == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (rows.isEmpty()) Text("Nenhum arquivo acessível encontrado com esse filtro.", Modifier.padding(16.dp))
        else LazyColumn(Modifier.weight(1f)) {
            items(rows, key = { it.id }) { item ->
                ListItem(
                    headlineContent = { Text(item.name) },
                    supportingContent = { Text(listOfNotNull(
                        item.bytes.takeIf { it > 0 }?.let { Formatter.formatFileSize(context, it) },
                        item.completedAtEpochMillis?.let { dateFormat.format(Date(it)) },
                    ).joinToString(" · ")) },
                )
            }
        }
    }
}
