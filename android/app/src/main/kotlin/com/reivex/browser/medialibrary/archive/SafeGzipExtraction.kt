package com.reivex.browser.medialibrary.archive

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.Normalizer
import java.util.UUID
import java.util.zip.GZIPInputStream

internal class GzipExtractionLimit(message: String) : IOException(message)
internal class GzipExtractionTimeout : IOException("A extração GZIP excedeu o tempo limite.")
internal class GzipPartialOutputFailure(cause: Throwable) :
    IOException("A gravação falhou. Pode ter sobrado uma pasta vazia ou uma saída incompleta no destino.", cause)

/** Bounded, single-document GZIP decompression. The caller must stage output until this returns. */
internal object GzipDocumentExtractor {
    const val MAX_COMPRESSED_BYTES = 256L * 1024 * 1024
    const val MAX_OUTPUT_BYTES = 1024L * 1024 * 1024
    const val MAX_DURATION_NANOS = 120_000_000_000L
    const val BUFFER_BYTES = 64 * 1024

    fun outputName(selectedName: String): String {
        require(selectedName.length <= 4096 && selectedName.endsWith(".gz", ignoreCase = true)) {
            "Escolha um arquivo GZIP com extensão .gz."
        }
        val leaf = selectedName.dropLast(3)
        require(leaf.isNotBlank() && '/' !in leaf && '\\' !in leaf) { "O nome de saída não é válido." }
        val normalized = Normalizer.normalize(leaf, Normalizer.Form.NFC)
        val safe = try {
            SafeZipPathPolicy.register(normalized, false, mutableMapOf())
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("O nome de saída não é válido.")
        }
        require(safe.size == 1) { "O nome de saída deve ser um único arquivo." }
        return safe.single()
    }

    /** Reads through EOF so GZIPInputStream validates the trailer CRC before this returns. */
    fun extract(
        input: InputStream,
        output: OutputStream,
        maxCompressedBytes: Long = MAX_COMPRESSED_BYTES,
        maxOutputBytes: Long = MAX_OUTPUT_BYTES,
        startedAtNanos: Long,
        nowNanos: () -> Long = System::nanoTime,
        checkActive: () -> Unit = {},
    ): Long {
        require(maxCompressedBytes > 0 && maxOutputBytes > 0)
        fun check() {
            checkActive()
            if (nowNanos() - startedAtNanos > MAX_DURATION_NANOS) throw GzipExtractionTimeout()
        }

        val bounded = CompressedInput(input, maxCompressedBytes, ::check)
        var total = 0L
        val gzip = GZIPInputStream(bounded, BUFFER_BYTES)
        try {
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                check()
                val count = gzip.read(buffer)
                check()
                if (count < 0) break
                if (total > maxOutputBytes - count) throw GzipExtractionLimit("O arquivo descomprimido excede o limite.")
                output.write(buffer, 0, count)
                total += count
            }
            // Count any trailing bytes too; GZIPInputStream may stop at a non-member suffix.
            val drain = ByteArray(8 * 1024)
            while (true) {
                check()
                if (bounded.read(drain) < 0) break
            }
        } finally {
            gzip.close()
        }
        check()
        return total
    }

    private class CompressedInput(
        input: InputStream,
        private val limit: Long,
        private val check: () -> Unit,
    ) : FilterInputStream(input) {
        private var consumed = 0L

        override fun read(): Int {
            check()
            if (consumed == limit) {
                val extra = `in`.read()
                check()
                if (extra < 0) return -1
                throw GzipExtractionLimit("O arquivo GZIP comprimido excede o limite.")
            }
            val value = `in`.read()
            check()
            if (value >= 0) consumed++
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            check()
            if (consumed == limit) return if (read() < 0) -1 else error("unreachable")
            val allowed = minOf(length.toLong(), limit - consumed).toInt()
            val count = `in`.read(buffer, offset, allowed)
            check()
            if (count > 0) consumed += count
            return count
        }
    }
}

/** SAF extraction: CRC-check to private cache first, then write into a new authorized folder. */
internal object SafeGzipOperations {
    suspend fun extract(context: Context, archive: Uri, destinationTree: Uri): String = withContext(Dispatchers.IO) {
        require(archive.scheme == "content") { "Escolha um arquivo GZIP local." }
        val outputName = GzipDocumentExtractor.outputName(libraryFileName(context, archive))
        val active = coroutineContext
        val started = System.nanoTime()
        fun check() {
            active.ensureActive()
            if (System.nanoTime() - started > GzipDocumentExtractor.MAX_DURATION_NANOS) throw GzipExtractionTimeout()
        }

        // Keep room for the operating system and unrelated app work, even on small devices.
        val availableForStage = (context.cacheDir.usableSpace - 32L * 1024 * 1024)
            .coerceAtMost(GzipDocumentExtractor.MAX_OUTPUT_BYTES)
        if (availableForStage <= 0L) throw GzipExtractionLimit("Espaço insuficiente para verificar o arquivo GZIP.")
        val staged = File.createTempFile("reivex-gzip-", ".stage", context.cacheDir)
        try {
            val input = context.contentResolver.openInputStream(archive) ?: error("O arquivo GZIP não está disponível.")
            input.use { source ->
                FileOutputStream(staged).use { sink ->
                    GzipDocumentExtractor.extract(
                        source, sink, maxOutputBytes = availableForStage, startedAtNanos = started, checkActive = ::check,
                    )
                    check()
                    sink.fd.sync()
                }
            }
            check() // No destination content is created until the gzip trailer CRC was accepted.

            require(destinationTree.scheme == "content" && DocumentsContract.isTreeUri(destinationTree)) {
                "Escolha uma pasta de destino."
            }
            val root = DocumentFile.fromTreeUri(context, destinationTree)
                ?.takeIf { it.isDirectory && it.canWrite() } ?: error("A pasta de destino não está disponível para gravação.")
            val folderName = "ReiVex GZIP ${UUID.randomUUID()}"
            require(root.findFile(folderName) == null) { "A pasta de saída já existe. Tente novamente." }
            val outputFolder = root.createDirectory(folderName)
                ?: error("Não foi possível criar a pasta de saída.")
            var newDocument: DocumentFile? = null
            try {
                require(outputFolder.uri != root.uri && outputFolder.name == folderName &&
                    root.findFile(folderName)?.uri == outputFolder.uri && outputFolder.listFiles().isEmpty()) {
                    "Não foi possível confirmar a nova pasta de saída."
                }
                check()
                val document = outputFolder.createFile("application/octet-stream", outputName)
                    ?: error("Não foi possível criar o arquivo de saída.")
                require(document.uri != archive && document.uri != outputFolder.uri &&
                    document.isFile && document.length() == 0L &&
                    outputFolder.listFiles().singleOrNull()?.uri == document.uri) {
                    "Não foi possível confirmar o novo arquivo de saída."
                }
                newDocument = document
                val target = context.contentResolver.openOutputStream(document.uri, "w")
                    ?: error("Não foi possível gravar o arquivo de saída.")
                var copied = 0L
                target.use { sink -> staged.inputStream().buffered().use { source ->
                    val buffer = ByteArray(GzipDocumentExtractor.BUFFER_BYTES)
                    while (true) {
                        check()
                        val count = source.read(buffer)
                        if (count < 0) break
                        copied += count
                        sink.write(buffer, 0, count)
                    }
                    check(copied == staged.length()) { "A cópia temporária mudou durante a gravação." }
                    sink.flush()
                } }
                document.name ?: outputName
            } catch (failure: Exception) {
                // Never delete a directory recursively: the user or provider could have added files.
                newDocument?.let { runCatching { it.delete() } }
                if (failure is CancellationException) throw failure
                throw GzipPartialOutputFailure(failure)
            }
        } finally {
            if (staged.exists()) staged.delete()
        }
    }

}
