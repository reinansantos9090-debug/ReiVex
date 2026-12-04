package com.reivex.browser.dashboard

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reivex.browser.downloads.DownloadItem
import com.reivex.browser.downloads.DownloadSnapshots
import com.reivex.browser.downloads.DownloadStore
import com.reivex.browser.downloads.ReiVexPreferences
import com.reivex.browser.ui.components.VexSectionLabel
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexNavigationRow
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
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item("title") { VexScreenHeader("Central de downloads") }
            item("queue") {
                VexSectionLabel("Transferências", modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                val title = when {
                    failed -> "Não foi possível ler a fila"
                    !ready -> "Lendo a fila…"
                    items.isEmpty() -> "Nenhuma transferência registrada"
                    else -> "${totals.active} baixando · ${totals.queued} na fila"
                }
                val detail = when {
                    failed -> "Toque para tentar novamente."
                    ready && items.isNotEmpty() -> {
                        val speed = totals.bytesPerSecond.takeIf { it > 0 }?.let {
                            Formatter.formatShortFileSize(context, it) + "/s no total"
                        }
                        listOfNotNull("${totals.needsReview} para revisar", speed).joinToString(" · ")
                    }
                    else -> "Abrir a fila de downloads"
                }
                VexNavigationRow(Destination.TRANSFER.icon, title, detail) {
                    if (failed) reload++ else go(Destination.TRANSFER)
                }
                VexNavigationRow(Destination.FILES.icon, "Arquivos", if (ready)
                    "${totals.completed} downloads concluídos" else "Arquivos concluídos") { go(Destination.FILES) }
            }
            item("shortcuts") {
                VexSectionLabel("Atalhos", modifier = Modifier.padding(horizontal = 16.dp).padding(top = 16.dp, bottom = 8.dp))
                VexNavigationRow(Destination.BATCH.icon, "Importar links", "Adicione vários endereços de uma vez.") {
                    go(Destination.BATCH)
                }
                VexNavigationRow(Destination.TOOLS.icon, "Ferramentas", "Agendamentos, verificação e conexão local.") {
                    go(Destination.TOOLS)
                }
                VexNavigationRow(Destination.SETTINGS.icon, "Rede e preferências", when (wifiOnly) {
                    true -> "Somente Wi-Fi ativo para downloads"
                    false -> "Downloads permitidos em Wi-Fi e outras redes"
                    null -> "Controle de rede, conexão e armazenamento"
                }) { go(Destination.SETTINGS) }
            }
        }
    }
}
