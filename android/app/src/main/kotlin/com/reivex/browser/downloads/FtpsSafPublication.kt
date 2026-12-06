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
import org.json.JSONObject

internal const val DOWNLOAD_SFTP_SOURCE = "reviewedSftpSource"

/** Stored markers are mutually exclusive. Ambiguous rows never own a document. */
internal enum class ReviewedRemoteSource(val marker: String, val slug: String, val label: String) {
    FTPS(DOWNLOAD_FTPS_SOURCE, "ftps", "FTPS"),
    SFTP(DOWNLOAD_SFTP_SOURCE, "sftp", "SFTP");

    fun matches(row: JSONObject): Boolean =
        row.opt(marker) == true && entries.none { it != this && row.has(it.marker) }

    fun pendingName(id: String, generation: Long): String = ".reivex-$slug-$id.$generation.part"

    fun matchesAttempt(row: JSONObject, generation: Long, vararg states: String): Boolean =
        matches(row) && row.optLong("generation") == generation && row.optString("state") in states
}

/** Includes ambiguous rows so generic readers and editors still refuse them. */
internal fun JSONObject.hasReviewedRemoteMarker(): Boolean =
    optBoolean(DOWNLOAD_FTPS_SOURCE) || has(DOWNLOAD_SFTP_SOURCE)

internal fun ftpsPendingDocumentName(id: String, generation: Long): String =
    ReviewedRemoteSource.FTPS.pendingName(id, generation)

internal fun ftpsMayCreateNewOutput(item: DownloadItem): Boolean =
    ReviewedRemoteSource.FTPS.matches(item.json) && item.output.isBlank()

/** Never infers ownership from the stored URI alone, because SAF rename may preserve a URI. */
internal fun confirmedFtpsPendingOutput(context: Context, item: DownloadItem, output: Uri): DocumentFile? =
    confirmedReviewedRemotePendingOutput(context, item, output, ReviewedRemoteSource.FTPS)

internal fun confirmedReviewedRemotePendingOutput(
    context: Context, item: DownloadItem, output: Uri, source: ReviewedRemoteSource,
): DocumentFile? = runCatching {
    if (!source.matches(item.json) || output.scheme != "content" ||
        !DocumentsContract.isDocumentUri(context, output)) return@runCatching null
    val tree = Uri.parse(item.json.optString("destination"))
    if (tree.authority != output.authority || !DocumentsContract.isTreeUri(tree)) return@runCatching null
    val key = source.pendingName(item.id, item.generation)
    val parent = DocumentFile.fromTreeUri(context, tree) ?: return@runCatching null
    parent.findFile(key)?.takeIf { it.uri == output && it.name == key && it.isFile }
}.getOrNull()

internal suspend fun publishVerifiedFtps(
    context: Context, store: DownloadStore, item: DownloadItem, stage: File,
): Uri = publishVerifiedReviewedRemote(context, store, item, stage, ReviewedRemoteSource.FTPS)

internal suspend fun publishVerifiedReviewedRemote(
    context: Context, store: DownloadStore, item: DownloadItem, stage: File, source: ReviewedRemoteSource,
): Uri {
    val label = source.label
    if (!source.matches(item.json) || item.output.isNotBlank())
        throw IOException("Não é seguro sobrescrever a saída $label anterior.")
    val tree = Uri.parse(item.json.optString("destination"))
    val folder = DocumentFile.fromTreeUri(context, tree)?.takeIf { it.isDirectory && it.canWrite() }
        ?: throw IOException("A pasta $label escolhida não está disponível.")
    val tempName = source.pendingName(item.id, item.generation)
    require(folder.findFile(tempName) == null) { "Já existe uma saída temporária $label. Confira a pasta." }
    val made = folder.createFile("application/octet-stream", tempName)
        ?: throw IOException("A pasta não permitiu criar o arquivo $label temporário.")
    val temporary = confirmedReviewedRemotePendingOutput(context, item, made.uri, source)
        ?: throw IOException("Não foi possível confirmar o documento temporário $label.")
    var published = false
    try {
        val tracked = store.mutate(item.id) { row ->
            if (source.matchesAttempt(row, item.generation, "SAVING") && row.optString("output").isBlank()) {
                row.put("output", temporary.uri.toString())
            }
        }
        check(tracked.output == temporary.uri.toString()) { "A tarefa $label mudou durante o salvamento." }
        val total = stage.length()
        check(total > 0L && total == item.bytes)
        var copied = 0L
        val destination = context.contentResolver.openOutputStream(temporary.uri, "w")
            ?: throw IOException("Não foi possível abrir a saída $label.")
        destination.use { out ->
            stage.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val size = input.read(buffer)
                    if (size < 0) break
                    if (size.toLong() > total - copied) throw IOException("Tamanho temporário $label mudou.")
                    out.write(buffer, 0, size)
                    copied += size
                }
                out.flush()
            }
        }
        if (copied != total || temporary.length() != total ||
            confirmedReviewedRemotePendingOutput(context, item, temporary.uri, source) == null)
            throw IOException("Não foi possível confirmar o tamanho da saída $label.")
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
            ?: throw IOException("Não foi possível publicar a saída $label.")
        // After a successful rename never delete the renamed output, even if metadata is unavailable.
        published = true
        val confirmed = folder.findFile(finalName)
        if (confirmed == null || confirmed.uri != result || !confirmed.isFile || confirmed.length() != total)
            throw IOException("O Android não confirmou o documento $label final; ele foi preservado.")
        val keys = DownloadFileKeys.fileKeys(context, result.toString())
        store.mutate(item.id) { row ->
            if (source.matchesAttempt(row, item.generation, "SAVING") &&
                row.optString("output") == temporary.uri.toString()) {
                row.put("output", result.toString())
                    .put("outputKeys", org.json.JSONArray(keys.toList()))
                    .put("outputKeysAt", System.currentTimeMillis())
            }
        }
        return result
    } finally {
        if (!published) withContext(NonCancellable) {
            val removed = runCatching { confirmedReviewedRemotePendingOutput(context, item, temporary.uri, source)?.delete() == true }.getOrDefault(false)
            if (removed) store.mutateTransferIfPresent(item.id) {
                if (source.matches(it) && it.optLong("generation") == item.generation &&
                    it.optString("output") == temporary.uri.toString())
                    it.put("output", "")
            }
        }
    }
}
