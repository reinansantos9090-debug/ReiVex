package com.reivex.browser.medialibrary.inspection

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

@Composable
internal fun MediaSubtitleExportScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var pendingPicker by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf<Uri?>(null) }
    var inspection by remember { mutableStateOf<LocalSubtitleExport.Inspection?>(null) }
    var prepared by remember { mutableStateOf<LocalSubtitleExport.Prepared?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    fun runWork(action: suspend () -> Unit) {
        working = true
        message = null
        scope.launch {
            try {
                action()
            } catch (_: TimeoutCancellationException) {
                message = "O arquivo ultrapassou o tempo disponível para a operação."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: MatroskaSubtitleExport.Rejected) {
                message = when (error.reason) {
                    MatroskaSubtitleExport.Reason.INVALID_CONTAINER -> "O arquivo Matroska é inválido ou usa uma estrutura incompatível."
                    MatroskaSubtitleExport.Reason.UNSUPPORTED_TIMING -> "A faixa usa texto ou marcações de tempo incompatíveis com a exportação."
                    MatroskaSubtitleExport.Reason.EMPTY_TRACK -> "A faixa não contém legendas para exportar."
                    MatroskaSubtitleExport.Reason.LIMIT -> "O arquivo ou a faixa ultrapassou os limites da exportação."
                    MatroskaSubtitleExport.Reason.CHANGED_TRACK -> "O arquivo mudou. Escolha-o novamente antes de exportar."
                }
            } catch (_: SecurityException) {
                message = "Use um documento autorizado no armazenamento local do Android."
            } catch (_: Exception) {
                message = "Não foi possível concluir a operação. Confira o arquivo ou escolha outro local."
            } finally {
                working = false
            }
        }
    }

    val destinationPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { response ->
        pendingPicker = false
        val staged = prepared
        prepared = null
        val destination = response.data?.data
        if (response.resultCode == Activity.RESULT_OK && destination != null && staged != null && !working) {
            runWork {
                LocalSubtitleExport.save(context, destination, staged)
                message = "Legenda SRT salva."
            }
        } else if (response.resultCode == Activity.RESULT_OK) {
            message = "O preparo da legenda foi interrompido. Escolha a faixa novamente antes de salvar."
        }
    }
    val sourcePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { response ->
        pendingPicker = false
        val selection = response.data?.data
        if (response.resultCode == Activity.RESULT_OK && selection != null && !working) {
            source = null
            inspection = null
            runWork {
                inspection = LocalSubtitleExport.inspect(context, selection)
                source = selection
            }
        }
    }

    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize()) {
        VexScreenHeader("Exportar legenda", onBack = onBack)
        LazyColumn(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                VexSectionLabel("Arquivo de origem", "Exporte uma faixa de texto UTF-8 de um MKV local para SRT. Faixas de imagem, ASS e outros formatos não são compatíveis.")
            }
            item {
                Button(enabled = !working && !pendingPicker, onClick = {
                    message = null
                    pendingPicker = true
                    try {
                        sourcePicker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        })
                    } catch (_: ActivityNotFoundException) {
                        pendingPicker = false
                        message = "O seletor de arquivos do Android não está disponível."
                    }
                }) { Text("Escolher arquivo MKV") }
            }
            if (working) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            message?.let { status -> item { Text(status) } }
            val details = inspection
            val selectedFile = source
            if (details != null && selectedFile != null) {
                item { VexSectionLabel("Faixas disponíveis") }
                if (details.tracks.isEmpty()) item { Text("Este arquivo não tem uma faixa de texto compatível.") }
                items(details.tracks, key = { it.number }) { track ->
                    FilledTonalButton(enabled = !working && !pendingPicker, onClick = {
                        runWork {
                            val staged = LocalSubtitleExport.prepare(context, selectedFile, details, track)
                            prepared = staged
                            pendingPicker = true
                            try {
                                destinationPicker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                    addCategory(Intent.CATEGORY_OPENABLE)
                                    type = "application/x-subrip"
                                    putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                                    putExtra(Intent.EXTRA_TITLE, "legenda-faixa-${track.number}.srt")
                                })
                            } catch (_: ActivityNotFoundException) {
                                prepared = null
                                pendingPicker = false
                                message = "O seletor de destino não está disponível."
                            }
                        }
                    }) { Text("Exportar faixa ${track.number} · ${track.language ?: "idioma não informado"}") }
                }
            }
        }
    }
}
