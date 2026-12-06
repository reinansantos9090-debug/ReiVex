package com.reivex.browser.torrent

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class TorrentTreeEntry(val uri: Uri, val path: List<String>, val size: Long)
internal data class TorrentCreationTree(val rootName: String, val files: List<TorrentTreeEntry>)
internal class TorrentTreeReadFailure(message: String) : IOException(message)
private data class PendingDirectory(val id: String, val path: List<String>)

private val treeProjection = arrayOf(
    Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
    Document.COLUMN_FLAGS, Document.COLUMN_SIZE,
)

/** Uses only the temporary read grant for the folder explicitly picked by the user. */
internal suspend fun readTorrentCreationTree(resolver: ContentResolver, tree: Uri): TorrentCreationTree =
    withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw TorrentTreeReadFailure("Escolher uma pasta exige Android 10 ou posterior. Você ainda pode escolher arquivos.")
        }
        if (tree.scheme != ContentResolver.SCHEME_CONTENT || tree.authority.isNullOrBlank() ||
            !DocumentsContract.isTreeUri(tree)) throw TorrentTreeReadFailure("A pasta selecionada não é válida.")
        val rootId = validTreeDocumentId(DocumentsContract.getTreeDocumentId(tree))
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        val rootName = resolver.query(rootUri, treeProjection, null, null, null)?.use { row ->
            if (!row.moveToFirst() || row.treeText(Document.COLUMN_DOCUMENT_ID) != rootId ||
                row.treeText(Document.COLUMN_MIME_TYPE) != Document.MIME_TYPE_DIR || row.isVirtual()) {
                throw TorrentTreeReadFailure("O provedor não confirmou a pasta selecionada.")
            }
            TorrentCreateMetainfo.portableLeaf(row.treeText(Document.COLUMN_DISPLAY_NAME))
        } ?: throw TorrentTreeReadFailure("Não foi possível ler a pasta selecionada.")
        val pending = ArrayDeque<PendingDirectory>()
        pending.add(PendingDirectory(rootId, emptyList()))
        val seen = mutableSetOf(rootId)
        val files = mutableListOf<TorrentTreeEntry>()
        var total = 0L
        while (pending.isNotEmpty()) {
            ensureActive()
            val (parentId, parentPath) = pending.removeFirst()
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
            resolver.query(childrenUri, treeProjection, null, null, null)?.use { rows ->
                if (rows.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) {
                    throw TorrentTreeReadFailure("O provedor ainda está carregando a pasta. Tente novamente.")
                }
                while (rows.moveToNext()) {
                    ensureActive()
                    val id = validTreeDocumentId(rows.treeText(Document.COLUMN_DOCUMENT_ID))
                    if (!seen.add(id) || seen.size > 513) throw TorrentTreeReadFailure("A pasta excede o limite ou contém um item repetido.")
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    if (!DocumentsContract.isChildDocument(resolver, parentUri, uri)) {
                        throw TorrentTreeReadFailure("O provedor não confirmou que o item pertence à pasta.")
                    }
                    val mime = rows.treeText(Document.COLUMN_MIME_TYPE).lowercase(Locale.ROOT)
                    if (rows.isVirtual() || mime == "inode/symlink" || mime == "application/x-symlink") {
                        throw TorrentTreeReadFailure("A pasta contém um atalho ou documento virtual.")
                    }
                    val path = TorrentCreateMetainfo.validatedPath(parentPath + rows.treeText(Document.COLUMN_DISPLAY_NAME))
                    if (mime == Document.MIME_TYPE_DIR) {
                        pending.add(PendingDirectory(id, path))
                    } else {
                        val sizeColumn = rows.getColumnIndexOrThrow(Document.COLUMN_SIZE)
                        if (rows.isNull(sizeColumn)) throw TorrentTreeReadFailure("A pasta contém um arquivo de tamanho desconhecido.")
                        val size = rows.getLong(sizeColumn)
                        if (size !in 1..(TorrentCreateMetainfo.MAX_FILE_SIZE_BYTES - total)) {
                            throw TorrentTreeReadFailure("A pasta contém um arquivo vazio ou excede o tamanho permitido.")
                        }
                        if (files.size >= TorrentCreateMetainfo.MAX_MULTI_FILES) {
                            throw TorrentTreeReadFailure("A pasta contém mais de 128 arquivos.")
                        }
                        total += size
                        files += TorrentTreeEntry(uri, path, size)
                    }
                }
            } ?: throw TorrentTreeReadFailure("Não foi possível listar todos os itens da pasta.")
        }
        if (files.isEmpty()) throw TorrentTreeReadFailure("A pasta não contém arquivos.")
        TorrentCreationTree(rootName, files.sortedBy { it.path.joinToString("/") })
    }

private fun Cursor.treeText(column: String): String =
    getString(getColumnIndexOrThrow(column))?.takeIf { it.isNotBlank() && it.length <= 4096 }
        ?: throw TorrentTreeReadFailure("O provedor retornou informações incompletas.")

private fun Cursor.isVirtual(): Boolean =
    getLong(getColumnIndexOrThrow(Document.COLUMN_FLAGS)) and Document.FLAG_VIRTUAL_DOCUMENT.toLong() != 0L

private fun validTreeDocumentId(id: String): String = id.takeIf {
    it.isNotBlank() && it.length <= 4096 && it.none(Char::isISOControl)
} ?: throw TorrentTreeReadFailure("O provedor retornou uma identidade de arquivo inválida.")
