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
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal object SafeZipPathPolicy {
    const val MAX_ENTRIES = 1_500
    const val MAX_ENTRY_BYTES = 256L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024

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
        val staging = root.createDirectory(folderName) ?: error("Não foi possível criar uma pasta para este ZIP.")
        var processed = 0
        var total = 0L
        val paths = mutableMapOf<String, Boolean>()
        val names = ArrayList<String>()
        var extractedFiles = 0
        try {
            val input = context.contentResolver.openInputStream(archive) ?: error("ZIP indisponível.")
            ZipInputStream(input.buffered()).use { zip ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    coroutineContext.ensureActive()
                    val entry = zip.nextEntry ?: break
                    require(++processed <= catalog.size) { "O conteúdo do ZIP não corresponde ao índice." }
                    names += entry.name
                    val shouldExtract = extractNames == null || entry.name in extractNames
                    val parts = if (shouldExtract) SafeZipPathPolicy.register(entry.name, entry.isDirectory, paths) else emptyList()
                    var parent = staging
                    if (shouldExtract) {
                        for (part in parts.dropLast(1)) {
                            val existing = parent.findFile(part)
                            parent = existing ?: parent.createDirectory(part) ?: error("Não foi possível criar uma subpasta.")
                            require(parent.isDirectory) { "O ZIP contém nomes incompatíveis." }
                        }
                    }

                    val outputFile = if (shouldExtract && !entry.isDirectory) {
                        val leaf = parts.last()
                        require(parent.findFile(leaf) == null) { "Já existe um arquivo com esse nome." }
                        parent.createFile("application/octet-stream", leaf)
                            ?: error("Não foi possível criar o arquivo.")
                    } else null

                    if (shouldExtract && entry.isDirectory) {
                        require(zip.read() == -1) { "O ZIP contém uma pasta inválida." }
                        val directory = parent.findFile(parts.last()) ?: parent.createDirectory(parts.last())
                        require(directory?.isDirectory == true) { "Não foi possível criar uma subpasta." }
                    } else {
                        var bytes = 0L
                        val output = outputFile?.let {
                            context.contentResolver.openOutputStream(it.uri, "w")?.buffered()
                                ?: error("Não foi possível gravar o arquivo.")
                        }
                        try {
                            while (true) {
                                coroutineContext.ensureActive()
                                val read = zip.read(buffer)
                                if (read < 0) break
                                require(bytes <= SafeZipPathPolicy.MAX_ENTRY_BYTES - read &&
                                    total <= SafeZipPathPolicy.MAX_TOTAL_BYTES - read) {
                                    "O ZIP ultrapassa o limite de extração."
                                }
                                bytes += read
                                total += read
                                output?.write(buffer, 0, read)
                            }
                        } finally {
                            output?.close()
                        }
                        if (outputFile != null) extractedFiles++
                    }
                    zip.closeEntry()
                }
            }
            require(names.sorted() == expected) { "O conteúdo do ZIP não corresponde ao índice." }
            if (selectedNames != null) {
                require(extractedFiles == selected?.size) { "O conteúdo do ZIP não corresponde à seleção." }
            }
            if (selectedNames == null) processed else extractedFiles
        } catch (error: Exception) {
            if (!deleteTree(staging)) {
                error.addSuppressed(IOException("Não foi possível remover a pasta temporária da extração."))
            }
            throw error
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
