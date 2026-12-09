package com.reivex.browser.settings

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Process
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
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
import com.reivex.browser.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val DIAGNOSTIC_WINDOW = 8
private const val VISIBLE_RECORDS = 3

// Only these exact app-owned, nonsensitive 13/14-byte tokens are recognized.
internal fun downloadsProcessMarker(active: Boolean): ByteArray =
    (if (active) "RVX-D1:open" else "RVX-D1:closed").encodeToByteArray()

internal fun sanitizedDownloadsProcessContext(raw: ByteArray?): String? = when {
    raw == null -> null
    raw.contentEquals(downloadsProcessMarker(true)) -> "Tela Downloads em uso"
    raw.contentEquals(downloadsProcessMarker(false)) -> "Tela Downloads não estava ativa"
    else -> null
}

internal data class SafeProcessExitRecord(
    val reason: Int,
    val status: Int,
    val pssKiB: Long,
    val tinyProcessMarker: ByteArray?,
)

internal fun processExitReasonLabel(reason: Int): String = when (reason) {
    ApplicationExitInfo.REASON_EXIT_SELF -> "Encerramento pelo próprio processo"
    ApplicationExitInfo.REASON_SIGNALED -> "Sinal do sistema"
    ApplicationExitInfo.REASON_LOW_MEMORY -> "Memória insuficiente"
    ApplicationExitInfo.REASON_CRASH -> "Falha da aplicação"
    ApplicationExitInfo.REASON_CRASH_NATIVE -> "Falha nativa"
    ApplicationExitInfo.REASON_ANR -> "Aplicação não respondeu (ANR)"
    ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "Falha na inicialização"
    ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "Alteração de permissão"
    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Uso excessivo de recursos"
    ApplicationExitInfo.REASON_USER_REQUESTED -> "Ação do usuário"
    ApplicationExitInfo.REASON_USER_STOPPED -> "Usuário interrompido"
    ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "Processo dependente interrompido"
    ApplicationExitInfo.REASON_FREEZER -> "Processo congelado pelo sistema"
    ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "Estado do aplicativo alterado"
    ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "Aplicativo atualizado"
    ApplicationExitInfo.REASON_OTHER -> "Outro encerramento"
    else -> "Motivo desconhecido"
}

internal fun renderProcessExitReport(
    sdk: Int, versionName: String, versionCode: Int, records: List<SafeProcessExitRecord>,
): String = buildString {
    appendLine("ReiVex — diagnóstico de encerramentos (Android)")
    appendLine("Versão atual: ${versionName.take(48)} (compilação $versionCode) · Android $sdk (API)")
    appendLine("Registros mais recentes do processo principal. O contexto não confirma a causa.")
    records.take(VISIBLE_RECORDS).forEachIndexed { index, record ->
        appendLine()
        appendLine("${index + 1}. ${processExitReasonLabel(record.reason)} (código Android ${record.reason})")
        appendLine("Status: ${record.status}")
        record.pssKiB.takeIf { it > 0L }?.let { appendLine("PSS: $it KiB") }
        sanitizedDownloadsProcessContext(record.tinyProcessMarker)?.let { appendLine("Último contexto: $it") }
    }
}.trimEnd()

@RequiresApi(Build.VERSION_CODES.R)
private fun getMainProcessExitRecords(context: Context): List<SafeProcessExitRecord> {
    val manager = checkNotNull(context.getSystemService(ActivityManager::class.java))
    val packageName = context.packageName
    return manager.getHistoricalProcessExitReasons(packageName, 0, DIAGNOSTIC_WINDOW).asSequence()
        .filter { it.processName == packageName && it.packageUid == Process.myUid() }
        .take(VISIBLE_RECORDS)
        .map { record ->
            // Do not read description, trace or any field included by a different tool.
            val marker = record.processStateSummary?.takeIf { it.size in 1..32 }
            SafeProcessExitRecord(record.reason, record.status, record.pss, marker)
        }.toList()
}

/** Track only foreground-screen changes; never poll or record a URL, state or filename. */
internal object DownloadsProcessExitContext {
    private var lastActive: Boolean? = null

    @MainThread
    fun update(context: Context, active: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            lastActive == active || Application.getProcessName() != context.packageName
        ) return
        try {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return
            manager.setProcessStateSummary(downloadsProcessMarker(active))
            lastActive = active
        } catch (_: RuntimeException) {
            // Optional diagnostic metadata must never delay or close Downloads.
        }
    }
}

@Composable
internal fun ProcessExitDiagnosticsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    var request by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(supported) }
    var records by remember { mutableStateOf<List<SafeProcessExitRecord>?>(null) }
    var copyStatus by remember { mutableStateOf("") }
    LaunchedEffect(request) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return@LaunchedEffect
        loading = true
        copyStatus = ""
        records = withContext(Dispatchers.IO) {
            try { getMainProcessExitRecords(context.applicationContext) } catch (_: RuntimeException) { null }
        }
        loading = false
    }
    val report = records?.takeIf { it.isNotEmpty() }?.let {
        renderProcessExitReport(Build.VERSION.SDK_INT, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, it)
    }
    SettingsNavLayout("Diagnóstico de encerramentos", onBack) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Se o ReiVex fechar ao abrir Downloads, volte por Configurações para consultar o que o Android registrou. " +
                    "Nem todo fechamento deixa um registro, e o contexto da tela não identifica a causa.",
                style = MaterialTheme.typography.bodyMedium,
            )
            when {
                !supported -> Text("O histórico de encerramentos requer Android 11 ou mais recente.")
                loading -> Text("Consultando histórico…")
                records == null -> Text("O Android não disponibilizou o histórico. Você pode tentar novamente.")
                report == null -> Text("Não há encerramentos recentes do processo principal no histórico do Android.")
                else -> SelectionContainer { Text(report, style = MaterialTheme.typography.bodySmall) }
            }
            if (supported) OutlinedButton(enabled = !loading, onClick = { request++ }) { Text("Atualizar") }
            if (report != null) OutlinedButton(enabled = !loading, onClick = {
                copyStatus = try {
                    val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
                    clipboard.setPrimaryClip(ClipData.newPlainText("Diagnóstico do ReiVex", report))
                    "Diagnóstico copiado sem URLs, credenciais, nomes de arquivos ou logs brutos."
                } catch (_: RuntimeException) { "Não foi possível copiar o diagnóstico." }
            }) { Text("Copiar diagnóstico sem dados sensíveis") }
            if (copyStatus.isNotBlank()) Text(copyStatus, style = MaterialTheme.typography.bodySmall)
        }
    }
}
