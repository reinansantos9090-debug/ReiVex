package com.reivex.browser.editor

import com.reivex.browser.ui.components.VexAlertDialog
import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import java.io.ByteArrayOutputStream
import java.io.InputStream
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.material3.TextButton
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_TEXT_BYTES = 512 * 1024

internal data class PendingPlainTextCopy(val snapshot: String, val bytes: ByteArray)

/** Holds unsaved text across rotation, never in the saved-instance Bundle or on disk. */
internal class PlainTextDraft : ViewModel() {
    var originalUri by mutableStateOf<Uri?>(null)
    var body by mutableStateOf("")
    var originalText by mutableStateOf("")
    var documentName by mutableStateOf<String?>(null)
    var newline by mutableStateOf("\n")
    var hasBom by mutableStateOf(false)
    var pendingCopy by mutableStateOf<PendingPlainTextCopy?>(null)
    fun clear() {
        originalUri = null; body = ""; originalText = ""; documentName = null
        newline = "\n"; hasBom = false; pendingCopy = null
    }
}

private fun android.content.Context.editorActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is android.content.ContextWrapper -> baseContext.takeIf { it !== this }?.editorActivity()
    else -> null
}

/** SAF-only plain UTF-8 editor. Saving always creates a separately named edited copy. */
@Composable
fun PlainTextEditorScreen(onBack: () -> Unit) {
    val currentContext = LocalContext.current
    val context = currentContext.applicationContext
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    val draft = remember(currentContext) {
        currentContext.editorActivity()?.let { ViewModelProvider(it)[PlainTextDraft::class.java] } ?: PlainTextDraft()
    }
    var status by remember { mutableStateOf<String?>(null) }
    var processing by remember { mutableStateOf(false) }
    val busy = processing || draft.pendingCopy != null
    var discardAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val changed = draft.originalUri != null && draft.body != draft.originalText
    fun leave() {
        if (busy) return
        val exit = { draft.clear(); onBack() }
        if (changed) discardAction = exit else exit()
    }
    BackHandler { leave() }
    discardAction?.let { discard ->
        VexAlertDialog(
            onDismissRequest = { discardAction = null },
            title = { Text("Descartar alterações?") },
            text = { Text("Salve uma cópia se quiser manter este texto. O original não foi alterado.") },
            confirmButton = { TextButton(onClick = { discardAction = null; discard() }) { Text("Descartar") } },
            dismissButton = { TextButton(onClick = { discardAction = null }) { Text("Voltar") } },
        )
    }

    fun errorMessage(error: Exception): String = when (error) {
        is PlainTextValidationException -> when (error.reason) {
            PlainTextValidationException.Reason.TOO_LARGE -> "O arquivo excede o limite de 512 KiB."
            PlainTextValidationException.Reason.INVALID_UTF8 -> "O arquivo não contém texto UTF-8 válido."
            PlainTextValidationException.Reason.ENCODING -> "Não foi possível salvar este texto como UTF-8."
        }
        else -> "Não foi possível acessar o arquivo. Confira a permissão e tente novamente."
    }

    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (busy) return@rememberLauncherForActivityResult
        processing = true
        status = null
        scope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) { readDocument(resolver, uri) }
                draft.originalUri = uri
                draft.body = loaded.text
                draft.originalText = loaded.text
                draft.newline = loaded.newline
                draft.hasBom = loaded.hasBom
                draft.documentName = loaded.name
                status = "Arquivo aberto. O original permanece intacto."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = errorMessage(e)
            } finally {
                processing = false
            }
        }
    }

    val saveCopy = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val pending = draft.pendingCopy
        draft.pendingCopy = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (pending == null) {
            status = "A cópia preparada não está mais disponível. Tente salvar novamente."
            return@rememberLauncherForActivityResult
        }
        val source = draft.originalUri
        if (source == null || sameEditorDocument(source, uri)) {
            status = "Escolha um destino diferente do arquivo original."
            return@rememberLauncherForActivityResult
        }
        processing = true
        status = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    resolver.openOutputStream(uri, "w")?.use { it.write(pending.bytes) }
                        ?: error("No output stream")
                }
                draft.originalText = pending.snapshot
                status = "Cópia editada salva."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = errorMessage(e)
            } finally {
                processing = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        VexScreenHeader(title = "Editor de texto", onBack = if (busy) null else ::leave)
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            VexSectionLabel("Texto simples")
            Text("UTF-8, até 512 KiB. Abra um arquivo pelo seletor do Android; outros formatos e arquivos maiores não são abertos.")
            Text("Salvar cria uma cópia editada e mantém o original. BOM UTF-8 e padrão de quebra de linha são preservados.")
            OutlinedButton(
                onClick = {
                    val pick = { open.launch(arrayOf("text/plain", "text/*")) }
                    if (changed) discardAction = pick else pick()
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Abrir arquivo") }
            draft.documentName?.let { Text("Editando: $it", style = MaterialTheme.typography.labelLarge) }
            if (draft.originalUri != null) {
                BasicTextField(
                    value = draft.body,
                    onValueChange = {
                        if (it.length <= MAX_TEXT_BYTES) draft.body = it
                        else status = "O arquivo excede o limite de 512 KiB."
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    decorationBox = { inner ->
                        if (draft.body.isEmpty()) Text("Texto do arquivo", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        inner()
                    },
                )
                Button(
                    onClick = {
                        if (processing || draft.pendingCopy != null) return@Button
                        val name = PlainTextValidation.editedCopyName(draft.documentName.orEmpty())
                        val snapshot = draft.body
                        val newline = draft.newline
                        val bom = draft.hasBom
                        processing = true
                        status = null
                        scope.launch {
                            try {
                                val bytes = withContext(Dispatchers.Default) {
                                    PlainTextValidation.encode(snapshot, newline, bom)
                                }
                                draft.pendingCopy = PendingPlainTextCopy(snapshot, bytes)
                                saveCopy.launch(name)
                            } catch (e: CancellationException) {
                                draft.pendingCopy = null
                                throw e
                            } catch (e: Exception) {
                                draft.pendingCopy = null
                                status = errorMessage(e)
                            } finally {
                                processing = false
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Salvar cópia editada") }
            }
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Processando…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            status?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        }
    }
}

private fun sameEditorDocument(source: Uri, destination: Uri): Boolean =
    source == destination || runCatching {
        source.authority == destination.authority &&
            android.provider.DocumentsContract.getDocumentId(source) ==
            android.provider.DocumentsContract.getDocumentId(destination)
    }.getOrDefault(false)

private data class LoadedDocument(val text: String, val newline: String, val hasBom: Boolean, val name: String)

private fun readDocument(resolver: ContentResolver, uri: Uri): LoadedDocument {
    val metadata = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
        ?.use { cursor ->
            if (!cursor.moveToFirst()) null else {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                (if (nameIndex >= 0) cursor.getString(nameIndex) else null) to
                    (if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else null)
            }
        }
    if (metadata?.second != null && metadata.second!! > MAX_TEXT_BYTES) {
        throw PlainTextValidationException(PlainTextValidationException.Reason.TOO_LARGE)
    }
    val bytes = resolver.openInputStream(uri)?.use { it.readBounded(MAX_TEXT_BYTES) }
        ?: error("No input stream")
    val decoded = PlainTextValidation.decode(bytes)
    val safeName = metadata?.first?.takeIf { it.isNotBlank() } ?: "arquivo.txt"
    return LoadedDocument(decoded.text, decoded.newline, decoded.hasBom, safeName)
}

private fun InputStream.readBounded(max: Int): ByteArray {
    val out = ByteArrayOutputStream(minOf(max, 16 * 1024))
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        if (out.size() > max - count) {
            throw PlainTextValidationException(PlainTextValidationException.Reason.TOO_LARGE)
        }
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}
