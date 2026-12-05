package com.reivex.browser.medialibrary.archive

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The provider is only read as a source until selected members have been verified and staged. */
internal object SafeSevenZOperations {
    private const val MIB = 1024L * 1024
    private const val MAX_ARCHIVE_BYTES = 256L * MIB
    private const val RESERVE_BYTES = 32L * MIB
    private const val DEADLINE_NS = 120_000_000_000L

    suspend fun list(context: Context, source: Uri): SevenZArchiveReview = withContext(Dispatchers.IO) {
        val check = operationCheck { coroutineContext.ensureActive() }
        withSpool(context, source, check) { spool, fingerprint ->
            SevenZArchiveReview(SafeSevenZReader.catalogue(spool, check), fingerprint)
        }
    }

    suspend fun extract(
        context: Context,
        source: Uri,
        tree: Uri,
        reviewed: SevenZArchiveReview,
        selected: Set<Int>,
    ): Int = withContext(Dispatchers.IO) {
        require(tree.scheme == "content" && DocumentsContract.isTreeUri(tree)) { "Escolha uma pasta de destino." }
        val check = operationCheck { coroutineContext.ensureActive() }
        val requiredSpace = reviewed.entries.filter { !it.directory && it.index in selected }.sumOf { it.size }
        withSpool(context, source, check) { spool, fingerprint ->
            require(reviewed.sameSource(fingerprint)) { "O 7z mudou. Saia do arquivo e abra-o novamente para revisar." }
            require(requiredSpace <= (context.cacheDir.usableSpace - RESERVE_BYTES).coerceAtLeast(0L)) {
                "Espaço temporário insuficiente para verificar os arquivos selecionados."
            }
            SafeSevenZReader.stage(spool, reviewed.entries, selected, context.cacheDir, check).use { staged ->
                publish(context, source, tree, staged.files, check)
            }
        }
    }

    private fun operationCheck(checkActive: () -> Unit): () -> Unit {
        val start = System.nanoTime()
        return {
            checkActive()
            if (System.nanoTime() - start > DEADLINE_NS) throw IOException("A extração 7z excedeu 2 minutos.")
        }
    }

    private fun <T> withSpool(context: Context, source: Uri, check: () -> Unit, action: (File, ByteArray) -> T): T {
        require(source.scheme == "content" && libraryFileName(context, source).endsWith(".7z", true)) {
            "Escolha um arquivo .7z local."
        }
        val limit = (context.cacheDir.usableSpace - RESERVE_BYTES).coerceAtMost(MAX_ARCHIVE_BYTES)
        require(limit > 0L) { "Não há espaço temporário disponível." }
        val spool = File.createTempFile("reivex-7z-input-", ".stage", context.cacheDir)
        try {
            val stream = context.contentResolver.openInputStream(source) ?: throw IOException("O 7z não está disponível.")
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(stream, digest).use { input ->
                spool.outputStream().use { copyBounded(input, it, limit, check) }
            }
            check()
            return action(spool, digest.digest())
        } finally {
            spool.delete()
        }
    }

    private fun publish(
        context: Context,
        source: Uri,
        destination: Uri,
        files: List<SafeSevenZReader.StagedFile>,
        check: () -> Unit,
    ): Int {
        val base = DocumentFile.fromTreeUri(context, destination)?.takeIf { it.isDirectory && it.canWrite() }
            ?: throw IOException("A pasta escolhida não está disponível para gravação.")
        val folderName = "ReiVex 7z ${UUID.randomUUID().toString().take(12)}"
        require(base.findFile(folderName) == null) { "A pasta de saída já existe." }
        check()
        val root = base.createDirectory(folderName) ?: throw IOException("Não foi possível criar a pasta de saída.")
        val created = mutableListOf<Pair<DocumentFile, String>>()
        val dirs = mutableMapOf("" to root)
        val used = mutableSetOf<String>()
        identity(context, base.uri)?.let(used::add)
        val sourceId = identity(context, source)
        fun confirm(parent: DocumentFile, doc: DocumentFile, name: String, directory: Boolean): String {
            val id = identity(context, doc.uri)
            require(doc.name == name && doc.uri != source && doc.uri != base.uri &&
                doc.uri.scheme == "content" && doc.uri.authority == base.uri.authority &&
                DocumentsContract.isDocumentUri(context, doc.uri) &&
                (if (directory) doc.isDirectory && doc.listFiles().isEmpty() else doc.isFile && doc.length() == 0L) &&
                parent.findFile(name)?.uri == doc.uri &&
                TarOutputIdentityPolicy.isNewUnique(id, sourceId, used)) {
                "O provedor não confirmou o item novo no destino."
            }
            used += requireNotNull(id)
            return id
        }
        return try {
            confirm(base, root, folderName, directory = true)
            for (staged in files) {
                check()
                val path = staged.entry.path
                var parent = root
                for ((index, part) in path.dropLast(1).withIndex()) {
                    check()
                    val key = path.take(index + 1).joinToString("/")
                    val known = dirs[key]
                    if (known != null) {
                        require(parent.findFile(part)?.uri == known.uri && known.isDirectory) {
                            "Uma subpasta de saída mudou."
                        }
                        parent = known
                    } else {
                        require(parent.findFile(part) == null) { "A pasta de saída contém um nome conflitante." }
                        val doc = parent.createDirectory(part) ?: throw IOException("Não foi possível criar uma subpasta.")
                        confirm(parent, doc, part, directory = true)
                        dirs[key] = doc
                        parent = doc
                    }
                }
                val leaf = path.last()
                require(parent.findFile(leaf) == null) { "A pasta de saída contém um nome conflitante." }
                val doc = parent.createFile("application/octet-stream", leaf)
                    ?: throw IOException("Não foi possível criar um arquivo.")
                val id = confirm(parent, doc, leaf, directory = false)
                created += doc to id
                val sink = context.contentResolver.openOutputStream(doc.uri, "w")
                    ?: throw IOException("Não foi possível gravar um arquivo.")
                val size = sink.use { out ->
                    staged.file.inputStream().use { input -> copyBounded(input, out, staged.entry.size, check) }
                }
                require(size == staged.entry.size) { "O arquivo verificado mudou antes de ser salvo." }
            }
            check()
            files.size
        } catch (failure: Exception) {
            // Never recursively remove directories in SAF: another app may have written into them.
            created.asReversed().forEach { (doc, id) ->
                runCatching {
                    if (TarCleanupPolicy.mayDeleteFile(id, identity(context, doc.uri), doc.isFile)) doc.delete()
                }
            }
            if (failure is CancellationException) throw failure
            throw SevenZOutputFailure("Não foi possível concluir. Confira a pasta de saída 7z criada no destino.", failure)
        }
    }

    private fun identity(context: Context, uri: Uri): String? = runCatching {
        val id = when {
            DocumentsContract.isDocumentUri(context, uri) -> DocumentsContract.getDocumentId(uri)
            DocumentsContract.isTreeUri(uri) -> DocumentsContract.getTreeDocumentId(uri)
            else -> return@runCatching null
        }
        "${uri.authority}\u0000$id"
    }.getOrNull()

    private fun copyBounded(input: InputStream, out: OutputStream, limit: Long, check: () -> Unit): Long {
        val buffer = ByteArray(64 * 1024)
        var copied = 0L
        while (true) {
            check()
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) {
                val byte = input.read()
                if (byte < 0) break
                require(copied < limit) { "O arquivo excede o limite permitido." }
                out.write(byte)
                copied++
            } else {
                require(read <= limit - copied) { "O arquivo excede o limite permitido." }
                out.write(buffer, 0, read)
                copied += read
            }
        }
        return copied
    }
}

internal class SevenZArchiveReview(
    val entries: List<SafeSevenZReader.Entry>,
    fingerprint: ByteArray,
) {
    private val sourceFingerprint = fingerprint.copyOf()
    fun sameSource(fingerprint: ByteArray): Boolean = MessageDigest.isEqual(sourceFingerprint, fingerprint)
}

internal class SevenZOutputFailure(message: String, cause: Throwable) : IOException(message, cause)
