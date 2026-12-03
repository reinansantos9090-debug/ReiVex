package com.reivex.browser.activity.monitoring

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun MonitorDialog(githubRecording: Boolean, dismiss: () -> Unit) {
    val context = LocalContext.current
    val monitor = remember(context) { PublicActivityMonitor.get(context) }
    val entries by monitor.repositories.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun execute(action: suspend () -> Unit) {
        busy = true
        message = null
        scope.launch {
            try { action() }
            catch (c: CancellationException) { throw c }
            catch (e: IllegalArgumentException) { message = e.message }
            catch (_: Exception) { message = "Não foi possível salvar ou verificar o acompanhamento." }
            finally { busy = false }
        }
    }
    LaunchedEffect(monitor) {
        try { monitor.load() }
        catch (c: CancellationException) { throw c }
        catch (_: Exception) { message = "Não foi possível ler o acompanhamento salvo." }
    }

    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Acompanhar GitHub público") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Consulta sem conta, em torno de duas vezes por dia. Registra somente novos itens observados após a primeira consulta, sem prometer histórico completo.")
                if (!githubRecording) Text("Pausado porque GitHub está desativado no registro de atividades.")
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                entries.forEach { entry ->
                    Text(entry.slug, style = MaterialTheme.typography.titleMedium)
                    if (entry.checkedAt > 0) Text("Última consulta: ${DateFormat.getDateTimeInstance().format(Date(entry.checkedAt))}")
                    if (entry.status.isNotEmpty()) Text(entry.status)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton({ execute { monitor.checkSelected(entry.slug) } }, enabled = githubRecording && !busy) {
                            Text("Verificar agora")
                        }
                        TextButton({ execute { monitor.disable(entry.slug) } }, enabled = !busy) {
                            Text("Parar")
                        }
                    }
                }
                if (entries.size < PublicActivityMonitor.MAX_REPOSITORIES) {
                    OutlinedTextField(text, { text = it.take(140) }, label = { Text("dono/repositório") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = githubRecording && !busy)
                    TextButton(onClick = {
                        execute {
                            val slug = normalizedPublicRepo(text) ?: return@execute
                            monitor.enable(slug)
                            text = ""
                            monitor.checkSelected(slug)
                        }
                    }, enabled = githubRecording && !busy && normalizedPublicRepo(text) != null) { Text("Acompanhar repositório") }
                }
            }
        },
        confirmButton = { TextButton(dismiss) { Text("Fechar") } },
    )
}
