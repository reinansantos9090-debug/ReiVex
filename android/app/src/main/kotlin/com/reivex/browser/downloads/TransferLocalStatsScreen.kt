package com.reivex.browser.downloads

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.portability.PortableBackupPage
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun TransferLocalStatsScreen(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val store = remember(app) { DownloadStore(app) }
    var days by remember { mutableIntStateOf(7) }
    var revision by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf<List<TransferCatalogEntry>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(store, revision) {
        failed = false
        try {
            rows = withContext(Dispatchers.IO) {
                store.ready()
                store.all().filterNot { it.state == "CANCELLED" }.map {
                    TransferCatalogEntry(it.json.optLong("created"), it.bytes, it.state == "COMPLETE",
                        DownloadCategory.from(it.mime, it.name))
                }
            }
            now = System.currentTimeMillis()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { failed = true }
    }
    val totals = remember(rows, days, now) {
        rows?.let { transferCatalogTotals(it, if (days == 0) null else now - days * 86_400_000L, now) }
    }
    PortableBackupPage("Estatísticas dos downloads", onBack) {
        VexSectionLabel("Dados do catálogo")
        Text("Dados locais do catálogo de downloads por link, agrupados pela data da inclusão. Não mede o tráfego de rede nem conta torrents ou registros removidos.")
        VexSectionLabel("Período")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(7, 30, 0).forEach { option ->
                FilterChip(selected = days == option, onClick = { days = option },
                    label = { Text(if (option == 0) "Tudo" else "$option dias") })
            }
        }
        if (failed) Text("Não foi possível atualizar o catálogo.", color = MaterialTheme.colorScheme.error)
        if (totals == null && !failed) LinearProgressIndicator(Modifier.fillMaxWidth())
        totals?.let { total ->
            VexSectionLabel("Resumo")
            if (total.items == 0) Text("Sem registros no período.")
            else {
                Text("${total.complete} concluídos de ${total.items}", style = MaterialTheme.typography.titleLarge)
                Text("${Formatter.formatFileSize(app, total.bytes)} registrados como baixados")
                VexSectionLabel("Por categoria")
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    total.byCategory.entries.sortedByDescending { it.value }.forEach { (category, bytes) ->
                        Text("${category.label}: ${Formatter.formatFileSize(app, bytes)}")
                    }
                }
            }
        }
        OutlinedButton(onClick = { revision++ }) { Text("Atualizar") }
    }
}
