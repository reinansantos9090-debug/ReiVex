package com.reivex.browser.downloads

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import java.io.FileNotFoundException
import java.util.Locale
import kotlinx.coroutines.CancellationException

/** A document visible through the user-selected SAF tree. */
data class SafFileEntry(
    val uri: Uri,
    val name: String,
    val mimeType: String,
    val size: Long?,
    val isDirectory: Boolean,
    internal val canBatchRename: Boolean = false,
)

/**
 * The host bridges this manager to the durable download catalog. Return a reason for any
 * URI that is owned by a pending/active transfer or otherwise must not be changed in Files.
 * After SAF renames a document, persist the provider-returned URI wherever the catalog held
 * the old reference, including display names and host-owned aliases. This callback must not
 * delete or recreate catalog rows or alter a download's resume state.
 */
interface FileManagerDownloadCatalog {
    fun operationBlockReason(uri: Uri): String?
    fun onFileRenamed(oldUri: Uri, newUri: Uri, newName: String)
}

interface SafFileManagerRepository {
    fun list(directory: Uri): List<SafFileEntry>
    fun resolveFileForOpen(uri: Uri, parentDirectory: Uri): SafFileEntry
    fun rename(uri: Uri, parentDirectory: Uri, newName: String): Uri
    fun delete(uri: Uri, parentDirectory: Uri)
}

/** SAF-only file operations scoped to a persistently granted tree. */
class AndroidSafFileManagerRepository internal constructor(
    private val treeUri: Uri,
    private val catalog: FileManagerDownloadCatalog,
    private val gateway: SafFileManagerGateway,
) : SafFileManagerRepository {
    constructor(context: Context, treeUri: Uri, catalog: FileManagerDownloadCatalog) :
        this(treeUri, catalog, AndroidSafFileManagerGateway(context.applicationContext))

    init {
        require(treeUri.scheme == "content" && DocumentsContract.isTreeUri(treeUri)) {
            "Escolha uma pasta para gerenciar arquivos."
        }
        ensureGrant()
    }

    override fun list(directory: Uri): List<SafFileEntry> {
        ensureGrant()
        requireWithinTree(directory)
        return gateway.list(treeUri, directory)
            .distinctBy { it.uri }
            .sortedWith(compareBy<SafFileEntry>({ !it.isDirectory }, { it.name.lowercase(Locale.ROOT) }))
    }

    override fun resolveFileForOpen(uri: Uri, parentDirectory: Uri): SafFileEntry {
        ensureGrant()
        val (normalizedFile, _) = requireFileMember(uri, parentDirectory)
        return gateway.readFile(normalizedFile)
            ?.takeIf { it.uri == normalizedFile && !it.isDirectory }
            ?: throw IllegalStateException("O arquivo não está mais disponível nesta pasta.")
    }

    override fun rename(uri: Uri, parentDirectory: Uri, newName: String): Uri {
        ensureGrant()
        val (normalizedFile, normalizedParent) = requireFileMember(uri, parentDirectory)
        val name = validateName(newName)
        val collision = list(normalizedParent).any { it.uri != normalizedFile && it.name.equals(name, ignoreCase = true) }
        check(!collision) { "Já existe um arquivo com esse nome." }
        ensureGrant()
        val (liveFile, liveParent) = requireFileMember(normalizedFile, normalizedParent)
        checkCatalogAllows(liveFile)
        val renamed = gateway.rename(liveFile, name)
            ?: throw IllegalStateException("O provedor não conseguiu renomear o arquivo.")
        val normalized = gateway.normalizeWithinTree(treeUri, renamed)
            ?: throw FileManagerProviderUriException(renamed)
        if (!gateway.isDirectory(liveParent) || !gateway.isMember(treeUri, liveParent, normalized) ||
            !gateway.isFileDocument(normalized)) {
            throw FileManagerProviderUriException(renamed)
        }
        try {
            // Call even when old and new URI match: some providers keep the URI stable while
            // the catalog still needs the user's new display name.
            catalog.onFileRenamed(liveFile, normalized, name)
        } catch (failure: Exception) {
            throw FileManagerCatalogUpdateException(normalized, failure)
        }
        return normalized
    }

    internal fun previewBatchRename(
        directory: Uri,
        selected: List<SafFileEntry>,
        operation: DownloadRenameRule.Operation,
    ): SafBatchRenamePlan {
        require(selected.size in 1..SAF_BATCH_RENAME_LIMIT && selected.map { it.uri }.toSet().size == selected.size)
        val bridge = catalog as? SafBatchRenameCatalog
            ?: throw IllegalStateException("A renomeação em lote não está disponível nesta pasta.")
        val live = list(directory)
        val names = live.mapTo(hashSetOf()) { safRenameNameKey(it.name) }
        val entries = live.associateBy { it.uri }
        val owners = bridge.reviewBatchOwners(selected.filter { entries[it.uri] == it && it.canBatchRename }
            .mapTo(linkedSetOf()) { it.uri })
        val proposed = selected.associateWith { item ->
            DownloadRenameRule.preview(item.name, enabled = true, operation).proposedFilename
                ?.takeIf { name ->
                    name != item.name && isSafeSafBatchName(item.name) && isSafeSafBatchName(name) &&
                        DownloadRenameRule.extension(name) == DownloadRenameRule.extension(item.name)
                }
        }
        val conflicts = proposed.values.filterNotNull().groupingBy(::safRenameNameKey).eachCount()
        val targets = mutableListOf<SafBatchRenameTarget>()
        val previews = selected.map { item ->
            val name = proposed.getValue(item)
            val key = name?.let(::safRenameNameKey)
            val owner = owners[item.uri]
            val reason = when {
                entries[item.uri] != item || item.isDirectory || !item.canBatchRename ->
                    "Arquivo alterado ou sem suporte a renomeação."
                owner == null -> "Não é um download concluído e identificado nesta pasta."
                key == null -> "A regra não produz um novo nome válido."
                key in names || conflicts[key] != 1 -> "Nome em conflito na pasta ou na seleção."
                else -> null
            }
            if (reason == null) targets += SafBatchRenameTarget(item, checkNotNull(name), checkNotNull(owner))
            SafBatchRenamePreview(item.name, name, reason)
        }
        return SafBatchRenamePlan(directory, previews, this, targets)
    }

    /** SAF and SQLite are separate systems; never retry or undo a provider mutation automatically. */
    internal fun applyBatchRename(plan: SafBatchRenamePlan, scopeCurrent: () -> Boolean): SafBatchRenameResult {
        require(plan.repository === this)
        val bridge = catalog as? SafBatchRenameCatalog
            ?: throw IllegalStateException("A renomeação em lote não está disponível nesta pasta.")
        var completed = 0
        for ((index, target) in plan.targets.withIndex()) {
            val remaining = plan.targets.size - index
            if (!scopeCurrent()) return SafBatchRenameResult(completed, remaining, "A pasta mudou. O lote foi interrompido.")
            val old = target.entry
            val siblings = try {
                list(plan.directory)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return SafBatchRenameResult(completed, remaining, "Não foi possível verificar a pasta. O lote foi interrompido.")
            }
            val current = siblings.singleOrNull { it.uri == old.uri }
            if (current != old || siblings.any { safRenameNameKey(it.name) == safRenameNameKey(target.newName) }) {
                return SafBatchRenameResult(completed, remaining, "Um arquivo ou nome mudou. Atualize a prévia.")
            }
            var providerInvoked = false
            var adjustedName = false
            try {
                val owned = bridge.withBatchFileOwnership(target.owner) {
                    ensureGrant()
                    check(scopeCurrent()) { "Stale folder" }
                    val latest = list(plan.directory)
                    check(latest.singleOrNull { it.uri == old.uri } == old &&
                        latest.none { safRenameNameKey(it.name) == safRenameNameKey(target.newName) })
                    providerInvoked = true
                    // A thrown provider call can still have changed the document.
                    val returned = gateway.rename(old.uri, target.newName) ?: error("Rename not confirmed")
                    val normalized = gateway.normalizeWithinTree(treeUri, returned) ?: error("Invalid provider result")
                    val listed = list(plan.directory)
                    val renamed = listed.singleOrNull { it.uri == normalized }
                    val actual = gateway.readFile(normalized)
                    check(renamed != null && !renamed.isDirectory && actual != null && !actual.isDirectory &&
                        actual.uri == normalized && renamed.name == actual.name && actual.mimeType == old.mimeType &&
                        isSafeSafBatchName(actual.name) &&
                        DownloadRenameRule.extension(actual.name) == DownloadRenameRule.extension(old.name) &&
                        (old.size == null || actual.size == old.size) &&
                        (normalized == old.uri || (latest.none { it.uri == normalized } && listed.none { it.uri == old.uri })))
                    bridge.rebindBatchFile(target.owner, normalized, actual.name)
                    adjustedName = actual.name != target.newName
                }
                if (!owned) return SafBatchRenameResult(completed, remaining, "O download mudou. Atualize a prévia.")
                completed++
                if (adjustedName) return SafBatchRenameResult(completed, remaining - 1,
                    "O provedor ajustou um nome. Confira o nome real antes de continuar.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return if (providerInvoked) SafBatchRenameResult(completed, remaining - 1,
                    "Não foi possível confirmar um arquivo. Confira a pasta; os itens seguintes não foram alterados.")
                else SafBatchRenameResult(completed, remaining, "Não foi possível verificar o arquivo ou a permissão.")
            }
        }
        return SafBatchRenameResult(completed, 0)
    }

    override fun delete(uri: Uri, parentDirectory: Uri) {
        ensureGrant()
        val (normalizedFile, _) = requireFileMember(uri, parentDirectory)
        ensureGrant()
        val (liveFile, _) = requireFileMember(normalizedFile, parentDirectory)
        checkCatalogAllows(liveFile)
        check(gateway.delete(liveFile)) { "O provedor não conseguiu apagar o arquivo." }
    }

    private fun requireFileMember(uri: Uri, parentDirectory: Uri): Pair<Uri, Uri> {
        requireWithinTree(uri)
        requireWithinTree(parentDirectory)
        val normalizedFile = gateway.normalizeWithinTree(treeUri, uri)
        val normalizedParent = gateway.normalizeWithinTree(treeUri, parentDirectory)
        check(normalizedFile != null && normalizedParent != null && normalizedFile != normalizedParent &&
            gateway.isDirectory(normalizedParent) && gateway.isMember(treeUri, normalizedParent, normalizedFile)) {
            "O arquivo não está mais nesta pasta. Atualize a lista e tente novamente."
        }
        check(gateway.isFileDocument(normalizedFile)) { "Pastas ou documentos indisponíveis não podem ser alterados por esta tela." }
        checkCatalogAllows(normalizedFile)
        return normalizedFile to normalizedParent
    }

    private fun checkCatalogAllows(uri: Uri) {
        catalog.operationBlockReason(uri)?.let { throw IllegalStateException(it) }
    }

    private fun ensureGrant() {
        check(gateway.hasPersistedReadWriteGrant(treeUri)) {
            "A permissão desta pasta não está disponível. Escolha a pasta novamente."
        }
    }

    private fun requireWithinTree(uri: Uri) {
        require(uri.scheme == "content" && DocumentsContract.isTreeUri(treeUri)) { "Pasta não disponível" }
        require(uri == treeUri || gateway.normalizeWithinTree(treeUri, uri) != null) { "Arquivo fora da pasta escolhida." }
    }

    private fun validateName(value: String): String {
        val name = value.trim()
        require(name.isNotBlank() && name.length <= 240 && name !in setOf(".", "..")) { "Nome de arquivo inválido." }
        require(name.none { it == '/' || it == '\\' || it.code < 0x20 }) { "Nome de arquivo inválido." }
        return name
    }
}

/** Small seam around provider behavior so rename, collision, denial and failure paths are testable. */
internal interface SafFileManagerGateway {
    fun hasPersistedReadWriteGrant(treeUri: Uri): Boolean
    fun normalizeWithinTree(treeUri: Uri, documentUri: Uri): Uri?
    fun isMember(treeUri: Uri, parentDirectory: Uri, documentUri: Uri): Boolean
    fun isDirectory(documentUri: Uri): Boolean
    fun isFileDocument(documentUri: Uri): Boolean
    fun readFile(documentUri: Uri): SafFileEntry?
    fun list(treeUri: Uri, directoryUri: Uri): List<SafFileEntry>
    fun rename(uri: Uri, newName: String): Uri?
    fun delete(uri: Uri): Boolean
}

/**
 * Normalize an SAF document URI under the selected tree. A child URI built with
 * buildDocumentUriUsingTree also satisfies DocumentsContract.isTreeUri, so only the
 * selected tree URI itself may be decoded with getTreeDocumentId.
 */
internal fun normalizeSafDocumentWithinTree(
    treeUri: Uri,
    documentUri: Uri,
    isDescendant: (parent: Uri, child: Uri) -> Boolean,
): Uri? {
    if (treeUri.scheme != "content" || documentUri.scheme != "content" ||
        treeUri.authority != documentUri.authority) return null
    val treeId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return null
    val documentId = if (documentUri == treeUri) treeId else
        runCatching { DocumentsContract.getDocumentId(documentUri) }.getOrNull() ?: return null
    val normalized = runCatching {
        DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
    }.getOrNull() ?: return null
    val root = runCatching { DocumentsContract.buildDocumentUriUsingTree(treeUri, treeId) }.getOrNull() ?: return null
    return normalized.takeIf {
        it == root || runCatching { isDescendant(root, it) }.getOrDefault(false)
    }
}

private class AndroidSafFileManagerGateway(private val context: Context) : SafFileManagerGateway {
    private val resolver: ContentResolver get() = context.contentResolver

    override fun hasPersistedReadWriteGrant(treeUri: Uri): Boolean = resolver.persistedUriPermissions.any {
        it.uri == treeUri && it.isReadPermission && it.isWritePermission
    }

    override fun normalizeWithinTree(treeUri: Uri, documentUri: Uri): Uri? =
        normalizeSafDocumentWithinTree(treeUri, documentUri) { parent, child ->
            DocumentsContract.isChildDocument(resolver, parent, child)
        }

    override fun isMember(treeUri: Uri, parentDirectory: Uri, documentUri: Uri): Boolean {
        val parent = normalizeWithinTree(treeUri, parentDirectory) ?: return false
        val child = normalizeWithinTree(treeUri, documentUri) ?: return false
        return parent != child && runCatching { DocumentsContract.isChildDocument(resolver, parent, child) }.getOrDefault(false)
    }

    override fun isDirectory(documentUri: Uri): Boolean =
        resolver.getType(documentUri) == DocumentsContract.Document.MIME_TYPE_DIR

    override fun isFileDocument(documentUri: Uri): Boolean =
        resolver.getType(documentUri)?.let { it != DocumentsContract.Document.MIME_TYPE_DIR } == true

    override fun readFile(documentUri: Uri): SafFileEntry? =
        resolver.queryRows(documentUri, arrayOf(
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )) { cursor ->
            if (!cursor.moveToFirst()) return@queryRows null
            val name = cursor.getString(cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME))
                ?.takeIf(String::isNotBlank) ?: return@queryRows null
            val mime = cursor.getString(cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE))
                ?.takeIf(String::isNotBlank) ?: "application/octet-stream"
            val sizeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val size = if (sizeColumn >= 0 && !cursor.isNull(sizeColumn))
                cursor.getLong(sizeColumn).takeIf { it >= 0L } else null
            SafFileEntry(documentUri, name, mime, size, mime == DocumentsContract.Document.MIME_TYPE_DIR)
        }

    private inline fun <T> ContentResolver.queryRows(uri: Uri, projection: Array<String>, block: (Cursor) -> T): T {
        val cursor = query(uri, projection, null, null, null) ?: throw FileNotFoundException("Pasta não disponível")
        return cursor.use(block)
    }

    override fun list(treeUri: Uri, directoryUri: Uri): List<SafFileEntry> {
        val parent = normalizeWithinTree(treeUri, directoryUri) ?: throw FileNotFoundException("Pasta não disponível")
        if (!isDirectory(parent)) throw FileNotFoundException("Pasta não disponível")
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, DocumentsContract.getDocumentId(parent))
        return resolver.queryRows(childrenUri, arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_FLAGS,
        )) { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val flagsColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_FLAGS)
            buildList {
                while (cursor.moveToNext()) {
                    val id = cursor.getString(idColumn) ?: continue
                    val name = cursor.getString(nameColumn) ?: continue
                    val mime = cursor.getString(mimeColumn) ?: "application/octet-stream"
                    val child = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                    val size = if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) cursor.getLong(sizeColumn).takeIf { it >= 0L } else null
                    val flags = if (flagsColumn >= 0) cursor.getInt(flagsColumn) else 0
                    add(SafFileEntry(child, name, mime, size, mime == DocumentsContract.Document.MIME_TYPE_DIR,
                        canBatchRename = flags and DocumentsContract.Document.FLAG_SUPPORTS_RENAME != 0 &&
                            flags and DocumentsContract.Document.FLAG_VIRTUAL_DOCUMENT == 0))
                }
            }
        }
    }

    override fun rename(uri: Uri, newName: String): Uri? = DocumentsContract.renameDocument(resolver, uri, newName)
    override fun delete(uri: Uri): Boolean = DocumentsContract.deleteDocument(resolver, uri)
}

/** The provider rename has succeeded, but the catalog callback could not persist its new URI. */
class FileManagerCatalogUpdateException(val renamedUri: Uri, cause: Throwable) :
    IllegalStateException("O arquivo foi renomeado, mas a referência do ReiVex não foi atualizada.", cause)

/** SAF reported success, but the returned document could not be verified inside the granted tree. */
class FileManagerProviderUriException(val providerUri: Uri) :
    IllegalStateException("O provedor renomeou o arquivo, mas retornou um endereço que não pôde ser verificado.")

/** Default host adapter: protect incomplete jobs and move completed catalog references on rename. */
internal class DownloadStoreFileManagerCatalog(
    private val context: Context,
    private val store: DownloadStore,
    private val onRename: (Uri, Uri) -> Unit,
) : FileManagerDownloadCatalog, SafBatchRenameCatalog {
    override fun reviewBatchOwners(uris: Set<Uri>): Map<Uri, SafRenameOwnership> =
        store.reviewSafBatchOwners(uris.associateWith { DownloadFileKeys.fileKeys(context, it.toString()) })

    override fun withBatchFileOwnership(owner: SafRenameOwnership, action: () -> Unit): Boolean {
        val liveKeys = DownloadFileKeys.fileKeys(context, owner.output)
        val reviewedInode = owner.keys.firstOrNull { it.startsWith("inode:") }
        // Fail closed if a formerly available physical identity changed/disappeared.
        if (reviewedInode != null && reviewedInode !in liveKeys) return false
        return store.withSafBatchOwner(owner, action)
    }

    override fun rebindBatchFile(owner: SafRenameOwnership, newUri: Uri, actualName: String) {
        val keys = DownloadFileKeys.fileKeys(context, newUri.toString())
        val previousInode = owner.keys.firstOrNull { it.startsWith("inode:") }
        val currentInode = keys.firstOrNull { it.startsWith("inode:") }
        check(previousInode == null || currentInode == null || previousInode == currentInode) {
            "O arquivo retornado pelo provedor não pôde ser confirmado."
        }
        check(store.rebindSafBatchOutput(owner, newUri, actualName, keys)) {
            "A referência do download mudou."
        }
        val oldUri = Uri.parse(owner.output)
        if (oldUri != newUri) onRename(oldUri, newUri)
    }

    override fun operationBlockReason(uri: Uri): String? = store.all().firstOrNull { item ->
        item.state != "COMPLETE" && itemReferences(item, uri)
    }?.let { "Este arquivo pertence a um download não concluído e não pode ser alterado por aqui." }

    override fun onFileRenamed(oldUri: Uri, newUri: Uri, newName: String) {
        val matches = store.all().filter { item -> itemReferences(item, oldUri) }
        val keys = if (matches.isNotEmpty()) DownloadFileKeys.fileKeys(context, newUri.toString()) else emptySet()
        matches.forEach { item ->
            store.mutate(item.id) { row ->
                if (sameDocumentReference(row.optString("output"), oldUri)) {
                    row.put("output", newUri.toString())
                        .put("outputKeys", org.json.JSONArray(keys.toList()))
                        .put("outputKeysAt", System.currentTimeMillis())
                }
                if (sameDocumentReference(row.optString("transferUri"), oldUri)) row.put("transferUri", newUri.toString())
                row.put("name", newName).put("serverNameResolved", true)
                val virtual = Uri.parse(row.optString("virtualUri"))
                if (virtual.scheme != null && virtual.authority != null && virtual.pathSegments.isNotEmpty()) {
                    row.put("virtualUri", Uri.Builder().scheme(virtual.scheme).authority(virtual.authority).apply {
                        virtual.pathSegments.dropLast(1).forEach(::appendPath)
                        appendPath(newName)
                    }.build().toString())
                }
            }
        }
        if (oldUri != newUri) onRename(oldUri, newUri)
    }

    private fun itemReferences(item: DownloadItem, uri: Uri): Boolean =
        sameDocumentReference(item.output, uri) || sameDocumentReference(item.json.optString("transferUri"), uri)

    private fun sameDocumentReference(raw: String, uri: Uri): Boolean {
        if (raw == uri.toString()) return true
        val previous = Uri.parse(raw)
        if (previous.authority != uri.authority) return false
        val previousId = runCatching { DocumentsContract.getDocumentId(previous) }.getOrNull() ?: return false
        val currentId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return false
        return previousId == currentId
    }
}
