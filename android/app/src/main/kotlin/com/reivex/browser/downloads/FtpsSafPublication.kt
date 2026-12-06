package com.reivex.browser.downloads

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun ftpsPendingDocumentName(id: String, generation: Long): String = ".reivex-ftps-$id.$generation.part"

internal fun ftpsMayCreateNewOutput(item: DownloadItem): Boolean =
    item.json.optBoolean(DOWNLOAD_FTPS_SOURCE) && item.output.isBlank()

/** Never infers ownership from the stored URI alone, because SAF rename may preserve a URI. */
internal fun confirmedFtpsPendingOutput(context: Context, item: DownloadItem, output: Uri): DocumentFile? =
    runCatching {
        if (!item.json.optBoolean(DOWNLOAD_FTPS_SOURCE) || output.scheme != "content" ||
            !DocumentsContract.isDocumentUri(context, output)) return@runCatching null
        val tree = Uri.parse(item.json.optString("destination"))
        if (tree.authority != output.authority || !DocumentsContract.isTreeUri(tree)) return@runCatching null
        val key = ftpsPendingDocumentName(item.id, item.generation)
        val parent = DocumentFile.fromTreeUri(context, tree) ?: return@runCatching null
        parent.findFile(key)?.takeIf { it.uri == output && it.name == key && it.isFile }
    }.getOrNull()

internal suspend fun publishVerifiedFtps(context: Context, store: DownloadStore, item: DownloadItem, stage: File): Uri {
    if (!ftpsMayCreateNewOutput(item)) throw IOException("Não é seguro sobrescrever a saída FTPS anterior.")
    val tree = Uri.parse(item.json.optString("destination"))
    val folder = DocumentFile.fromTreeUri(context, tree)?.takeIf { it.isDirectory && it.canWrite() }
        ?: throw IOException("A pasta FTPS escolhida não está disponível.")
    val tempName = ftpsPendingDocumentName(item.id, item.generation)
    require(folder.findFile(tempName) == null) { "Já existe uma saída temporária FTPS. Confira a pasta." }
    val made = folder.createFile("application/octet-stream", tempName)
        ?: throw IOException("A pasta não permitiu criar o arquivo FTPS temporário.")
    val temporary = confirmedFtpsPendingOutput(context, item, made.uri)
        ?: throw IOException("Não foi possível confirmar o documento temporário FTPS.")
    var published = false
    try {
        val tracked = store.mutate(item.id) { row ->
            if (row.canFinishFtpsAttempt(item.generation, "SAVING") && row.optString("output").isBlank()) {
                row.put("output", temporary.uri.toString())
            }
        }
        check(tracked.output == temporary.uri.toString()) { "A tarefa FTPS mudou durante o salvamento." }
        val total = stage.length()
        check(total > 0L && total == item.bytes)
        var copied = 0L
        val destination = context.contentResolver.openOutputStream(temporary.uri, "w")
            ?: throw IOException("Não foi possível abrir a saída FTPS.")
        destination.use { out ->
            stage.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val size = input.read(buffer)
                    if (size < 0) break
                    if (size.toLong() > total - copied) throw IOException("Tamanho temporário FTPS mudou.")
                    out.write(buffer, 0, size)
                    copied += size
                }
                out.flush()
            }
        }
        if (copied != total || temporary.length() != total ||
            confirmedFtpsPendingOutput(context, item, temporary.uri) == null)
            throw IOException("Não foi possível confirmar o tamanho da saída FTPS.")
        var finalName = item.name
        val stem = item.name.substringBeforeLast('.', item.name)
        val ext = item.name.substringAfterLast('.', "")
        var suffix = 1
        while (folder.findFile(finalName) != null) {
            currentCoroutineContext().ensureActive()
            if (suffix > 1_000) throw IOException("Já existem muitos arquivos parecidos nesta pasta.")
            finalName = "$stem (${suffix++})" + if (ext.isBlank()) "" else ".$ext"
        }
        val result = DocumentsContract.renameDocument(context.contentResolver, temporary.uri, finalName)
            ?: throw IOException("Não foi possível publicar a saída FTPS.")
        // After a successful rename never delete the renamed output, even if metadata is unavailable.
        published = true
        val confirmed = folder.findFile(finalName)
        if (confirmed == null || confirmed.uri != result || !confirmed.isFile || confirmed.length() != total)
            throw IOException("O Android não confirmou o documento FTPS final; ele foi preservado.")
        val keys = DownloadFileKeys.fileKeys(context, result.toString())
        store.mutate(item.id) { row ->
            if (row.canFinishFtpsAttempt(item.generation, "SAVING") &&
                row.optString("output") == temporary.uri.toString()) {
                row.put("output", result.toString())
                    .put("outputKeys", org.json.JSONArray(keys.toList()))
                    .put("outputKeysAt", System.currentTimeMillis())
            }
        }
        return result
    } finally {
        if (!published) withContext(NonCancellable) {
            val removed = runCatching { confirmedFtpsPendingOutput(context, item, temporary.uri)?.delete() == true }.getOrDefault(false)
            if (removed) store.mutateTransferIfPresent(item.id) {
                if (it.optLong("generation") == item.generation && it.optString("output") == temporary.uri.toString())
                    it.put("output", "")
            }
        }
    }
}
