package com.reivex.browser.downloads

import android.content.ContentResolver
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runInterruptible
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32

/** Local-only SFV comparison. CRC32 detects accidental changes; it does not authenticate a file or prove origin. */
internal object DownloadIntegritySfv {
    const val MAX_MANIFEST_BYTES = 256 * 1024
    const val MAX_ENTRIES = 2_000
    const val MAX_PATH_LENGTH = 512
    const val MAX_FILE_BYTES = 8L * 1024 * 1024 * 1024
    private const val BUFFER_BYTES = 64 * 1024

    data class Entry(val path: String, val crc32: Long)
    data class ParseResult(val entries: List<Entry>, val error: Error? = null) { val valid get() = error == null }
    enum class Error { EMPTY, MANIFEST_TOO_LARGE, INVALID_UTF8, TOO_MANY_ENTRIES, INVALID_LINE,
        UNSAFE_PATH, DUPLICATE_PATH, MISSING, NOT_FILE, FILE_TOO_LARGE, READ_FAILED }
    enum class Status { MATCH, MISMATCH, MISSING, NOT_FILE, FILE_TOO_LARGE, READ_FAILED }
    data class ItemResult(val entry: Entry, val status: Status, val actualCrc32: Long? = null)
    data class Progress(val completed: Int, val total: Int, val currentPath: String)
    data class Verification(val entries: List<ItemResult>, val error: Error? = null)

    fun compare(entry: Entry, actualCrc32: Long): Status =
        if (entry.crc32 == actualCrc32) Status.MATCH else Status.MISMATCH

    /** Strict UTF-8 (optional BOM), bounded input/entries, and no duplicate paths. */
    fun parse(bytes: ByteArray): ParseResult {
        if (bytes.isEmpty()) return ParseResult(emptyList(), Error.EMPTY)
        if (bytes.size > MAX_MANIFEST_BYTES) return ParseResult(emptyList(), Error.MANIFEST_TOO_LARGE)
        val content = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) bytes.copyOfRange(3, bytes.size) else bytes
        val text = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(content)).toString()
        } catch (_: Exception) { return ParseResult(emptyList(), Error.INVALID_UTF8) }
        val entries = ArrayList<Entry>()
        val seen = HashSet<String>()
        val linePattern = Regex("^(.+?)\\s+([0-9a-fA-F]{8})$")
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue
            val match = linePattern.matchEntire(line)
                ?: return ParseResult(emptyList(), Error.INVALID_LINE)
            val path = match.groupValues[1].trim()
            if (path.length > MAX_PATH_LENGTH || !safeRelativePath(path)) return ParseResult(emptyList(), Error.UNSAFE_PATH)
            if (!seen.add(path.replace('\\', '/').lowercase())) return ParseResult(emptyList(), Error.DUPLICATE_PATH)
            if (entries.size >= MAX_ENTRIES) return ParseResult(emptyList(), Error.TOO_MANY_ENTRIES)
            entries += Entry(path, match.groupValues[2].toLong(16))
        }
        return if (entries.isEmpty()) ParseResult(emptyList(), Error.EMPTY) else ParseResult(entries)
    }

    internal fun safeRelativePath(path: String): Boolean {
        if (path.isBlank() || path.startsWith('/') || path.startsWith('\\') ||
            Regex("^[A-Za-z]:").containsMatchIn(path) || "://" in path ||
            path.any { it == '\u0000' || it.isISOControl() }) return false
        val normalized = path.replace('\\', '/')
        if (normalized.startsWith('/') || normalized.endsWith('/')) return false
        return normalized.split('/').all { it.isNotBlank() && it != "." && it != ".." && it.length <= 255 }
    }

    /** Pass the explicitly chosen SFV document URI and user-confirmed SAF tree URI. */
    suspend fun verify(
        resolver: ContentResolver,
        sfvUri: Uri,
        confirmedTree: DocumentFile,
        onProgress: suspend (Progress) -> Unit = {},
    ): Verification = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        suspend fun report(progress: Progress) {
            withContext(Dispatchers.Main.immediate) { onProgress(progress) }
        }
        val manifest = try {
            runInterruptible { resolver.openInputStream(sfvUri)?.use { readBounded(it, MAX_MANIFEST_BYTES, context::ensureActive) } }
                ?: return@withContext Verification(emptyList(), Error.READ_FAILED)
        } catch (_: ManifestLimitException) {
            return@withContext Verification(emptyList(), Error.MANIFEST_TOO_LARGE)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) { return@withContext Verification(emptyList(), Error.READ_FAILED) }
        val parsed = parse(manifest)
        if (!parsed.valid) return@withContext Verification(emptyList(), parsed.error)
        if (!confirmedTree.isDirectory) return@withContext Verification(emptyList(), Error.MISSING)
        val results = ArrayList<ItemResult>(parsed.entries.size)
        for ((index, entry) in parsed.entries.withIndex()) {
            context.ensureActive()
            report(Progress(index, parsed.entries.size, entry.path))
            val file = resolveInside(confirmedTree, entry.path)
            if (file == null) {
                results += ItemResult(entry, Status.MISSING)
                report(Progress(index + 1, parsed.entries.size, entry.path))
                continue
            }
            if (!file.isFile) {
                results += ItemResult(entry, Status.NOT_FILE)
                report(Progress(index + 1, parsed.entries.size, entry.path))
                continue
            }
            if (file.length() > MAX_FILE_BYTES) {
                results += ItemResult(entry, Status.FILE_TOO_LARGE)
                report(Progress(index + 1, parsed.entries.size, entry.path))
                continue
            }
            val actual = try {
                runInterruptible {
                    val stream = resolver.openInputStream(file.uri) ?: throw IllegalStateException("File could not be opened")
                    stream.use { crc32(it, context::ensureActive) }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: FileLimitException) {
                results += ItemResult(entry, Status.FILE_TOO_LARGE)
                report(Progress(index + 1, parsed.entries.size, entry.path))
                continue
            } catch (_: Exception) {
                results += ItemResult(entry, Status.READ_FAILED)
                report(Progress(index + 1, parsed.entries.size, entry.path))
                continue
            }
            results += ItemResult(entry, compare(entry, actual), actual)
            report(Progress(index + 1, parsed.entries.size, entry.path))
        }
        Verification(results)
    }

    /** Resolve children one by one under the explicitly confirmed tree. */
    private fun resolveInside(root: DocumentFile, path: String): DocumentFile? {
        if (!safeRelativePath(path)) return null
        var current = root
        val parts = path.replace('\\', '/').split('/')
        for ((index, part) in parts.withIndex()) {
            if (!current.isDirectory) return null
            current = current.findFile(part) ?: return null
            if (index < parts.lastIndex && !current.isDirectory) return null
        }
        return current
    }

    private fun crc32(input: InputStream, checkActive: () -> Unit): Long {
        val crc = CRC32()
        val buffer = ByteArray(BUFFER_BYTES)
        var bytes = 0L
        while (true) {
            checkActive()
            val count = input.read(buffer)
            if (count < 0) break
            if (count > 0) {
                bytes += count
                if (bytes > MAX_FILE_BYTES) throw FileLimitException()
                crc.update(buffer, 0, count)
            } else {
                val one = input.read()
                if (one < 0) break
                if (++bytes > MAX_FILE_BYTES) throw FileLimitException()
                crc.update(one)
            }
        }
        checkActive()
        return crc.value
    }

    private fun readBounded(input: InputStream, max: Int, checkActive: () -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            checkActive()
            val n = input.read(buffer)
            if (n < 0) break
            if (n > 0) {
                if (out.size().toLong() + n > max) throw ManifestLimitException()
                out.write(buffer, 0, n)
            } else {
                val one = input.read()
                if (one < 0) break
                if (out.size() >= max) throw ManifestLimitException()
                out.write(one)
            }
        }
        return out.toByteArray()
    }
    private class ManifestLimitException : Exception()
    private class FileLimitException : Exception()
}
