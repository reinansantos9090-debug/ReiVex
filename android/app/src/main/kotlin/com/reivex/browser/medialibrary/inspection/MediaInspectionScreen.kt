package com.reivex.browser.medialibrary.inspection

import androidx.compose.foundation.background
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun MediaInspectionScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var subtitleExport by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<LocalMediaInspector.Result?>(null) }
    var pickerError by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { response ->
        choosing = false
        val uri = response.data?.data
        if (response.resultCode == android.app.Activity.RESULT_OK && uri != null && !loading) {
            loading = true
            result = null
            scope.launch {
                try {
                    result = withContext(Dispatchers.IO) { LocalMediaInspector.inspect(context, uri) }
                } finally {
                    loading = false
                }
            }
        }
    }
    if (subtitleExport) {
        MediaSubtitleExportScreen(onBack = { subtitleExport = false })
        return
    }
    Column(Modifier.fillMaxSize()) {
        VexScreenHeader("Informações da mídia", onBack = onBack)
        Button(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            enabled = !loading && !choosing,
            onClick = {
                pickerError = false
                choosing = true
                try {
                    picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "video/*"))
                        putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    })
                } catch (_: android.content.ActivityNotFoundException) {
                    choosing = false
                    pickerError = true
                }
            },
        ) { Text("Escolher áudio ou vídeo") }
        androidx.compose.material3.OutlinedButton(
            modifier = Modifier.padding(horizontal = 16.dp),
            enabled = !loading && !choosing,
            onClick = { subtitleExport = true },
        ) { Text("Exportar legenda de MKV") }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (pickerError) Text("O seletor de arquivos do Android não está disponível.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
        when (val current = result) {
            null -> if (!loading && !pickerError) Text(
                "Consulte os dados que o Android consegue ler em um arquivo local. O arquivo não será alterado.",
                Modifier.padding(16.dp),
            )
            is LocalMediaInspector.Result.Failed -> Text(
                when (current.reason) {
                    LocalMediaInspector.Failure.INVALID_SELECTION -> "Escolha um arquivo no armazenamento local do Android."
                    LocalMediaInspector.Failure.ACCESS_DENIED -> "O Android não concedeu acesso de leitura a este arquivo."
                    LocalMediaInspector.Failure.NO_AUDIO_VIDEO_TRACKS -> "O Android não encontrou faixas compatíveis de áudio ou vídeo."
                    LocalMediaInspector.Failure.READ_FAILED -> "O Android não conseguiu ler as informações deste arquivo."
                },
                Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.error,
            )
            is LocalMediaInspector.Result.Success -> {
                val info = current.inspection
                LazyColumn(
                    modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            VexSectionLabel("Arquivo")
                            info.containerMime?.let { Text("Tipo do arquivo: $it") }
                            info.durationMs?.let { Text("Duração: ${displayInspectionDuration(it)}") }
                            if (info.containerMetadataUnavailable) Text("O Android não informou o tipo do arquivo.")
                        }
                    }
                    item { VexSectionLabel("Faixas identificadas") }
                    items(info.tracks, key = { it.index }) { track ->
                        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.medium).padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val kind = if (track.mime.startsWith("video/", ignoreCase = true)) "Vídeo" else "Áudio"
                            Text("$kind • Faixa ${track.index + 1}", style = MaterialTheme.typography.titleSmall)
                            Text(track.mime)
                            LocalMediaInspectionPolicy.codecLabel(track.mime)?.let { Text("Codec: $it") }
                            track.language?.let { Text("Idioma informado: $it") }
                            track.frameRate?.let { Text("Taxa de quadros informada: ${displayInspectionFrameRate(it)} fps") }
                            track.colorTransfer?.let { transfer ->
                                Text("Transferência de cor: " + when (transfer) {
                                    LocalMediaInspectionPolicy.ColorTransfer.LINEAR -> "Linear"
                                    LocalMediaInspectionPolicy.ColorTransfer.SDR -> "SDR"
                                    LocalMediaInspectionPolicy.ColorTransfer.PQ -> "PQ / ST 2084 (sinal HDR)"
                                    LocalMediaInspectionPolicy.ColorTransfer.HLG -> "HLG (sinal HDR)"
                                })
                            }
                            if (track.width != null && track.height != null) Text("${track.width} × ${track.height} px")
                            track.channels?.let { Text("Canais: $it") }
                            track.sampleRateHz?.let { Text("Taxa de amostragem: $it Hz") }
                            track.bitrateBps?.let { Text("Taxa de bits: $it bit/s") }
                            track.durationMs?.let { Text("Duração da faixa: ${displayInspectionDuration(it)}") }
                        }
                    }
                    if (info.tracksTruncated || info.unreadableTrackCount > 0) {
                        item { Text("O Android não exibiu todas as faixas.") }
                    }
                }
            }
        }
    }
}

private fun displayInspectionDuration(ms: Long): String {
    val seconds = ms / 1_000
    return "${seconds / 3_600}:${(seconds / 60 % 60).toString().padStart(2, '0')}:${(seconds % 60).toString().padStart(2, '0')}"
}

internal fun displayInspectionFrameRate(value: Double): String =
    java.math.BigDecimal.valueOf(value).setScale(3, java.math.RoundingMode.HALF_UP)
        .stripTrailingZeros().toPlainString()
