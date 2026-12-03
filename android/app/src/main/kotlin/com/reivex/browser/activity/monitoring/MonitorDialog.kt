package com.reivex.browser.activity.monitoring

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PublicActivityMonitorScreen(githubRecording: Boolean, onBack: () -> Unit) {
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

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        VexScreenHeader(title = "Acompanhar GitHub", onBack = onBack)
        Column(
            Modifier.widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            VexSectionLabel("Repositórios públicos",
                "Consulta sem conta cerca de duas vezes por dia. Registra apenas novos itens observados após a primeira consulta.")
            if (!githubRecording) Text("Pausado porque GitHub está desativado no registro de atividades.")
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            entries.forEach { entry ->
                Text(entry.slug, style = MaterialTheme.typography.titleMedium)
                if (entry.checkedAt > 0) Text("Última consulta: ${DateFormat.getDateTimeInstance().format(Date(entry.checkedAt))}")
                if (entry.status.isNotEmpty()) Text(entry.status)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
    }
}
