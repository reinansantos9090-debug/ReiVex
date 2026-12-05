package com.reivex.browser.medialibrary.archive

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.reivex.browser.archives.ArchiveIndex
import com.reivex.browser.archives.ArchivePreviewRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal object SafeZipPathPolicy {
    const val MAX_ENTRIES = 1_500
    const val MAX_ENTRY_BYTES = 256L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024
    const val MAX_AUTOMATIC_SOURCE_BYTES = MAX_TOTAL_BYTES + 16L * 1024 * 1024

    fun register(raw: String, directory: Boolean, seen: MutableMap<String, Boolean>): List<String> {
        val value = Normalizer.normalize(raw, Normalizer.Form.NFC)
        val name = if (directory) value.removeSuffix("/") else value
        val parts = name.split('/')
        require(parts.size in 1..16 && parts.all { part ->
            part.isNotBlank() && part != "." && part != ".." &&
                part.toByteArray(Charsets.UTF_8).size <= 200 &&
                part.none { it.isISOControl() || it in "\\:<>\"|?*" }
        }) { "O ZIP contém um caminho inválido." }
        parts.indices.forEach { index ->
            val key = parts.take(index + 1).joinToString("/") { it.lowercase(Locale.ROOT) }
            val wantsDirectory = index < parts.lastIndex || directory
            val old = seen[key]
            require(old == null || (old && wantsDirectory)) { "O ZIP contém nomes duplicados." }
            if (old == null) seen[key] = wantsDirectory
        }
        return parts
    }

    /**
     * The unattended path validates the complete catalog before opening the output tree.
     * Manual extraction keeps its own established limits. Extremely compressible inputs
     * are intentionally left for an explicit manual decision.
     */
    fun validateAutomatic(catalog: List<ArchivePreviewRow>): Map<String, ArchivePreviewRow> {
        require(catalog.size in 1..MAX_ENTRIES) { "O ZIP está vazio ou excede o limite de itens." }
        val entries = LinkedHashMap<String, ArchivePreviewRow>()
        val paths = mutableMapOf<String, Boolean>()
        val directorySpellings = mutableMapOf<String, String>()
        var declaredBytes = 0L
        var declaredCompressedBytes = 0L
        for (entry in catalog) {
            require(!entry.encrypted) { "ZIP criptografado." }
            require(!entry.unixLink && entry.method in setOf(ZipEntry.STORED, ZipEntry.DEFLATED)) {
                "O ZIP contém um tipo de item não compatível."
            }
            require(entries.put(entry.rawName, entry) == null) { "O ZIP contém nomes duplicados." }
            require(entry.rawName.none { it.category == CharCategory.FORMAT }) { "O ZIP contém um nome inválido." }
            val parts = register(entry.rawName, entry.directory, paths)
            for (length in 1..if (entry.directory) parts.size else parts.lastIndex) {
                val path = parts.take(length).joinToString("/")
                val previous = directorySpellings.putIfAbsent(path.lowercase(Locale.ROOT), path)
                require(previous == null || previous == path) { "O ZIP contém pastas com nomes conflitantes." }
            }
            require(entry.size in 0..MAX_ENTRY_BYTES && entry.compressedSize in 0..MAX_AUTOMATIC_SOURCE_BYTES &&
                entry.crc in 0L..0xffff_ffffL && (!entry.directory || entry.size == 0L) &&
                (entry.method != ZipEntry.STORED || entry.compressedSize == entry.size) &&
                declaredBytes <= MAX_TOTAL_BYTES - entry.size) { "O ZIP ultrapassa o limite de extração." }
            require(entry.size <= (1L shl 20) || entry.compressedSize >= (entry.size + 199) / 200) {
                "O ZIP tem uma taxa de expansão muito alta."
            }
            declaredBytes += entry.size
            declaredCompressedBytes += entry.compressedSize
        }
        require(declaredBytes <= (1L shl 20) || declaredCompressedBytes >= (declaredBytes + 199) / 200) {
            "O ZIP tem uma taxa de expansão muito alta."
        }
        require(catalog.any { !it.directory }) { "O ZIP não contém arquivos." }
        return entries
    }

    /** Resolves unique, unencrypted file entries and validates every selected output path. */
    fun select(catalog: List<ArchivePreviewRow>, names: Set<String>): List<ArchivePreviewRow> {
        require(catalog.size in 1..MAX_ENTRIES && catalog.none { it.encrypted }) {
            "ZIP vazio, criptografado ou grande demais."
        }
        require(names.isNotEmpty() && names.size <= MAX_ENTRIES) { "Selecione ao menos um arquivo." }
        require(catalog.map { it.rawName }.toSet().size == catalog.size) {
            "O ZIP contém nomes duplicados."
        }
        val selected = catalog.filter { it.rawName in names }
        require(selected.size == names.size && selected.none { it.directory }) {
            "A seleção contém um item indisponível."
        }
        val paths = mutableMapOf<String, Boolean>()
        selected.forEach { register(it.rawName, false, paths) }
        return selected
    }
}

internal fun libraryFileName(context: Context, uri: Uri): String =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()?.takeIf(String::isNotBlank)
        ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf(String::isNotBlank) ?: "Arquivo"

internal class AutomaticZipRejected : IOException("O ZIP não é seguro ou compatível para extração automática.")
internal class AutomaticZipCleanupIncomplete : IOException("Não foi possível remover todos os itens da extração interrompida.")

internal object SafeZipOperations {
    suspend fun list(context: Context, archive: Uri) = withContext(Dispatchers.IO) {
        require(archive.scheme == "content")
        val active = coroutineContext
        val descriptor = context.contentResolver.openFileDescriptor(archive, "r") ?: error("ZIP indisponível.")
        android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream ->
            ArchiveIndex.read(stream.channel) { active.ensureActive() }
        }
    }

    suspend fun extract(context: Context, archive: Uri, destinationTree: Uri): Int =
        extractInternal(context, archive, destinationTree, null)

    suspend fun extractSelected(
        context: Context,
        archive: Uri,
        destinationTree: Uri,
        entryNames: Set<String>,
    ): Int = extractInternal(context, archive, destinationTree, entryNames)

    private suspend fun extractInternal(
        context: Context,
        archive: Uri,
        destinationTree: Uri,
        selectedNames: Set<String>?,
    ): Int = withContext(Dispatchers.IO) {
        require(archive.scheme == "content") { "Escolha um ZIP disponível." }
        val catalog = list(context, archive)
        require(catalog.isNotEmpty() && catalog.size <= SafeZipPathPolicy.MAX_ENTRIES && catalog.none { it.encrypted }) {
            "ZIP vazio, criptografado ou grande demais."
        }
        val selected = selectedNames?.let { SafeZipPathPolicy.select(catalog, it) }
        val extractNames = selected?.map { it.rawName }?.toSet()
        val expected = catalog.map { it.rawName }.sorted()
        val root = destination(context, destinationTree)
        val folderName = "ReiVex ZIP ${UUID.randomUUID().toString().take(12)}"
        val input = context.contentResolver.openInputStream(archive) ?: error("ZIP indisponível.")
        val active = coroutineContext
        input.use {
            extractInto(context, it, root, folderName, expected, extractNames) { active.ensureActive() }
        }
    }

    /**
     * Use one seekable descriptor for size, index and payload; never re-open a mutable
     * provider path between preflight and writing. The caller supplies app-owned status.
     */
    suspend fun extractAutomatically(
        context: Context,
        archive: Uri,
        destinationTree: Uri,
        expectedBytes: Long,
        folderName: String,
        checkApproved: () -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        require(archive.scheme == "content")
        val active = coroutineContext
        val checkActive = { active.ensureActive(); checkApproved() }
        checkActive()
        val descriptor = context.contentResolver.openFileDescriptor(archive, "r") ?: error("ZIP indisponível.")
        android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream ->
            val channel = stream.channel
            require(expectedBytes > 0 && channel.size() == expectedBytes) { "O tamanho do ZIP mudou." }
            val catalog = try {
                SafeZipPathPolicy.validateAutomatic(ArchiveIndex.read(channel, checkActive))
            } catch (invalid: IllegalArgumentException) {
                throw AutomaticZipRejected()
            }
            channel.position(0)
            checkActive()
            val root = destination(context, destinationTree)
            checkActive()
            require(root.findFile(folderName) == null) { "A pasta de extração já existe." }
            extractInto(context, stream, root, folderName, catalog.keys.sorted(), null, catalog, archive, checkActive)
        }
    }

    private fun extractInto(
        context: Context,
        input: InputStream,
        root: DocumentFile,
        folderName: String,
        expected: List<String>,
        extractNames: Set<String>?,
        automatic: Map<String, ArchivePreviewRow>? = null,
        archive: Uri? = null,
        checkActive: () -> Unit,
    ): Int {
        val created = if (automatic != null) AutomaticZipCreatedDocuments(context, root, requireNotNull(archive)) else null
        val staging = root.createDirectory(folderName) ?: error("Não foi possível criar uma pasta para este ZIP.")
        val directories = mutableMapOf<String, DocumentFile>()
        var processed = 0
        var total = 0L
        val paths = mutableMapOf<String, Boolean>()
        val names = ArrayList<String>()
        val encountered = hashSetOf<String>()
        var extractedFiles = 0
        try {
            created?.record(staging, folderName, true)
            fun ensureDirectory(parent: DocumentFile, name: String, path: String): DocumentFile {
                if (created == null) {
                    return (parent.findFile(name) ?: parent.createDirectory(name))?.takeIf { it.isDirectory }
                        ?: error("Não foi possível criar uma subpasta.")
                }
                return directories.getOrPut(path) {
                    val directory = parent.createDirectory(name) ?: error("Não foi possível criar uma subpasta.")
                    created.record(directory, name, true)
                    directory
                }
            }
            ZipInputStream(input.buffered()).use { zip ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkActive()
                    val entry = zip.nextEntry ?: break
                    require(++processed <= expected.size) { "O conteúdo do ZIP não corresponde ao índice." }
                    names += entry.name
                    val indexed = automatic?.get(entry.name)
                    if (automatic != null) {
                        require(indexed != null && encountered.add(entry.name) &&
                            indexed.directory == entry.isDirectory && indexed.method == entry.method &&
                            (entry.size < 0 || entry.size == indexed.size) &&
                            (entry.crc < 0 || entry.crc == indexed.crc)) {
                            "O conteúdo do ZIP não corresponde ao índice."
                        }
                    }
                    val shouldExtract = extractNames == null || entry.name in extractNames
                    val parts = if (shouldExtract) SafeZipPathPolicy.register(entry.name, entry.isDirectory, paths) else emptyList()
                    var parent = staging
                    if (shouldExtract) {
                        for (index in 0 until parts.lastIndex) {
                            parent = ensureDirectory(parent, parts[index],
                                parts.take(index + 1).joinToString("/").lowercase(Locale.ROOT))
                        }
                    }

                    val outputFile = if (shouldExtract && !entry.isDirectory) {
                        val leaf = parts.last()
                        if (created == null) {
                            require(parent.findFile(leaf) == null) { "Já existe um arquivo com esse nome." }
                        }
                        val mime = if (automatic != null) {
                            val extension = leaf.substringAfterLast('.', "").lowercase(Locale.ROOT)
                            android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
                        } else null
                        val file = parent.createFile(mime ?: "application/octet-stream", leaf)
                            ?: error("Não foi possível criar o arquivo.")
                        created?.record(file, leaf, false)
                        file
                    } else null

                    var bytes = 0L
                    val crc = indexed?.let { CRC32() }
                    if (shouldExtract && entry.isDirectory) {
                        require(zip.read() == -1) { "O ZIP contém uma pasta inválida." }
                        ensureDirectory(parent, parts.last(), parts.joinToString("/").lowercase(Locale.ROOT))
                    } else {
                        val output = outputFile?.let {
                            context.contentResolver.openOutputStream(it.uri, "w")?.buffered()
                                ?: error("Não foi possível gravar o arquivo.")
                        }
                        try {
                            while (true) {
                                checkActive()
                                val read = zip.read(buffer)
                                if (read < 0) break
                                require(bytes <= (indexed?.size ?: SafeZipPathPolicy.MAX_ENTRY_BYTES) - read &&
                                    total <= SafeZipPathPolicy.MAX_TOTAL_BYTES - read) {
                                    "O ZIP ultrapassa o limite de extração."
                                }
                                bytes += read
                                total += read
                                crc?.update(buffer, 0, read)
                                output?.write(buffer, 0, read)
                            }
                        } finally {
                            output?.close()
                        }
                        if (outputFile != null) extractedFiles++
                    }
                    if (indexed != null) require(bytes == indexed.size && crc?.value == indexed.crc &&
                        entry.compressedSize == indexed.compressedSize) { "O conteúdo do ZIP não corresponde ao índice." }
                    zip.closeEntry()
                }
            }
            checkActive()
            require(names.sorted() == expected) { "O conteúdo do ZIP não corresponde ao índice." }
            if (extractNames != null) {
                require(extractedFiles == extractNames.size) { "O conteúdo do ZIP não corresponde à seleção." }
            }
            return if (extractNames == null && automatic == null) processed else extractedFiles
        } catch (error: Exception) {
            if (created != null) {
                if (!created.cleanUp()) error.addSuppressed(AutomaticZipCleanupIncomplete())
            } else if (!deleteTree(staging)) {
                error.addSuppressed(IOException("Não foi possível remover a pasta temporária da extração."))
            }
            throw error
        }
    }

    // For background work remove only this run's files and its still-empty directories.
    // A provider failure or an unexpected child never authorizes recursive removal.
    private class AutomaticZipCreatedDocuments(
        private val context: Context,
        root: DocumentFile,
        private val archive: Uri,
    ) {
        private val authority = root.uri.authority
        private val rootId = DocumentsContract.getDocumentId(root.uri)
        private val archiveId = if (archive.authority == authority) {
            runCatching { DocumentsContract.getDocumentId(archive) }.getOrNull()
        } else null
        private val entries = linkedMapOf<String, Pair<DocumentFile, Boolean>>()
        private var untracked = false

        fun record(document: DocumentFile, name: String, directory: Boolean) {
            untracked = true
            val id = DocumentsContract.getDocumentId(document.uri)
            require(document.uri.authority == authority && document.uri != archive &&
                id != rootId && id != archiveId && id !in entries) {
                "A pasta devolveu uma referência de arquivo inválida."
            }
            require(if (directory) isEmptyDirectory(document) else document.length() == 0L) {
                "A pasta devolveu um item de destino que já contém dados."
            }
            entries[id] = document to directory
            untracked = false
            require(document.name == name && (if (directory) document.isDirectory else document.isFile)) {
                "A pasta não manteve o nome ou tipo solicitado."
            }
        }

        private fun isEmptyDirectory(document: DocumentFile): Boolean {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(
                document.uri, DocumentsContract.getDocumentId(document.uri),
            )
            return context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                null, null, null)?.use { !it.moveToFirst() } == true
        }

        fun cleanUp(): Boolean {
            var ok = !untracked
            for ((document, directory) in entries.values.toList().asReversed()) {
                val removed = runCatching {
                    if (directory && !isEmptyDirectory(document)) false else document.delete()
                }.getOrDefault(false)
                if (!removed) ok = false
            }
            return ok
        }
    }

    suspend fun compress(context: Context, files: List<Uri>, destinationTree: Uri): String = withContext(Dispatchers.IO) {
        val selected = files.distinct()
        require(selected.size in 1..SafeZipPathPolicy.MAX_ENTRIES && selected.all { it.scheme == "content" }) {
            "Selecione arquivos locais para compactar."
        }
        val root = destination(context, destinationTree)
        val archiveName = "ReiVex-${UUID.randomUUID().toString().take(12)}.zip"
        val output = root.createFile("application/zip", archiveName) ?: error("Não foi possível criar o ZIP.")
        try {
            val seen = mutableMapOf<String, Boolean>()
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            context.contentResolver.openOutputStream(output.uri, "w")?.buffered()?.use { raw ->
                ZipOutputStream(raw).use { zip ->
                    selected.forEach { uri ->
                        coroutineContext.ensureActive()
                        val name = SafeZipPathPolicy.register(libraryFileName(context, uri), false, seen).single()
                        zip.putNextEntry(ZipEntry(name))
                        val stream = context.contentResolver.openInputStream(uri) ?: error("Um arquivo não está disponível.")
                        stream.use { input ->
                            while (true) {
                                coroutineContext.ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                require(total <= SafeZipPathPolicy.MAX_TOTAL_BYTES - read) { "O arquivo ultrapassa o limite de compactação." }
                                total += read
                                zip.write(buffer, 0, read)
                            }
                        }
                        zip.closeEntry()
                    }
                }
            } ?: error("Não foi possível gravar o ZIP.")
            output.name ?: archiveName
        } catch (error: Exception) {
            runCatching { output.delete() }
            throw error
        }
    }

    private fun deleteTree(node: DocumentFile): Boolean {
        var deleted = true
        if (node.isDirectory) {
            val children = runCatching { node.listFiles() }.getOrNull() ?: return false
            for (child in children) {
                if (!deleteTree(child)) deleted = false
            }
        }
        return runCatching { node.delete() }.getOrDefault(false) && deleted
    }

    private fun destination(context: Context, tree: Uri): DocumentFile {
        require(tree.scheme == "content" && DocumentsContract.isTreeUri(tree)) { "Escolha uma pasta de destino." }
        return DocumentFile.fromTreeUri(context, tree)?.takeIf { it.isDirectory && it.canWrite() }
            ?: error("A pasta não está disponível para gravação.")
    }
}
