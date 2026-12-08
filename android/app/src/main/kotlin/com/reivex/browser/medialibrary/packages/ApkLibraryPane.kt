package com.reivex.browser.medialibrary.packages

import androidx.compose.ui.draw.clip
import com.reivex.browser.ui.components.VexAlertDialog
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.medialibrary.archive.libraryFileName
import com.reivex.browser.ui.components.VexEmptyState
import com.reivex.browser.ui.components.VexScreenHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

private data class LocalApk(
    val name: String,
    val packageName: String,
    val version: String,
    val code: Long,
    val icon: Bitmap?,
)

private suspend fun loadLocalApk(context: Context, uri: Uri): LocalApk = withContext(Dispatchers.IO) {
    require(uri.scheme == "content")
    val name = libraryFileName(context, uri)
    val validMime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        ?.substringBefore(';')?.trim()?.equals("application/vnd.android.package-archive", ignoreCase = true) == true
    require(name.endsWith(".apk", true) || validMime && '.' !in name) {
        "Este arquivo não é um APK único. Pacotes divididos não são instalados pelo ReiVex."
    }
    val temp = File.createTempFile("reivex-apk-inspect-", ".apk", context.cacheDir)
    try {
        val source = context.contentResolver.openInputStream(uri) ?: error("APK indisponível.")
        source.use { input ->
            temp.outputStream().buffered().use { output ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    require(total <= 512L * 1024 * 1024 - read) { "APK grande demais para inspeção." }
                    total += read
                    output.write(buffer, 0, read)
                }
            }
        }
        val pm = context.packageManager
        val data = pm.getPackageArchiveInfo(temp.absolutePath, 0) ?: error("APK inválido ou não reconhecido.")
        val app = data.applicationInfo ?: error("O APK não informa o aplicativo.")
        app.sourceDir = temp.absolutePath
        app.publicSourceDir = temp.absolutePath
        val icon = runCatching {
            val drawable = app.loadIcon(pm)
            val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, bitmap.width, bitmap.height)
            drawable.draw(Canvas(bitmap))
            bitmap
        }.getOrNull()
        @Suppress("DEPRECATION")
        LocalApk(app.loadLabel(pm).toString().ifBlank { name }.take(256), data.packageName, data.versionName.orEmpty(),
            if (Build.VERSION.SDK_INT >= 28) data.longVersionCode else data.versionCode.toLong(), icon)
    } finally {
        temp.delete()
    }
}

@Composable
internal fun ApkLibraryPane(selected: Uri?, files: List<Uri>, onBack: () -> Unit) {
    val context = LocalContext.current
    var apk by remember(selected) { mutableStateOf<LocalApk?>(null) }
    var error by remember(selected) { mutableStateOf<String?>(null) }
    var confirm by remember(selected) { mutableStateOf(false) }
    LaunchedEffect(context, selected) {
        if (selected == null) return@LaunchedEffect
        try {
            apk = loadLocalApk(context, selected)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (problem: Exception) {
            error = if (problem is IllegalArgumentException || problem is IllegalStateException) problem.message
                ?: "Não foi possível ler o APK." else "Não foi possível ler o APK."
        }
    }
    Column(Modifier.fillMaxSize()) {
        VexScreenHeader("APKs", onBack = onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val app = apk
            when {
                error != null -> VexEmptyState("APK indisponível", error.orEmpty())
                selected == null || selected !in files -> VexEmptyState("Nenhum APK selecionado", "Volte e escolha um aplicativo.")
                app == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                else -> {
                    app.icon?.let { Image(it.asImageBitmap(), null, Modifier.size(64.dp).clip(MaterialTheme.shapes.large)) }
                    Text(app.name, style = MaterialTheme.typography.headlineSmall)
                    Text(app.packageName, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Versão ${app.version.ifBlank { "não informada" }} · Código ${app.code}")
                    Text("Abrir o APK no Android não autoriza a instalação por si só. O sistema pode exigir confirmação ou bloquear a origem.")
                    OutlinedButton(onClick = { confirm = true }) { Text("Abrir com instalador do Android") }
                }
            }
        }
    }
    if (confirm && selected != null && apk != null) VexAlertDialog(
        onDismissRequest = { confirm = false }, title = { Text("Abrir este APK?") },
        text = { Text("Prossiga apenas se você confia na origem do arquivo. A instalação é controlada pelo Android.") },
        confirmButton = { TextButton(onClick = {
            confirm = false
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(selected, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri(null, selected) }
            if (runCatching { context.startActivity(Intent.createChooser(view, "Abrir APK")) }.isFailure) {
                error = "Nenhum instalador está disponível para este APK."
            }
        }) { Text("Abrir no Android") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancelar") } },
    )
}
