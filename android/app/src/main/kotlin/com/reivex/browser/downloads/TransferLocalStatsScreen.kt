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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reivex.browser.portability.PortableBackupPage
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun TransferLocalStatsScreen(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val store = remember(app) { DownloadStore(app) }
    val requestCount by DownloadHttp.transferRequestGauge.activeRequestCount.collectAsStateWithLifecycle()
    var days by remember { mutableIntStateOf(7) }
    var bodyDays by remember { mutableIntStateOf(7) }
    var bodyTotals by remember { mutableStateOf<DownloadBodyByteTotals?>(null) }
    var bodyFailed by remember { mutableStateOf(false) }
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
    LaunchedEffect(app, revision) {
        bodyFailed = false
        try {
            bodyTotals = withContext(Dispatchers.IO) { DownloadBodyStats.local(app).totals() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            bodyTotals = null
            bodyFailed = true
        }
    }
    val totals = remember(rows, days, now) {
        rows?.let { transferCatalogTotals(it, if (days == 0) null else now - days * 86_400_000L, now) }
    }
    PortableBackupPage("Estatísticas dos downloads", onBack) {
        VexSectionLabel("Transferências HTTP ao vivo")
        Text(
            when (requestCount) {
                0 -> "Nenhuma requisição em andamento"
                1 -> "1 requisição em andamento"
                else -> "$requestCount requisições em andamento"
            },
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            "Conta requisições e respostas de downloads HTTP diretos neste processo. " +
                "Não mede sockets, itens aguardando na fila, torrents nem transmissões HLS/DASH.",
            style = MaterialTheme.typography.bodySmall,
        )
        VexSectionLabel("Dados recebidos por HTTP")
        Text("Dados lidos pelo ReiVex durante downloads HTTP e HTTPS, incluindo WebDAV. Leituras repetidas contam novamente. Não inclui transmissões HLS/DASH, torrents, sondagens, cabeçalhos nem o tráfego de outros apps.")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1 to "Hoje", 7 to "7 dias", 30 to "30 dias").forEach { (option, label) ->
                FilterChip(selected = bodyDays == option, onClick = { bodyDays = option }, label = { Text(label) })
            }
        }
        if (bodyFailed) Text("Não foi possível consultar os dados recebidos.", color = MaterialTheme.colorScheme.error)
        else if (bodyTotals == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        bodyTotals?.let { totals ->
            val bytes = when (bodyDays) {
                1 -> totals.today
                7 -> totals.sevenDays
                else -> totals.thirtyDays
            }
            if (bytes == 0L) Text("Nenhuma leitura registrada no período.")
            else Text("${Formatter.formatFileSize(app, bytes)} lidos", style = MaterialTheme.typography.titleLarge)
        }
        Text("Os dias viram à meia-noite UTC. Esta tela mostra até 30 dias; o total mensal usa o período do calendário.",
            style = MaterialTheme.typography.bodySmall)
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
