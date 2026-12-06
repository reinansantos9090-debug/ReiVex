package com.reivex.browser.medialibrary.archive

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

/** Decodes GZIP exactly once; no destination I/O is allowed until the staged TAR passes preflight. */
internal object CompoundTarGzipPreflight {
    fun matches(name: String): Boolean =
        name.endsWith(".tar.gz", ignoreCase = true) || name.endsWith(".tgz", ignoreCase = true)

    /**
     * [staged] must be a fresh, empty file in caller-owned private storage. The caller closes
     * [input] and removes the stage on every exit, including cancellation and validation failure.
     */
    fun prepare(
        input: InputStream,
        staged: File,
        maxOutputBytes: Long,
        startedAtNanos: Long,
        checkActive: () -> Unit,
        nowNanos: () -> Long = System::nanoTime,
        maxCompressedBytes: Long = GzipDocumentExtractor.MAX_COMPRESSED_BYTES,
    ): List<TarPlannedEntry> {
        require(maxOutputBytes > 0L && maxCompressedBytes > 0L)
        require(staged.isFile && staged.length() == 0L &&
            staged.canonicalFile == File(staged.absoluteFile.parentFile.canonicalFile, staged.name)) {
            "O arquivo temporário TAR não está disponível."
        }
        val outputLimit = minOf(maxOutputBytes, GzipDocumentExtractor.MAX_OUTPUT_BYTES, SafeTarPolicy.MAX_ARCHIVE_BYTES)
        fun check() {
            checkActive()
            if (nowNanos() - startedAtNanos > GzipDocumentExtractor.MAX_DURATION_NANOS) throw GzipExtractionTimeout()
        }

        check()
        val expanded = FileOutputStream(staged).use { sink ->
            val bytes = GzipDocumentExtractor.extract(
                input, sink,
                maxCompressedBytes = minOf(maxCompressedBytes, GzipDocumentExtractor.MAX_COMPRESSED_BYTES),
                maxOutputBytes = outputLimit,
                startedAtNanos = startedAtNanos,
                nowNanos = nowNanos,
                checkActive = checkActive,
            )
            check()
            sink.fd.sync()
            bytes
        }
        check()
        require(expanded == staged.length()) { "O TAR temporário não corresponde à leitura verificada." }
        return staged.inputStream().buffered().use { source -> SafeTarPolicy.plan(source, ::check) }.also { check() }
    }
}
