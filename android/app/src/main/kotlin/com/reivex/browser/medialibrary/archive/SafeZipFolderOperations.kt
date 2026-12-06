package com.reivex.browser.medialibrary.archive

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

internal object SafeZipFolderPolicy {
    const val MAX_ENTRIES = 1_500
    const val MAX_DEPTH = 16
    const val MAX_COMPONENT_BYTES = 200
    const val MAX_DOCUMENT_ID_CHARS = 4_096
    const val MAX_MIME_TYPE_CHARS = 256
    const val MAX_FILE_BYTES = 256L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024
    const val MAX_ARCHIVE_BYTES = MAX_TOTAL_BYTES + 16L * 1024 * 1024
    fun registerPath(sourceComponents: List<String>, directory: Boolean, seen: MutableMap<String, SeenPath>): List<String> {
        require(sourceComponents.size in 1..MAX_DEPTH && sourceComponents.all { component ->
            component.length <= MAX_COMPONENT_BYTES && component.isNotBlank() && component != "." && component != ".." &&
                component.toByteArray(Charsets.UTF_8).size <= MAX_COMPONENT_BYTES &&
                component.none { it.isISOControl() || it in "/\\:<>\"|?*" }
        }) { "A pasta contém um nome ou caminho incompatível." }
        val normalized = sourceComponents.map { Normalizer.normalize(it, Normalizer.Form.NFC) }
        normalized.indices.forEach { index ->
            val key = normalized.take(index + 1).joinToString("/") { portableKey(it) }
            val wantsDirectory = index < normalized.lastIndex || directory
            val previous = seen[key]
            if (previous == null) {
                seen[key] = SeenPath(wantsDirectory, sourceComponents.take(index + 1), directory && index == normalized.lastIndex)
            } else {
                require(previous.directory && wantsDirectory && previous.spellings == sourceComponents.take(index + 1)) {
                    "A pasta contém nomes duplicados ou conflitantes."
                }
                if (index == normalized.lastIndex) {
                    require(directory && !previous.explicitDirectory) { "A pasta contém nomes duplicados ou conflitantes." }
                    previous.explicitDirectory = true
                }
            }
        }
        return normalized
    }

    // Kept outside the public policy shape so tests can create only validated state through registerPath.
    class SeenPath internal constructor(
        internal val directory: Boolean,
        internal val spellings: List<String>,
        internal var explicitDirectory: Boolean,
    )

    fun requireDestinationDisjoint(destinationIdentity: String?, inputIdentities: Set<String>) {
        require(!destinationIdentity.isNullOrBlank() && destinationIdentity !in inputIdentities) {
            "Escolha uma pasta de destino fora da pasta que será compactada."
        }
    }

    fun registerDocumentIdentity(identity: String, seen: MutableSet<String>) {
        require(identity.isNotBlank() && seen.add(identity)) {
            "A pasta contém uma identidade repetida ou um ciclo de diretórios."
        }
    }

    fun requireNewOutputIdentity(candidate: String?, inputIdentities: Set<String>, existingOutputIdentities: Set<String>) {
        require(!candidate.isNullOrBlank() && candidate !in inputIdentities && candidate !in existingOutputIdentities) {
            "O provedor não confirmou um novo arquivo ZIP exclusivo."
        }
    }

    fun requireFileBytes(entryBytes: Long, totalBytes: Long, nextBytes: Int) {
        require(nextBytes >= 0 && entryBytes <= MAX_FILE_BYTES - nextBytes && totalBytes <= MAX_TOTAL_BYTES - nextBytes) {
            "A pasta excede os limites de compactação."
        }
    }

    fun requireEntryCount(count: Int) {
        require(count in 1..MAX_ENTRIES) { "A pasta contém itens demais." }
    }

    fun requireActive(active: Boolean) {
        if (!active) throw CancellationException("Compactação cancelada.")
    }

    private fun portableKey(component: String) = component.uppercase(Locale.ROOT).lowercase(Locale.ROOT)
}

internal class FolderZipFailure(cause: Throwable, cleanupFailed: Boolean) : IOException(
    if (cleanupFailed) "A compactação falhou e o destino pode conter um arquivo parcial; confira a pasta escolhida."
    else "A compactação falhou; a saída parcial foi removida.", cause,
)

private data class FolderZipEntry(
    val relativePath: List<String>,
    val sourceName: String,
    val mimeType: String,
    val flags: Long,
    val uri: Uri,
    val identity: String,
    val directory: Boolean,
    val size: Long?,
    val modified: Long?,
) {
    val zipName: String get() = relativePath.joinToString("/") + if (directory) "/" else ""
}

private data class FolderSnapshot(val entries: List<FolderZipEntry>, val identities: Set<String>)
private data class SafMetadata(
    val documentId: String,
    val name: String,
    val mimeType: String,
    val size: Long?,
    val modified: Long?,
    val flags: Long,
)

/** Explicit SAF folder packing with bounded manifest, private staging, and no recursive destination cleanup. */
internal object SafeZipFolderOperations {
    const val MIN_ANDROID_API = Build.VERSION_CODES.Q
    const val UNSUPPORTED_ANDROID_MESSAGE =
        "Compactar pastas exige Android 10 ou posterior. Use Selecionar arquivos para criar um ZIP sem subpastas."

    private const val RESERVE_BYTES = 32L * 1024 * 1024
    private const val TIME_LIMIT_NANOS = 120_000_000_000L
    private const val BUFFER_BYTES = 64 * 1024

    suspend fun compress(context: Context, sourceTree: Uri, destinationTree: Uri): String = withContext(Dispatchers.IO) {
        require(Build.VERSION.SDK_INT >= MIN_ANDROID_API) { UNSUPPORTED_ANDROID_MESSAGE }
        require(sourceTree.scheme == "content" && DocumentsContract.isTreeUri(sourceTree)) { "Selecione uma pasta autorizada no seletor SAF." }
        require(destinationTree.scheme == "content" && DocumentsContract.isTreeUri(destinationTree)) { "Escolha uma pasta de destino." }
        val jobContext = coroutineContext
        val startedAt = System.nanoTime()
        fun check() {
            SafeZipFolderPolicy.requireActive(jobContext.isActive)
            if (System.nanoTime() - startedAt > TIME_LIMIT_NANOS) throw IOException("A compactação excedeu 2 minutos.")
        }

        val initial = scan(context, sourceTree, ::check)
        requireDestinationDisjoint(context, sourceTree, destinationTree, initial.identities)
        DocumentFile.fromTreeUri(context, destinationTree)
            ?.takeIf { it.isDirectory && it.canWrite() } ?: error("A pasta de destino não está disponível para gravação.")

        val availableStageBytes = context.cacheDir.usableSpace - RESERVE_BYTES
        val maxStageBytes = minOf(availableStageBytes, SafeZipFolderPolicy.MAX_ARCHIVE_BYTES)
        if (maxStageBytes <= 0) throw IOException("Não há espaço temporário suficiente para criar o ZIP.")
        val staged = File.createTempFile("reivex-zip-folder-", ".stage", context.cacheDir)
        try {
            writeStage(context, initial, staged, maxStageBytes, ::check)
            check()
            val verified = scan(context, sourceTree, ::check)
            require(initial.entries == verified.entries && initial.identities == verified.identities) {
                "A pasta mudou durante a compactação. Nenhum ZIP foi criado no destino."
            }
            check()

            // Re-resolve the selected destination immediately before creating the only external output.
            val currentDestination = DocumentFile.fromTreeUri(context, destinationTree)
                ?.takeIf { it.isDirectory && it.canWrite() } ?: error("A pasta de destino não está mais disponível.")
            requireDestinationDisjoint(context, sourceTree, destinationTree, verified.identities)
            check()
            val outputName = "ReiVex-${UUID.randomUUID().toString().take(12)}.zip"
            require(currentDestination.findFile(outputName) == null) { "O arquivo de saída já existe. Tente novamente." }
            val created = currentDestination.createFile("application/zip", outputName)
                ?: error("Não foi possível criar o arquivo ZIP.")
            var outputVerified = false
            var outputIdentity: String? = null
            try {
                outputIdentity = documentIdentity(context, created.uri)
                val sourceIdentities = verified.identities
                val safeOutput = created.uri.scheme == "content" &&
                    created.uri.authority == currentDestination.uri.authority &&
                    DocumentsContract.isDocumentUri(context, created.uri) &&
                    created.name == outputName && created.isFile && created.length() == 0L &&
                    currentDestination.findFile(outputName)?.uri == created.uri
                require(safeOutput)
                SafeZipFolderPolicy.requireNewOutputIdentity(outputIdentity, sourceIdentities, setOfNotNull(treeIdentity(destinationTree)))
                outputVerified = true
                val sink = context.contentResolver.openOutputStream(created.uri, "w")
                    ?: error("Não foi possível gravar o arquivo ZIP.")
                sink.use { target ->
                    staged.inputStream().buffered().use { input ->
                        val buffer = ByteArray(BUFFER_BYTES)
                        var copied = 0L
                        while (true) {
                            check()
                            val count = input.read(buffer)
                            if (count < 0) break
                            require(copied <= staged.length() - count) { "O ZIP temporário mudou durante a cópia." }
                            target.write(buffer, 0, count)
                            copied += count
                        }
                        require(copied == staged.length()) { "A cópia do ZIP temporário terminou antes do esperado." }
                    }
                    target.flush()
                }
                check()
                require(created.name == outputName && created.length() == staged.length() &&
                    currentDestination.findFile(outputName)?.uri == created.uri) {
                    "O provedor não confirmou o ZIP criado integralmente."
                }
                // Cleanup of the app-private stage must not roll back a verified export.
                outputName
            } catch (failure: Exception) {
                val cleanupFailed = if (!outputVerified) true else {
                    val sameOutput = runCatching {
                        currentDestination.findFile(outputName)?.let { current ->
                            current.isFile && current.uri == created.uri && documentIdentity(context, current.uri) == outputIdentity
                        } == true
                    }.getOrDefault(false)
                    !sameOutput || !runCatching { created.delete() }.getOrDefault(false)
                }
                if (failure is CancellationException && !cleanupFailed) throw failure
                throw FolderZipFailure(failure, cleanupFailed)
            }
        } catch (failure: Exception) {
            val stageRemoved = runCatching { !staged.exists() || staged.delete() }.getOrDefault(false)
            if (!stageRemoved) throw FolderZipFailure(failure, cleanupFailed = true)
            throw failure
        } finally {
            runCatching { if (staged.exists()) staged.delete() }
        }
    }

    @RequiresApi(MIN_ANDROID_API)
    private suspend fun scan(context: Context, tree: Uri, check: () -> Unit): FolderSnapshot {
        val authority = tree.authority ?: error("A pasta selecionada não é válida.")
        require(authority.length <= 256) { "O provedor SAF tem uma identidade inválida." }
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        require(rootId.length <= SafeZipFolderPolicy.MAX_DOCUMENT_ID_CHARS && rootId.none { it.isISOControl() }) {
            "A identidade da pasta excede o limite permitido."
        }
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        val root = metadata(context, rootUri) ?: error("Não foi possível ler a pasta selecionada.")
        require(root.documentId == rootId && rootUri.authority == authority) { "O provedor não confirmou a pasta selecionada." }
        require(root.mimeType == Document.MIME_TYPE_DIR) { "Selecione uma pasta, não um arquivo." }
        require(root.flags and Document.FLAG_VIRTUAL_DOCUMENT.toLong() == 0L) {
            "A pasta selecionada é um documento virtual e não pode ser compactada com segurança."
        }
        val seen = mutableMapOf<String, SafeZipFolderPolicy.SeenPath>()
        val entries = ArrayList<FolderZipEntry>()
        val identities = linkedSetOf<String>()
        val visiting = mutableSetOf<String>()
        var declaredBytes = 0L
        val rootIdentity = "$authority\u0000${root.documentId}"
        SafeZipFolderPolicy.registerDocumentIdentity(rootIdentity, identities)
        val rootComponents = SafeZipFolderPolicy.registerPath(listOf(root.name), directory = true, seen = seen)
        entries += FolderZipEntry(rootComponents, root.name, root.mimeType, root.flags, rootUri, rootIdentity, true, root.size, root.modified)

        suspend fun walk(parentId: String, parentPath: List<String>, depth: Int) {
            check()
            require(depth <= SafeZipFolderPolicy.MAX_DEPTH) { "A pasta excede o limite de profundidade." }
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
            val projection = arrayOf(
                Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE,
                Document.COLUMN_SIZE,
                Document.COLUMN_LAST_MODIFIED,
                Document.COLUMN_FLAGS,
            )
            val cursor = context.contentResolver.query(childrenUri, projection, null, null, null)
                ?: error("Não foi possível listar a pasta selecionada.")
            cursor.use { rows ->
                val idCol = rows.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
                val nameCol = rows.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
                val mimeCol = rows.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
                val sizeCol = rows.getColumnIndexOrThrow(Document.COLUMN_SIZE)
                val modifiedCol = rows.getColumnIndexOrThrow(Document.COLUMN_LAST_MODIFIED)
                val flagsCol = rows.getColumnIndexOrThrow(Document.COLUMN_FLAGS)
                while (rows.moveToNext()) {
                    check()
                    val id = rows.getString(idCol)?.takeIf {
                        it.isNotBlank() && it.length <= SafeZipFolderPolicy.MAX_DOCUMENT_ID_CHARS && it.none { c -> c.isISOControl() }
                    }
                        ?: error("A pasta contém uma identidade SAF inválida ou grande demais.")
                    val name = rows.getString(nameCol)?.takeIf(String::isNotBlank) ?: error("A pasta contém um item sem nome.")
                    val mime = rows.getString(mimeCol)?.takeIf { it.isNotBlank() && it.length <= SafeZipFolderPolicy.MAX_MIME_TYPE_CHARS }
                        ?: error("A pasta contém um tipo inválido ou grande demais.")
                    val flags = rows.getLong(flagsCol)
                    require(flags and Document.FLAG_VIRTUAL_DOCUMENT.toLong() == 0L) {
                        "A pasta contém um documento virtual que não pode ser compactado com segurança."
                    }
                    val directory = mime == Document.MIME_TYPE_DIR
                    require(mime.lowercase(Locale.ROOT) !in setOf("inode/symlink", "application/x-symlink")) {
                        "A pasta contém um link que não pode ser compactado com segurança."
                    }
                    val size = rows.getLong(sizeCol).takeIf { !rows.isNull(sizeCol) && it >= 0 }
                    val modified = rows.getLong(modifiedCol).takeIf { !rows.isNull(modifiedCol) && it >= 0 }
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    require(uri.authority == authority && DocumentsContract.isDocumentUri(context, uri)) {
                        "A pasta contém um item fora do provedor SAF selecionado."
                    }
                    val parentUri = DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
                    require(DocumentsContract.isChildDocument(context.contentResolver, parentUri, uri)) {
                        "O provedor SAF não confirmou a relação entre a pasta e um de seus itens."
                    }
                    val identity = "$authority\u0000$id"
                    SafeZipFolderPolicy.registerDocumentIdentity(identity, identities)
                    val path = SafeZipFolderPolicy.registerPath(parentPath + name, directory, seen)
                    SafeZipFolderPolicy.requireEntryCount(entries.size + 1)
                    if (!directory) {
                        require(size == null || size <= SafeZipFolderPolicy.MAX_FILE_BYTES) { "Um arquivo excede o limite de compactação." }
                        if (size != null) {
                            require(declaredBytes <= SafeZipFolderPolicy.MAX_TOTAL_BYTES - size) { "A pasta excede o limite total." }
                            declaredBytes += size
                        }
                    }
                    val item = FolderZipEntry(path, name, mime, flags, uri, identity, directory, size, modified)
                    entries += item
                    if (directory) {
                        require(visiting.add(identity)) { "A pasta contém um ciclo de diretórios." }
                        walk(id, path, depth + 1)
                        visiting.remove(identity)
                    }
                }
            }
        }

        visiting += rootIdentity
        walk(root.documentId, rootComponents, 1)
        SafeZipFolderPolicy.requireEntryCount(entries.size)
        return FolderSnapshot(entries.sortedBy { it.zipName }, identities)
    }

    private fun metadata(context: Context, uri: Uri): SafMetadata? {
        val projection = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
        )
        val cursor = context.contentResolver.query(uri, projection, null, null, null) ?: return null
        cursor.use { rows ->
            if (!rows.moveToFirst()) return null
            val id = rows.getString(rows.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)) ?: return null
            val name = rows.getString(rows.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)) ?: return null
            val mime = rows.getString(rows.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)) ?: return null
            if (id.isBlank() || id.length > SafeZipFolderPolicy.MAX_DOCUMENT_ID_CHARS || id.any { it.isISOControl() } ||
                name.length > SafeZipFolderPolicy.MAX_COMPONENT_BYTES || mime.isBlank() || mime.length > SafeZipFolderPolicy.MAX_MIME_TYPE_CHARS) return null
            val sizeCol = rows.getColumnIndexOrThrow(Document.COLUMN_SIZE)
            val modifiedCol = rows.getColumnIndexOrThrow(Document.COLUMN_LAST_MODIFIED)
            val flagsCol = rows.getColumnIndexOrThrow(Document.COLUMN_FLAGS)
            return SafMetadata(
                id, name, mime,
                rows.getLong(sizeCol).takeIf { !rows.isNull(sizeCol) && it >= 0 },
                rows.getLong(modifiedCol).takeIf { !rows.isNull(modifiedCol) && it >= 0 },
                rows.getLong(flagsCol),
            )
        }
    }

    private suspend fun writeStage(
        context: Context,
        snapshot: FolderSnapshot,
        staged: File,
        maxStageBytes: Long,
        check: () -> Unit,
    ) {
        var totalBytes = 0L
        FileOutputStream(staged).use { file ->
            val bounded = FolderBoundedOutputStream(file, maxStageBytes, check)
            val zip = ZipOutputStream(bounded)
            try {
                val buffer = ByteArray(BUFFER_BYTES)
                for (entry in snapshot.entries) {
                    check()
                    val current = metadata(context, entry.uri) ?: error("Um item da pasta não está mais disponível.")
                    require(current.documentId == entry.identity.substringAfter('\u0000') &&
                        current.name == entry.sourceName && current.mimeType == entry.mimeType && current.flags == entry.flags &&
                        current.size == entry.size && current.modified == entry.modified) {
                        "A pasta mudou durante a compactação."
                    }
                    zip.putNextEntry(ZipEntry(entry.zipName))
                    if (!entry.directory) {
                        val input = context.contentResolver.openInputStream(entry.uri) ?: error("Um arquivo da pasta não está disponível.")
                        var entryBytes = 0L
                        input.use { source ->
                            while (true) {
                                check()
                                val count = source.read(buffer)
                                if (count < 0) break
                                SafeZipFolderPolicy.requireFileBytes(entryBytes, totalBytes, count)
                                entryBytes += count
                                totalBytes += count
                                zip.write(buffer, 0, count)
                            }
                        }
                        require(entry.size == null || entryBytes == entry.size) { "Um arquivo mudou de tamanho durante a compactação." }
                        val after = metadata(context, entry.uri) ?: error("Um arquivo da pasta desapareceu durante a compactação.")
                        require(after.documentId == current.documentId && after.mimeType == current.mimeType &&
                            after.flags == current.flags && after.size == current.size && after.modified == current.modified) {
                            "Um arquivo mudou durante a compactação."
                        }
                    }
                    zip.closeEntry()
                }
                zip.finish()
                zip.flush()
                check()
                file.fd.sync()
            } finally {
                zip.close()
            }
            check()
        }
        require(staged.length() <= maxStageBytes && staged.length() <= SafeZipFolderPolicy.MAX_ARCHIVE_BYTES) {
            "O ZIP excede o limite temporário de compactação."
        }
    }

    private class FolderBoundedOutputStream(
        output: OutputStream,
        private val limit: Long,
        private val check: () -> Unit,
    ) : FilterOutputStream(output) {
        private var count = 0L
        override fun write(value: Int) {
            check()
            if (count >= limit) throw IOException("O ZIP excede o limite temporário de compactação.")
            out.write(value)
            count++
        }
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            if (length == 0) return
            check()
            if (count > limit - length) throw IOException("O ZIP excede o limite temporário de compactação.")
            out.write(buffer, offset, length)
            count += length
        }
    }

    private fun treeIdentity(tree: Uri): String? = runCatching {
        val authority = tree.authority ?: return@runCatching null
        val id = DocumentsContract.getTreeDocumentId(tree)
        if (authority.length > 256 || id.length > SafeZipFolderPolicy.MAX_DOCUMENT_ID_CHARS || id.any { it.isISOControl() }) null
        else "$authority\u0000$id"
    }.getOrNull()

    @RequiresApi(MIN_ANDROID_API)
    private fun requireDestinationDisjoint(context: Context, sourceTree: Uri, destinationTree: Uri, inputIdentities: Set<String>) {
        SafeZipFolderPolicy.requireDestinationDisjoint(treeIdentity(destinationTree), inputIdentities)
        // The complete bounded scan above already rejects every descendant identity.
        // Cross-check the provider's view when both trees are on that provider.
        if (sourceTree.authority != destinationTree.authority) return
        val sourceRoot = DocumentsContract.buildDocumentUriUsingTree(sourceTree, DocumentsContract.getTreeDocumentId(sourceTree))
        val destinationDocument = DocumentsContract.buildDocumentUriUsingTree(
            destinationTree, DocumentsContract.getTreeDocumentId(destinationTree),
        )
        val nested = runCatching {
            DocumentsContract.isChildDocument(context.contentResolver, sourceRoot, destinationDocument)
        }.getOrElse { throw IllegalArgumentException("O provedor não confirmou que o destino está fora da pasta de origem.", it) }
        require(!nested) { "Escolha uma pasta de destino fora da pasta que será compactada." }
    }

    private fun documentIdentity(context: Context, uri: Uri): String? = runCatching {
        if (!DocumentsContract.isDocumentUri(context, uri)) return@runCatching null
        val authority = uri.authority ?: return@runCatching null
        val id = DocumentsContract.getDocumentId(uri)
        if (authority.length > 256 || id.length > SafeZipFolderPolicy.MAX_DOCUMENT_ID_CHARS || id.any { it.isISOControl() }) null
        else "$authority\u0000$id"
    }.getOrNull()
}
