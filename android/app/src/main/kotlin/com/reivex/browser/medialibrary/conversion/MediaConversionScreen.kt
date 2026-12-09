package com.reivex.browser.medialibrary.conversion

import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import android.content.ActivityNotFoundException
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import com.reivex.browser.downloads.DownloadFfmpegRemux
import com.reivex.browser.downloads.StreamOutputFormat
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Local SAF editor. Input codec support depends on Media3 and the device. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MediaConversionScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var input by rememberSaveable { mutableStateOf<Uri?>(null) }
    var mode by rememberSaveable { mutableStateOf(ConversionMode.MP4) }
    var start by rememberSaveable { mutableStateOf("0") }
    var end by rememberSaveable { mutableStateOf("") }
    var preset by rememberSaveable { mutableStateOf(CompressionPreset.BALANCED) }
    var bitrateKbps by rememberSaveable { mutableStateOf((CompressionPreset.BALANCED.defaultBitrateBps / 1_000).toString()) }
    var state by remember { mutableStateOf<ConversionState>(ConversionState.Idle) }
    var job by remember { mutableStateOf<Job?>(null) }
    var waitingForDestination by rememberSaveable { mutableStateOf(false) }
    val canEdit = job == null && !waitingForDestination
    val scope = rememberCoroutineScope()
    fun request() = ConversionRequest(mode, if (mode.lossless) 0L else (start.toLongOrNull() ?: -1L) * 1000,
        if (mode.lossless) null else end.takeIf(String::isNotBlank)?.let { (it.toLongOrNull() ?: -1L) * 1000 },
        preset, (bitrateKbps.toIntOrNull() ?: -1) * 1_000)
    suspend fun cleanExport(uri: Uri): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        runCatching {
            if (android.provider.DocumentsContract.isDocumentUri(context, uri))
                android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri)
            else context.contentResolver.delete(uri, null, null) > 0
        }.getOrDefault(false)
    }

    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        input = uri
        state = ConversionState.Idle
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mode.mime)) { destination ->
        val isPending = waitingForDestination
        waitingForDestination = false
        val target = destination ?: return@rememberLauncherForActivityResult
        val source = input
        if (!isPending || source == null || job != null) {
            state = ConversionState.Failed("O preparo da exportação foi interrompido. Confira as opções e tente novamente.")
            return@rememberLauncherForActivityResult
        }
        val sameDocument = source == target || runCatching {
            source.authority == target.authority &&
                android.provider.DocumentsContract.getDocumentId(source) == android.provider.DocumentsContract.getDocumentId(target)
        }.getOrDefault(false)
        if (sameDocument) { state = ConversionState.Failed("Escolha um destino diferente do arquivo original."); return@rememberLauncherForActivityResult }
        val request = request()
        request.validationError()?.let { state = ConversionState.Failed(it); return@rememberLauncherForActivityResult }
        state = ConversionState.Running(ConversionProgress(0, exporting = !mode.lossless))
        job = scope.launch {
            var newlyCreatedOutput = false
            try {
                newlyCreatedOutput = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(target)?.use { it.read() == -1 } == true
                }
                if (!newlyCreatedOutput) {
                    state = ConversionState.Failed("Escolha um novo arquivo de destino vazio. Nada foi sobrescrito.")
                    return@launch
                }
                val name = exportToSaf(context, source, target, request) { percent ->
                    state = ConversionState.Running(ConversionProgress(percent))
                }
                state = ConversionState.Succeeded(name)
            } catch (cancelled: CancellationException) {
                state = if (!newlyCreatedOutput || cleanExport(target)) ConversionState.Cancelled
                else ConversionState.Failed("Conversão cancelada. Pode restar uma cópia incompleta na pasta escolhida.")
                throw cancelled
            } catch (error: Exception) {
                state = ConversionState.Failed(if (!newlyCreatedOutput || cleanExport(target))
                    if (request.mode.lossless) "Não foi possível copiar todas as faixas para ${request.mode.extension.uppercase()}. Tente outro contêiner ou confira o arquivo e o espaço disponível."
                    else "Não foi possível converter este arquivo. Verifique o formato e o espaço disponível."
                    else "A conversão falhou. Pode restar uma cópia incompleta na pasta escolhida.")
            } finally { job = null }
        }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        com.reivex.browser.ui.components.VexScreenHeader("Converter mídia", "Crie uma cópia sem alterar o original", onBack = onBack)
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        VexSectionLabel("Arquivo de origem", "Os formatos disponíveis dependem dos codecs do aparelho.")
        OutlinedButton(onClick = { open.launch(arrayOf("video/*", "audio/*")) }, enabled = canEdit) {
            Text(if (input == null) "Escolher arquivo" else "Trocar arquivo")
        }
        if (input != null) Text("Arquivo selecionado")
        VexSectionLabel("Formato de saída")
        ConversionMode.entries.forEach { option ->
            Row(Modifier.fillMaxWidth().background(
                if (mode == option) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                MaterialTheme.shapes.medium,
            ).selectable(mode == option, enabled = canEdit,
                role = Role.RadioButton, onClick = { mode = option }),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                RadioButton(mode == option, onClick = null, enabled = canEdit, modifier = Modifier.padding(8.dp))
                Text(option.label, style = MaterialTheme.typography.titleSmall,
                    color = if (mode == option) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface)
            }
        }
        if (mode.lossless) {
            Text("Copia o arquivo inteiro para outro contêiner, sem recorte ou nova codificação. Não descarta faixas incompatíveis.")
        } else {
            OutlinedTextField(start, { start = it.filter { ch -> ch in '0'..'9' }.take(9) }, label = { Text("Início (segundos)") },
                enabled = canEdit, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(end, { end = it.filter { ch -> ch in '0'..'9' }.take(9) }, label = { Text("Fim (segundos, opcional)") },
                enabled = canEdit, modifier = Modifier.fillMaxWidth())
            Text("Deixe o fim em branco para converter até o final do arquivo.")
        }
        if (mode == ConversionMode.MP4) {
            VexSectionLabel("Compactação de vídeo")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompressionPreset.entries.forEach { option ->
                    androidx.compose.material3.FilterChip(
                        selected = preset == option,
                        onClick = { preset = option; bitrateKbps = (option.defaultBitrateBps / 1_000).toString() },
                        label = { Text(option.label) }, enabled = canEdit,
                    )
                }
            }
            OutlinedTextField(
                value = bitrateKbps,
                onValueChange = { bitrateKbps = it.filter(Char::isDigit).take(4) },
                label = { Text("Bitrate de vídeo (kbps)") },
                supportingText = { Text("Alvo solicitado; o codificador pode limitar o valor suportado.") },
                enabled = canEdit, modifier = Modifier.fillMaxWidth(),
            )
            Text("O preset limita a resolução de saída. O bitrate é solicitado ao codificador durante uma nova codificação.")
        }
        Button(onClick = {
            if (job != null || waitingForDestination || input == null) return@Button
            val request = request()
            request.validationError()?.let { state = ConversionState.Failed(it); return@Button }
            waitingForDestination = true
            try {
                save.launch("copia.${mode.extension}")
            } catch (_: ActivityNotFoundException) {
                waitingForDestination = false
                state = ConversionState.Failed("O seletor de documentos não está disponível neste dispositivo.")
            }
        }, enabled = input != null && canEdit) { Text("Exportar cópia") }
        when (val current = state) {
            is ConversionState.Running -> {
                if (current.progress.exporting) {
                    LinearProgressIndicator(progress = { current.progress.percent / 100f }, modifier = Modifier.fillMaxWidth())
                    Text(if (mode.lossless) "Salvando cópia: ${current.progress.percent}%" else "Convertendo ${current.progress.percent}%")
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Verificando e copiando as faixas…")
                }
                OutlinedButton(onClick = { job?.cancel() }) { Text("Cancelar exportação") }
            }
            is ConversionState.Succeeded -> Text("Salvo: ${current.displayName}")
            is ConversionState.Failed -> Text(current.reason, color = androidx.compose.material3.MaterialTheme.colorScheme.error)
            ConversionState.Cancelled -> Text("Exportação cancelada. O arquivo original não foi alterado.")
            ConversionState.Idle -> Unit
        }
        }
    }
}

@OptIn(UnstableApi::class)
private suspend fun exportToSaf(
    context: Context,
    source: Uri,
    destination: Uri,
    request: ConversionRequest,
    onProgress: (Int) -> Unit,
): String = withContext(Dispatchers.IO) {
    val temp = File(context.cacheDir, "reivex-conversion-${UUID.randomUUID()}.${request.mode.extension}")
    try {
        if (request.mode.lossless) {
            val format = if (request.mode == ConversionMode.COPY_MKV) StreamOutputFormat.MKV else StreamOutputFormat.MP4
            if (!DownloadFfmpegRemux.tryRemux(context, source, Uri.fromFile(temp), format))
                throw IOException("Faixas incompatíveis ou arquivo inválido.")
        } else {
            // Resolve source dimensions off the UI thread before constructing the encoder effect.
            val sourceHeightPx = if (request.requestsVideoReencode) sourceVideoHeight(context, source) else 0
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    val handler = Handler(Looper.getMainLooper())
                    val transformer = Transformer.Builder(context)
                        .setAudioMimeType(androidx.media3.common.MimeTypes.AUDIO_AAC)
                        .apply {
                            if (request.requestsVideoReencode) {
                                setVideoMimeType(androidx.media3.common.MimeTypes.VIDEO_H264)
                                setEncoderFactory(DefaultEncoderFactory.Builder(context)
                                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder()
                                        .setBitrate(request.videoBitrateBps).build())
                                    .build())
                            }
                        }
                        .addListener(object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, result: ExportResult) {
                                if (continuation.isActive) continuation.resume(Unit)
                            }
                            override fun onError(composition: Composition, result: ExportResult, exception: ExportException) {
                                if (continuation.isActive) continuation.resumeWithException(exception)
                            }
                        }).build()
                    val item = MediaItem.Builder().setUri(source)
                        .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(request.startMs).apply {
                                request.endMs?.let { setEndPositionMs(it) }
                            }.build())
                        .build()
                    val videoEffects = if (request.requestsVideoReencode) {
                        listOf(Presentation.createForHeight(request.targetHeight(sourceHeightPx)))
                    } else emptyList()
                    val edited = EditedMediaItem.Builder(item)
                        .setRemoveVideo(request.removesVideo)
                        .setEffects(Effects(emptyList(), videoEffects))
                        .build()
                    val poll = object : Runnable {
                        override fun run() {
                            if (!continuation.isActive) return
                            val progress = ProgressHolder()
                            if (transformer.getProgress(progress) == Transformer.PROGRESS_STATE_AVAILABLE)
                                onProgress(progress.progress.coerceIn(0, 100))
                            handler.postDelayed(this, 300)
                        }
                    }
                    continuation.invokeOnCancellation {
                        handler.removeCallbacks(poll)
                        if (Looper.myLooper() == Looper.getMainLooper()) transformer.cancel()
                        else handler.post { transformer.cancel() }
                    }
                    try {
                        transformer.start(edited, temp.absolutePath)
                        handler.post(poll)
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            }
        }
        if (!temp.isFile || temp.length() <= 0L) error("Nenhuma mídia foi gerada.")
        val total = temp.length()
        var copied = 0L
        var lastPercent = -1
        context.contentResolver.openOutputStream(destination, "rwt")?.use { out ->
            temp.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    copied += read
                    val percent = (copied.toDouble() * 100 / total).toInt().coerceIn(0, 99)
                    if (request.mode.lossless && percent != lastPercent) {
                        lastPercent = percent
                        withContext(Dispatchers.Main) { onProgress(percent) }
                    }
                }
            }
        } ?: error("Destino indisponível.")
        if (copied != total) throw IOException("O tamanho da cópia não confere.")
        context.contentResolver.openAssetFileDescriptor(destination, "r")?.use { descriptor ->
            val length = descriptor.length
            if (length >= 0 && length != total) throw IOException("O destino não salvou o arquivo completo.")
        }
        context.contentResolver.query(destination, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
            null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.let { return@withContext it }
        }
        "Cópia da mídia"
    } finally { temp.delete() }
}

/** Reads source dimensions so resolution presets never upscale a smaller video. */
private fun sourceVideoHeight(context: Context, uri: Uri): Int {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            ?.takeIf { it > 0 } ?: error("Não foi possível ler a resolução do vídeo.")
        val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            ?.takeIf { it > 0 } ?: error("Não foi possível ler a resolução do vídeo.")
        val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        if (rotation == 90 || rotation == 270) width else height
    } finally { retriever.release() }
}
