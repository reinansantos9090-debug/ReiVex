package com.reivex.browser.downloads

import android.os.CancellationSignal
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

private const val AUTOMATIC_COMPLETED_CHECK_LIMIT = 40
private const val AUTOMATIC_COMPLETED_CHECK_TIMEOUT = 3_000L

private data class StoredOutputKey(
    val id: String, val uri: String, val label: String, val savedFolder: String, val completedAt: Long?,
)

@Composable
internal fun CompletedFileHealthSummary(
    items: List<DownloadItem>,
    isActive: Boolean,
    onReview: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val candidates = items.asSequence().filter { it.state == "COMPLETE" && it.output.isNotBlank() }
        .sortedByDescending { it.completedAtEpochMillis }
        .distinctBy { it.id }
        .take(AUTOMATIC_COMPLETED_CHECK_LIMIT).toList()
    // Progress changes in unrelated downloads must not restart filesystem queries.
    val keys = candidates.map {
        StoredOutputKey(it.id, it.output, it.name, it.json.optString(DOWNLOAD_COMPLETED_FOLDER_FINGERPRINT),
            it.completedAtEpochMillis)
    }
    val counts by produceState<Map<DownloadFileHealth, Int>>(emptyMap(), keys, lifecycle, isActive) {
        value = emptyMap()
        if (!isActive || candidates.isEmpty()) return@produceState
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(250) // Coalesce adjacent completion snapshots before doing I/O.
            value = coroutineScope {
                val signal = CancellationSignal()
                val watchdog = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                    try { delay(AUTOMATIC_COMPLETED_CHECK_TIMEOUT) } finally { signal.cancel() }
                }
                try {
                    runInterruptible(Dispatchers.IO) {
                        val observations = mutableMapOf<DownloadFileHealth, Int>()
                        for (item in candidates) {
                            ensureActive()
                            if (signal.isCanceled) break
                            val status = inspectDownloadFile(context, item, signal)
                            observations[status] = (observations[status] ?: 0) + 1
                        }
                        observations
                    }
                } finally {
                    watchdog.cancel()
                }
            }
        }
    }
    val messages = listOfNotNull(
        counts[DownloadFileHealth.MISSING_LOCAL]?.let { "$it fora do local original" },
        counts[DownloadFileHealth.MOVED_OR_RENAMED]?.let { "$it movido(s) ou renomeado(s)" },
        counts[DownloadFileHealth.ACCESS_DENIED]?.let { "$it sem permissão" },
        counts[DownloadFileHealth.INDETERMINATE]?.let { "$it sem acesso verificável" },
    )
    if (messages.isNotEmpty()) Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text("Verificação recente: ${messages.joinToString(" · ")}. Os registros foram mantidos.",
            style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onReview) { Text("Revisar arquivos") }
    }
}
