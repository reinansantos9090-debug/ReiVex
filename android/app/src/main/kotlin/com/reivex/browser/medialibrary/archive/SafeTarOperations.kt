package com.reivex.browser.medialibrary.archive

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.text.Normalizer
import java.util.Locale
import java.util.UUID

internal data class TarPlannedEntry(val path: List<String>, val directory: Boolean, val size: Long) {
    val name: String get() = path.joinToString("/")
}

/** Strict first-pass reader: only classic ustar headers; extension records are rejected before Commons parses. */
internal object SafeTarPolicy {
    const val MAX_ENTRIES = 1_500
    const val MAX_ENTRY_BYTES = 256L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024
    const val MAX_ARCHIVE_BYTES = MAX_TOTAL_BYTES + MAX_ENTRIES * 2048L + 1024L * 1024L
    const val MAX_PATH_COMPONENTS = 16

    private data class SeenPath(val isDirectory: Boolean, val sourceSpelling: List<String>, var explicitDirectory: Boolean)

    fun plan(input: InputStream, check: () -> Unit = {}): List<TarPlannedEntry> {
        val source = CountingInput(input, MAX_ARCHIVE_BYTES, check)
        val entries = ArrayList<TarPlannedEntry>()
        val seen = linkedMapOf<String, SeenPath>()
        var total = 0L
        var zeroBlocks = 0
        val header = ByteArray(512)
        while (true) {
            check()
            val got = readBlock(source, header)
            if (got == 0) throw EOFException("O TAR terminou sem os blocos finais.")
            if (header.all { it == 0.toByte() }) {
                zeroBlocks++
                if (zeroBlocks == 2) break
                continue
            }
            require(zeroBlocks == 0) { "O TAR contém dados depois do início do encerramento." }
            require(entries.size < MAX_ENTRIES) { "O TAR contém itens demais." }
            verifyHeader(header)
            val magic = header.copyOfRange(257, 263).toString(Charsets.US_ASCII)
            require(magic == "ustar\u0000" && header.copyOfRange(263, 265).contentEquals(byteArrayOf(0x30, 0x30))) {
                "Somente cabeçalhos TAR ustar padrão são aceitos; extensões GNU/PAX não são compatíveis."
            }
            val flag = header[156].toInt().toChar()
            val directory = flag == '5'
            require(flag == '\u0000' || flag == '0' || directory) { "O TAR contém um tipo de item não compatível." }
            val size = parseOctal(header, 124, 12)
            require(directory || size <= MAX_ENTRY_BYTES) { "Um arquivo excede o limite permitido." }
            require(directory || total <= MAX_TOTAL_BYTES - size) { "O TAR excede o limite total." }
            if (directory) require(size == 0L) { "Uma pasta TAR não pode conter dados." }
            val rawName = decodeField(header, 0, 100)
            val prefix = decodeField(header, 345, 155)
            val rawPath = if (prefix.isEmpty()) rawName else "$prefix/$rawName"
            val parts = register(rawPath, directory, seen)
            entries += TarPlannedEntry(parts, directory, size)
            total += size
            skipExactly(source, padded(size), check)
        }
        require(entries.isNotEmpty()) { "O TAR está vazio." }
        // Only zero padding may follow the required two terminator blocks.
        val rest = ByteArray(8192)
        while (true) {
            check()
            val count = source.read(rest)
            if (count < 0) break
            require(rest.copyOf(count).all { it == 0.toByte() }) { "O TAR contém dados após o fim do arquivo." }
        }
        return entries
    }

    private fun verifyHeader(h: ByteArray) {
        val expected = parseOctal(h, 148, 8)
        var sum = 0L
        h.indices.forEach { sum += if (it in 148..155) 32 else h[it].toInt() and 0xff }
        require(sum == expected) { "O cabeçalho TAR tem checksum inválido." }
    }

    private fun parseOctal(b: ByteArray, offset: Int, length: Int): Long {
        require((b[offset].toInt() and 0x80) == 0) { "Campos TAR binários não são aceitos." }
        var value = 0L
        var started = false
        for (i in offset until offset + length) {
            val c = b[i].toInt() and 0xff
            if (c == 0 || c == 32) {
                if (started) break
                continue
            }
            require(c in 48..55 && value <= (Long.MAX_VALUE - 7) / 8) { "Campo octal TAR inválido." }
            value = value * 8 + (c - 48)
            started = true
        }
        return value
    }

    private fun decodeField(b: ByteArray, start: Int, length: Int): String {
        var end = start
        while (end < start + length && b[end] != 0.toByte()) end++
        val bytes = b.copyOfRange(start, end)
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        return decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString().trimEnd(' ')
    }

    private fun register(raw: String, directory: Boolean, seen: MutableMap<String, SeenPath>): List<String> {
        val name = if (directory) raw.removeSuffix("/") else raw
        val sourceParts = name.split('/')
        val parts = sourceParts.map { Normalizer.normalize(it, Normalizer.Form.NFC) }
        require(parts.size in 1..MAX_PATH_COMPONENTS && parts.all { part ->
            part.isNotBlank() && part != "." && part != ".." &&
                part.toByteArray(Charsets.UTF_8).size <= 200 &&
                part.none { it.isISOControl() || it in "\\:<>\"|?*" }
        }) { "O TAR contém um caminho inválido." }
        parts.indices.forEach { i ->
            val key = parts.take(i + 1).joinToString("/") { it.uppercase(Locale.ROOT).lowercase(Locale.ROOT) }
            val wantsDirectory = i < parts.lastIndex || directory
            val old = seen[key]
            if (old == null) {
                seen[key] = SeenPath(wantsDirectory, sourceParts.take(i + 1), directory && i == parts.lastIndex)
            } else {
                require(old.isDirectory && wantsDirectory && old.sourceSpelling == sourceParts.take(i + 1)) {
                    "O TAR contém nomes duplicados ou conflitantes."
                }
                if (i == parts.lastIndex) {
                    require(directory && !old.explicitDirectory) { "O TAR contém nomes duplicados ou conflitantes." }
                    old.explicitDirectory = true
                }
            }
        }
        return parts
    }

    private fun padded(n: Long): Long = n + ((512 - (n % 512)) % 512)
    private fun readBlock(input: InputStream, block: ByteArray): Int {
        var pos = 0
        while (pos < block.size) {
            val n = input.read(block, pos, block.size - pos)
            if (n < 0) return if (pos == 0) 0 else throw EOFException("Cabeçalho TAR truncado.")
            if (n > 0) pos += n
        }
        return pos
    }
    private fun skipExactly(input: InputStream, n: Long, check: () -> Unit) {
        var left = n
        val buffer = ByteArray(8192)
        while (left > 0) {
            check()
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
            if (read < 0) throw EOFException("O conteúdo TAR terminou antes do esperado.")
            left -= read
        }
    }

    private class CountingInput(input: InputStream, private val limit: Long, private val check: () -> Unit) : FilterInputStream(input) {
        private var count = 0L
        override fun read(): Int {
            check()
            if (count == limit) {
                if (`in`.read() < 0) return -1
                throw IOException("O TAR excede o limite de leitura.")
            }
            val value = `in`.read()
            if (value >= 0) count++
            return value
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            check()
            if (count == limit) {
                if (`in`.read() < 0) return -1
                throw IOException("O TAR excede o limite de leitura.")
            }
            val n = `in`.read(b, off, minOf(len.toLong(), limit - count).toInt())
            if (n > 0) count += n
            return n
        }
    }
}

internal class TarExtractionFailure(cause: Throwable, val cleanupFailed: Boolean) :
    IOException(if (cleanupFailed) "A extração não terminou. Confira a pasta criada: pastas novas ou arquivos parciais podem permanecer." else "A extração falhou; a saída incompleta foi removida.", cause)

internal class TarExtractionLimit(message: String) : IOException(message)

/** Copies exactly the bytes consumed by the strict preflight to private staging, with a hard byte cap. */
internal class TarSpoolingInputStream(
    input: InputStream,
    private val staged: java.io.OutputStream,
    private val limit: Long,
    private val check: () -> Unit,
) : FilterInputStream(input) {
    var copiedBytes: Long = 0
        private set

    override fun read(): Int {
        check()
        if (copiedBytes == limit) {
            if (`in`.read() < 0) return -1
            throw TarExtractionLimit("O arquivo TAR excede o limite de leitura.")
        }
        val value = `in`.read()
        check()
        if (value >= 0) {
            staged.write(value)
            copiedBytes++
        }
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        check()
        if (copiedBytes == limit) {
            if (`in`.read() < 0) return -1
            throw TarExtractionLimit("O arquivo TAR excede o limite de leitura.")
        }
        val count = `in`.read(buffer, offset, minOf(length.toLong(), limit - copiedBytes).toInt())
        check()
        if (count > 0) {
            staged.write(buffer, offset, count)
            copiedBytes += count
        }
        return count
    }
}

internal object TarCleanupPolicy {
    fun mayDeleteFile(createdIdentity: String, currentIdentity: String?, regularFile: Boolean): Boolean =
        regularFile && currentIdentity == createdIdentity
}

internal object TarOutputIdentityPolicy {
    fun isNewUnique(candidate: String?, source: String?, known: Set<String>): Boolean =
        candidate != null && candidate != source && candidate !in known

    fun matchesCreatedDirectory(expected: String?, actual: String?, isDirectory: Boolean): Boolean =
        isDirectory && expected != null && actual == expected
}

private fun documentIdentity(context: Context, uri: Uri): String? = runCatching {
    when {
        DocumentsContract.isDocumentUri(context, uri) -> "${uri.authority}\u0000${DocumentsContract.getDocumentId(uri)}"
        DocumentsContract.isTreeUri(uri) -> "${uri.authority}\u0000${DocumentsContract.getTreeDocumentId(uri)}"
        else -> null
    }
}.getOrNull()

/** SAF-only extraction. A strict preflight rejects extensions/types before Commons Compress sees the stream. */
internal object SafeTarOperations {
    private const val MAX_DURATION_NANOS = 120_000_000_000L

    suspend fun extract(context: Context, archive: Uri, destinationTree: Uri): Int = withContext(Dispatchers.IO) {
        require(archive.scheme == "content") { "Escolha um arquivo TAR local." }
        val archiveName = libraryFileName(context, archive)
        val gzipWrapped = CompoundTarGzipPreflight.matches(archiveName)
        require(gzipWrapped || archiveName.endsWith(".tar", true)) { "Escolha um arquivo .tar, .tar.gz ou .tgz." }
        require(destinationTree.scheme == "content" && DocumentsContract.isTreeUri(destinationTree)) { "Escolha uma pasta de destino." }
        val ctx = coroutineContext
        val started = System.nanoTime()
        fun check() {
            ctx.ensureActive()
            if (System.nanoTime() - started > MAX_DURATION_NANOS) throw IOException("A extração TAR excedeu 2 minutos.")
        }
        val reserveBytes = 32L * 1024 * 1024
        val stageLimit = (context.cacheDir.usableSpace - reserveBytes).coerceAtMost(SafeTarPolicy.MAX_ARCHIVE_BYTES)
        if (stageLimit <= 0L) throw TarExtractionLimit("Não há espaço temporário suficiente para verificar o TAR.")
        val staged = File.createTempFile("reivex-tar-", ".stage", context.cacheDir)
        try {
            val source = context.contentResolver.openInputStream(archive) ?: error("O TAR não está disponível.")
            val plan = source.use { raw ->
                if (gzipWrapped) {
                    CompoundTarGzipPreflight.prepare(raw, staged, stageLimit, started, ::check)
                } else FileOutputStream(staged).use { spoolFile ->
                    val tee = TarSpoolingInputStream(raw.buffered(), spoolFile, stageLimit, ::check)
                    val result = SafeTarPolicy.plan(tee, ::check)
                    check()
                    spoolFile.fd.sync()
                    require(tee.copiedBytes == staged.length()) { "O TAR temporário não corresponde à leitura verificada." }
                    result
                }
            }
            check()
            val root = DocumentFile.fromTreeUri(context, destinationTree)
            ?.takeIf { it.isDirectory && it.canWrite() } ?: error("A pasta escolhida não está disponível para gravação.")
            val folderName = "ReiVex TAR ${UUID.randomUUID().toString().take(12)}"
            require(root.findFile(folderName) == null) { "A pasta de saída já existe. Tente novamente." }
            val outputRoot = root.createDirectory(folderName) ?: error("Não foi possível criar a pasta de saída.")
            val madeFiles = mutableListOf<Pair<DocumentFile, String>>()
            val createdDirectories = mutableMapOf<String, String>()
            val knownOutputUris = mutableSetOf(root.uri, outputRoot.uri)
            val rootIdentity = documentIdentity(context, root.uri) ?: documentIdentity(context, destinationTree)
            val sourceIdentity = documentIdentity(context, archive)
            val outputRootIdentity = documentIdentity(context, outputRoot.uri)
            val knownOutputIdentities = mutableSetOf<String>()
            rootIdentity?.let(knownOutputIdentities::add)
            var outputRootVerified = false
            var unverifiedCreatedEntry = false
            val extractedCount = try {
                require(outputRoot.uri != root.uri && outputRoot.name == folderName &&
                    outputRoot.uri != archive &&
                    outputRoot.uri.scheme == "content" && outputRoot.uri.authority == root.uri.authority &&
                    DocumentsContract.isDocumentUri(context, outputRoot.uri) &&
                    TarOutputIdentityPolicy.isNewUnique(outputRootIdentity, sourceIdentity, knownOutputIdentities) &&
                    outputRootIdentity != rootIdentity &&
                    root.findFile(folderName)?.uri == outputRoot.uri && outputRoot.listFiles().isEmpty()) {
                "Não foi possível confirmar a nova pasta de saída."
            }
            outputRootVerified = true
            knownOutputIdentities += outputRootIdentity!!
            createdDirectories[""] = outputRootIdentity
            TarArchiveInputStream(staged.inputStream().buffered(), "UTF-8").use { tar ->
                val buffer = ByteArray(64 * 1024)
                plan.forEach { expected ->
                    check()
                    val entry = tar.getNextEntry() ?: throw EOFException("O TAR mudou após a verificação.")
                    val parsedName = if (expected.directory) entry.name.removeSuffix("/") else entry.name
                    require(Normalizer.normalize(parsedName, Normalizer.Form.NFC) == expected.name && entry.size == expected.size &&
                        entry.isCheckSumOK && entry.isDirectory == expected.directory && (entry.isDirectory || entry.isFile) && !entry.isSparse) {
                        "O conteúdo TAR mudou ou não corresponde ao formato compatível."
                    }
                    var parent = outputRoot
                    for ((index, part) in expected.path.dropLast(1).withIndex()) {
                        val pathKey = expected.path.take(index + 1).joinToString("/")
                        val current = parent.findFile(part)
                        parent = if (current == null) {
                            val created = parent.createDirectory(part) ?: error("Não foi possível criar uma subpasta.")
                            val identity = documentIdentity(context, created.uri)
                            val confirmed = created.isDirectory && created.name == part && created.uri.scheme == "content" &&
                                created.uri != archive && created.uri.authority == parent.uri.authority && DocumentsContract.isDocumentUri(context, created.uri) &&
                                created.uri !in knownOutputUris && TarOutputIdentityPolicy.isNewUnique(identity, sourceIdentity, knownOutputIdentities) &&
                                parent.findFile(part)?.uri == created.uri
                            if (!confirmed) {
                                unverifiedCreatedEntry = true
                                error("O provedor não confirmou a subpasta criada.")
                            }
                            createdDirectories[pathKey] = identity!!
                            knownOutputUris += created.uri
                            knownOutputIdentities += identity
                            created
                        } else current.also {
                            require(it.name == part && TarOutputIdentityPolicy.matchesCreatedDirectory(
                                createdDirectories[pathKey], documentIdentity(context, it.uri), it.isDirectory,
                            )) {
                                "A pasta de saída contém um item que não foi criado por esta extração."
                            }
                        }
                        require(parent.name == part && parent.uri != outputRoot.uri) { "O provedor não confirmou a subpasta criada." }
                    }
                    val leaf = expected.path.last()
                    val leafKey = expected.path.joinToString("/")
                    if (expected.directory) {
                        val existing = parent.findFile(leaf)
                        if (existing == null) {
                            val dir = parent.createDirectory(leaf) ?: error("Não foi possível criar uma pasta.")
                            val identity = documentIdentity(context, dir.uri)
                            if (!(dir.isDirectory && dir.name == leaf && dir.uri.scheme == "content" &&
                                    dir.uri != archive && dir.uri.authority == parent.uri.authority && DocumentsContract.isDocumentUri(context, dir.uri) &&
                                    dir.uri !in knownOutputUris && TarOutputIdentityPolicy.isNewUnique(identity, sourceIdentity, knownOutputIdentities) &&
                                    parent.findFile(leaf)?.uri == dir.uri)) {
                                unverifiedCreatedEntry = true
                                error("O provedor não confirmou a pasta criada.")
                            }
                            createdDirectories[leafKey] = identity!!
                            knownOutputUris += dir.uri
                            knownOutputIdentities += identity
                        } else require(existing.name == leaf && TarOutputIdentityPolicy.matchesCreatedDirectory(
                            createdDirectories[leafKey], documentIdentity(context, existing.uri), existing.isDirectory,
                        )) {
                            "A pasta de saída contém um item que não foi criado por esta extração."
                        }
                        require(tar.read() == -1) { "Uma pasta TAR contém dados inesperados." }
                    } else {
                        require(parent.findFile(leaf) == null) { "A saída contém um nome conflitante." }
                        val doc = parent.createFile("application/octet-stream", leaf) ?: error("Não foi possível criar um arquivo.")
                        val identity = documentIdentity(context, doc.uri)
                        if (!(doc.uri != archive && doc.uri.scheme == "content" && doc.uri.authority == parent.uri.authority &&
                                DocumentsContract.isDocumentUri(context, doc.uri) && doc.uri !in knownOutputUris &&
                                TarOutputIdentityPolicy.isNewUnique(identity, sourceIdentity, knownOutputIdentities) &&
                                doc.isFile && doc.name == leaf &&
                                doc.length() == 0L && parent.findFile(leaf)?.uri == doc.uri)) {
                            unverifiedCreatedEntry = true
                            error("O provedor não confirmou o arquivo criado.")
                        }
                        madeFiles += doc to identity!!
                        knownOutputUris += doc.uri
                        knownOutputIdentities += identity
                        val sink = context.contentResolver.openOutputStream(doc.uri, "w") ?: error("Não foi possível gravar um arquivo.")
                        sink.use { out ->
                            var written = 0L
                            while (true) {
                                check()
                                val n = tar.read(buffer)
                                if (n < 0) break
                                require(written <= expected.size - n) { "O arquivo TAR excede o tamanho declarado." }
                                out.write(buffer, 0, n)
                                written += n
                            }
                            require(written == expected.size) { "O arquivo TAR terminou antes do esperado." }
                        }
                    }
                }
                check()
                require(tar.getNextEntry() == null) { "O conteúdo TAR mudou após a verificação." }
            }
                plan.size
            } catch (failure: Exception) {
                // SAF directory deletion may recurse. An emptiness check and delete are not atomic,
                // so retain the fresh output folders instead of risking deletion of concurrent additions.
                var cleanupFailed = unverifiedCreatedEntry || !outputRootVerified
                madeFiles.asReversed().forEach { (file, identity) ->
                    if (!runCatching {
                            TarCleanupPolicy.mayDeleteFile(identity, documentIdentity(context, file.uri), file.isFile) && file.delete()
                        }.getOrDefault(false)
                    ) cleanupFailed = true
                }
                throw TarExtractionFailure(failure, cleanupFailed || outputRootVerified)
            }
            extractedCount
        } catch (failure: Exception) {
            val stageRemoved = runCatching { !staged.exists() || staged.delete() }.getOrDefault(false)
            if (!stageRemoved) throw TarExtractionFailure(failure, cleanupFailed = true)
            throw failure
        } finally {
            runCatching { if (staged.exists()) staged.delete() }
        }
    }
}
