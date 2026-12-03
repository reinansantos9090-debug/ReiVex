package com.reivex.browser.dashboard

import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reivex.browser.R
import com.reivex.browser.downloads.DownloadItem
import com.reivex.browser.downloads.DownloadSnapshots
import com.reivex.browser.downloads.DownloadStore
import com.reivex.browser.downloads.ReiVexPreferences
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class DownloadHubTotals(
    val active: Int = 0, val queued: Int = 0, val needsReview: Int = 0,
    val completed: Int = 0, val bytesPerSecond: Long = 0,
)

internal fun downloadHubTotals(items: List<DownloadItem>): DownloadHubTotals {
    var active = 0
    var queued = 0
    var needsReview = 0
    var completed = 0
    var rate = 0L
    for (item in items) {
        when (item.state) {
            "DOWNLOADING" -> {
                active++
                val measured = item.json.optLong("speed").coerceAtLeast(0)
                rate += measured.coerceAtMost(Long.MAX_VALUE - rate)
            }
            "QUEUED", "WAITING", "VERIFYING", "SAVING" -> queued++
            "PAUSED", "ERROR", "CORRUPT" -> needsReview++
            "COMPLETE" -> completed++
        }
    }
    return DownloadHubTotals(active, queued, needsReview, completed, rate)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DownloadFocusHub(go: (Destination) -> Unit) {
    val context = LocalContext.current.applicationContext
    val items by DownloadSnapshots.items.collectAsStateWithLifecycle()
    val totals = remember(items) { downloadHubTotals(items) }
    var ready by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var wifiOnly by remember { mutableStateOf<Boolean?>(null) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(context, reload) {
        failed = false
        try {
            withContext(Dispatchers.IO) {
                val store = DownloadStore(context)
                store.ready()
                DownloadSnapshots.items.value = store.all()
            }
            ready = true
            wifiOnly = try {
                ReiVexPreferences(context).getPreference("downloads.wifi_only", "false") == "true"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 760.dp).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item("title") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Image(painterResource(R.drawable.ic_reivex_launcher), contentDescription = "ReiVex",
                        modifier = Modifier.size(44.dp))
                    Text("Central de downloads", style = MaterialTheme.typography.headlineLarge)
                    Text("Navegue, reúna links e organize suas transferências.",
                        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { go(Destination.BATCH) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Destination.BATCH.icon, null, modifier = Modifier.padding(end = 8.dp))
                            Text("Importar links")
                        }
                        OutlinedButton(onClick = { go(Destination.MORE) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("Ferramentas")
                        }
                    }
                }
            }
            item("queue") {
                Spacer(Modifier.height(16.dp))
                VexSectionLabel("Visão geral da fila")
                val description = when {
                    failed -> "Não foi possível ler a fila."
                    !ready -> "Lendo a fila…"
                    items.isEmpty() -> "Nenhuma transferência registrada"
                    else -> "${totals.active} baixando · ${totals.queued} na fila ou em preparação"
                }
                ListItem(
                    headlineContent = { Text(description, style = MaterialTheme.typography.titleMedium) },
                    supportingContent = {
                        if (ready && items.isNotEmpty()) {
                            val speed = if (totals.bytesPerSecond > 0) {
                                Formatter.formatShortFileSize(context, totals.bytesPerSecond) + "/s no total"
                            } else null
                            Text(listOfNotNull("${totals.needsReview} para revisar", speed).joinToString(" · "))
                        } else if (failed) Text("Toque para tentar ler os dados novamente.")
                    },
                    leadingContent = { Icon(Destination.TRANSFER.icon, null, tint = MaterialTheme.colorScheme.primary) },
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable {
                        if (failed) reload++ else go(Destination.DOWNLOADS)
                    },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            item("files") {
                HubLink(Destination.FILES, if (ready) "${totals.completed} arquivos concluídos no histórico"
                    else "Arquivos concluídos", go)
            }
            item("network") {
                HubLink(Destination.SETTINGS, when (wifiOnly) {
                    true -> "Somente Wi-Fi ativo para downloads"
                    false -> "Downloads permitidos em Wi-Fi e outras redes"
                    null -> "Controle de rede, conexão e armazenamento"
                }, go, title = "Rede e preferências")
            }
        }
    }
}

@Composable
private fun HubLink(
    destination: Destination, subtitle: String, go: (Destination) -> Unit,
    title: String = destination.label,
) {
    ListItem(
        headlineContent = { Text(title, style = MaterialTheme.typography.titleMedium) },
        supportingContent = { Text(subtitle) },
        leadingContent = { Icon(destination.icon, null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { go(destination) },
    )
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}
