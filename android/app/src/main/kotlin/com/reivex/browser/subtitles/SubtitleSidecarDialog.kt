package com.reivex.browser.subtitles

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.downloads.DownloadItem
import com.reivex.browser.downloads.DownloadScheduling
import com.reivex.browser.downloads.DownloadSnapshots
import com.reivex.browser.downloads.DownloadStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Explicit sidecar flow: the user selects a completed video and pastes a direct
 * subtitle URL. There is no provider search, background lookup or media metadata
 * transmission. This dialog is intentionally kept independent of screen routing.
 */
@Composable
fun SubtitleSidecarDialog(item: DownloadItem, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var subtitleUrl by remember(item.id) { mutableStateOf("") }
    var language by remember(item.id) { mutableStateOf("") }
    var error by remember(item.id) { mutableStateOf<String?>(null) }
    var queuedName by remember(item.id) { mutableStateOf<String?>(null) }
    var busy by remember(item.id) { mutableStateOf(false) }

    val folder = remember(item.id) { SubtitleDownloadIntegration.accessibleVideoFolder(context, item) }
    val isVideo = remember(item.id, item.mime, item.name) {
        item.mime.substringBefore(';').startsWith("video/", ignoreCase = true) ||
            item.name.substringAfterLast('.', "").lowercase() in setOf(
                "mp4", "mkv", "webm", "avi", "mov", "m4v", "ts", "3gp", "wmv", "flv", "mpeg", "mpg",
            )
    }
    val valid = remember(subtitleUrl, item.name, language) {
        SubtitleSidecarPolicy.directSubtitle(subtitleUrl, item.name, language)
    }

    VexAlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (queuedName == null) "Adicionar legenda" else "Legenda adicionada") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (queuedName == null) {
                    Text("Vídeo: ${item.name}", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = subtitleUrl,
                        onValueChange = { subtitleUrl = it; error = null },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Link direto da legenda") },
                        placeholder = { Text("https://…/legenda.srt") },
                        singleLine = true,
                        enabled = !busy,
                    )
                    OutlinedTextField(
                        value = language,
                        onValueChange = { language = it; error = null },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Idioma (opcional)") },
                        placeholder = { Text("pt-BR") },
                        singleLine = true,
                        enabled = !busy,
                    )
                    Text(
                        text = valid?.let { "Nome do arquivo: ${it.outputName}" }
                            ?: "Formatos aceitos: SRT, VTT, ASS, SSA e TTML.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = if (folder.isNotBlank()) {
                            "A pasta selecionada para este vídeo ainda tem permissão e será reutilizada."
                        } else {
                            "A pasta do vídeo não está acessível. A legenda será salva no destino padrão do ReiVex, que pode não ser a mesma pasta física do vídeo."
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "O ReiVex não pesquisa provedores nem envia o nome ou hash do vídeo. Como nos downloads HTTP normais, cookies do ReiVex válidos para o site do link podem ser enviados a esse site e, em redirecionamentos, ao respectivo destino autorizado.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                } else {
                    Text("${queuedName} foi adicionada à fila de downloads.")
                }
            }
        },
        confirmButton = {
            if (queuedName != null) {
                TextButton(onClick = onDismiss) { Text("Concluir") }
            } else {
                TextButton(
                    enabled = !busy && valid != null && item.state == "COMPLETE" && isVideo,
                    onClick = {
                        val request = SubtitleSidecarPolicy.directSubtitle(subtitleUrl, item.name, language)
                        if (!isVideo) {
                            error = "Escolha um arquivo de vídeo para associar a legenda."
                        } else if (item.state != "COMPLETE") {
                            error = "Escolha um vídeo concluído antes de adicionar a legenda."
                        } else if (request == null) {
                            error = "Informe um link direto HTTP(S) de legenda em formato compatível."
                        } else {
                            busy = true
                            error = null
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        SubtitleDownloadIntegration.enqueueUserProvidedUrl(
                                            store = DownloadStore(context.applicationContext),
                                            videoName = item.name,
                                            subtitleUrl = request.url,
                                            destination = folder,
                                            language = language,
                                        )
                                    }
                                    withContext(Dispatchers.IO) {
                                        DownloadSnapshots.refresh(context.applicationContext)
                                    }
                                    DownloadScheduling.schedule(context.applicationContext)
                                    queuedName = request.outputName
                                } catch (failure: Exception) {
                                    error = failure.message?.takeIf(String::isNotBlank)
                                        ?: "Não foi possível adicionar a legenda à fila."
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    },
                ) {
                    if (busy) CircularProgressIndicator(modifier = Modifier.padding(end = 8.dp))
                    Text("Adicionar à fila")
                }
            }
        },
        dismissButton = {
            if (queuedName == null) TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancelar") }
        },
    )
}
