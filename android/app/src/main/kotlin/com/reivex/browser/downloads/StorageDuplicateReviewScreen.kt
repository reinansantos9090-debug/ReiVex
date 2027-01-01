package com.reivex.browser.downloads

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.reivex.browser.filehub.StorageDuplicateScan
import com.reivex.browser.ui.components.VexScreenHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

@Composable
internal fun StorageDuplicateReviewScreen(records: List<DownloadItem>, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var scanJob by remember { mutableStateOf<Job?>(null) }
    var result by remember { mutableStateOf<StorageDuplicateScan.Result?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    fun cancelScan() {
        scanJob?.let {
            message = "Busca cancelada."
            it.cancel()
        }
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) cancelScan()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            scanJob?.cancel()
        }
    }

    Column(Modifier.fillMaxSize()) {
        com.reivex.browser.settings.SettingsHeader("Arquivos duplicados", "Downloads locais registrados", onBack)
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Compara o conteúdo de até 120 downloads concluídos, com limite de 512 MiB de leitura e 15 segundos.")
            if (scanJob == null) {
                Button(onClick = scan@{
                    if (scanJob != null || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@scan
                    val completed = records.filter { it.state == "COMPLETE" && it.output.isNotBlank() }
                    val selected = completed.take(StorageDuplicateScan.MAX_RECORDS)
                    val omitted = completed.size - selected.size
                    result = null
                    message = null
                    scanJob = scope.launch {
                        try {
                            result = scanLocalDownloads(context, selected, omitted)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            message = "Não foi possível concluir a busca."
                        } finally {
                            scanJob = null
                        }
                    }
                }) { Text("Buscar duplicados") }
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(onClick = ::cancelScan) { Text("Cancelar busca") }
            }
            message?.let { Text(it) }
        }
        result?.let { scan ->
            LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text(if (scan.groups.isEmpty()) "Nenhuma cópia confirmada entre os arquivos comparados."
                        else "Grupos com conteúdo idêntico: ${scan.groups.size}.")
                    if (scan.skipped > 0) Text("Indisponíveis, alterados ou sem tamanho confirmado: ${scan.skipped}.")
                    if (scan.overBudget > 0) Text("Fora dos limites da busca: ${scan.overBudget}.")
                    if (scan.aliases > 0) Text("Registros do mesmo arquivo: ${scan.aliases}.")
                }
                itemsIndexed(scan.groups) { index, group ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        val size = Formatter.formatFileSize(context, group.size)
                        Text("Grupo ${index + 1}: ${group.files.size} arquivos de $size",
                            style = MaterialTheme.typography.titleSmall)
                        group.files.forEach { Text(it.name) }
                    }
                }
            }
        }
    }
}

private suspend fun scanLocalDownloads(
    context: Context,
    records: List<DownloadItem>,
    omitted: Int,
): StorageDuplicateScan.Result = coroutineScope {
    val started = System.nanoTime()
    val durationNanos = StorageDuplicateScan.TIMEOUT_MILLIS * 1_000_000
    val signal = CancellationSignal()
    val watchdog = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
        try { delay(StorageDuplicateScan.TIMEOUT_MILLIS) } finally { signal.cancel() }
    }
    val scanContext = currentCoroutineContext()
    try {
        runInterruptible(Dispatchers.IO) {
            val candidates = records.map { item ->
                scanContext.ensureActive()
                val uri = localRegisteredOutput(context, item)
                StorageDuplicateScan.Candidate(
                    item.id, item.name.take(200), item.bytes.takeIf { uri != null && it > 0L }, uri,
                )
            }
            val remainingNanos = durationNanos - (System.nanoTime() - started)
            if (remainingNanos <= 0) return@runInterruptible StorageDuplicateScan.Result(
                emptyList(), skipped = 0, overBudget = records.size + omitted, aliases = 0,
            )
            val result = StorageDuplicateScan.scan(
                candidates, open = { uri -> uri?.let { openLocalDescriptor(context, it, signal) } },
                checkActive = scanContext::ensureActive,
                limits = StorageDuplicateScan.Limits(nanos = remainingNanos),
            )
            result.copy(overBudget = result.overBudget + omitted)
        }
    } finally {
        watchdog.cancel()
    }
}

/** Restrict the A08 records to built-in local storage and the app's checked legacy output route. */
private fun localRegisteredOutput(context: Context, item: DownloadItem): Uri? {
    val source = Uri.parse(item.output)
    val uri = completedLibraryUri(context, item) ?: return null
    if (source.scheme == "file") return uri
    return uri.takeIf {
        it.authority == "com.android.externalstorage.documents" ||
            (it.authority == "media" && it.pathSegments.firstOrNull()?.startsWith("external") == true &&
                it.lastPathSegment?.toLongOrNull()?.let { id -> id > 0 } == true)
    }
}

private fun openLocalDescriptor(
    context: Context,
    uri: Uri,
    signal: CancellationSignal,
): StorageDuplicateScan.ReadableFile? {
    val descriptor = context.contentResolver.openFileDescriptor(uri, "r", signal) ?: return null
    return object : StorageDuplicateScan.ReadableFile {
        override val input = ParcelFileDescriptor.AutoCloseInputStream(descriptor)

        override fun stamp(): StorageDuplicateScan.Stamp? {
            val stat = Os.fstat(descriptor.fileDescriptor)
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_ino == 0L || stat.st_size < 0L ||
                stat.st_mtime <= 0L || stat.st_ctime <= 0L) return null
            val modifiedNanos = if (Build.VERSION.SDK_INT >= 27) stat.st_mtim.tv_nsec else 0L
            val changedNanos = if (Build.VERSION.SDK_INT >= 27) stat.st_ctim.tv_nsec else 0L
            return StorageDuplicateScan.Stamp(
                StorageDuplicateScan.FileIdentity(stat.st_dev, stat.st_ino),
                stat.st_size,
                StorageDuplicateScan.FileTime(stat.st_mtime, modifiedNanos),
                StorageDuplicateScan.FileTime(stat.st_ctime, changedNanos),
            )
        }

        override fun close() = input.close()
    }
}
