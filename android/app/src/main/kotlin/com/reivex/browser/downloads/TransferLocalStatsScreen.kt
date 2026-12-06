package com.reivex.browser.downloads

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reivex.browser.portability.PortableBackupPage
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TransferLocalStatsScreen(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val store = remember(app) { DownloadStore(app) }
    val requestCount by DownloadHttp.transferRequestGauge.activeRequestCount.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var pendingReport by remember { mutableStateOf<String?>(null) }
    var savingReport by remember { mutableStateOf(false) }
    var reportMessage by remember { mutableStateOf<String?>(null) }
    val saveReport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val report = pendingReport
        pendingReport = null
        if (uri != null && report != null) {
            savingReport = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                        requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { stream ->
                            stream.write(report.toByteArray(Charsets.UTF_8))
                        }
                    }
                    reportMessage = "Resumo salvo no local escolhido."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    reportMessage = "Não foi possível salvar o resumo."
                } finally {
                    savingReport = false
                }
            }
        }
    }
    var days by remember { mutableIntStateOf(7) }
    var bodyDays by remember { mutableIntStateOf(7) }
    var bodyTotals by remember { mutableStateOf<DownloadBodyByteTotals?>(null) }
    var bodyFailed by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf<List<TransferCatalogEntry>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(store, revision) {
        rows = null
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
        bodyTotals = null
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
        val readyToExport = (failed || totals != null) && (bodyFailed || bodyTotals != null) &&
            (totals != null || bodyTotals != null)
        OutlinedButton(enabled = readyToExport && pendingReport == null && !savingReport, onClick = {
            reportMessage = null
            pendingReport = renderTransferLocalStatsReport(totals, days, bodyTotals, bodyDays)
            try { saveReport.launch("reivex-resumo-downloads.txt") }
            catch (_: ActivityNotFoundException) {
                pendingReport = null
                reportMessage = "Não há um seletor de arquivos disponível."
            }
        }) { Text(if (savingReport) "Salvando…" else "Salvar resumo em TXT") }
        Text("A exportação inclui apenas totais dos períodos selecionados, sem links, nomes ou credenciais.",
            style = MaterialTheme.typography.bodySmall)
        reportMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        OutlinedButton(onClick = { revision++ }) { Text("Atualizar") }
    }
}
