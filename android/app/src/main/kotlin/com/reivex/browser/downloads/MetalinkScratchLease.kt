package com.reivex.browser.downloads

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.util.UUID

/** Owns the temporary piece staging directory until all of its stages have closed. */
internal class MetalinkScratchLease private constructor(
    val directory: File,
    private val leaseFile: RandomAccessFile,
    private val lock: FileLock,
) : Closeable {
    private var closed = false

    override fun close() = synchronized(gate) {
        if (closed) return@synchronized
        closed = true
        try {
            bestEffort { cleanRegisteredDirectory(directory, leaseFile, oldestAllowed = null) }
        } finally {
            try {
                bestEffort { lock.release() }
                bestEffort { leaseFile.close() }
            } finally {
                active.remove(directory.path)
            }
        }
    }

    companion object {
        internal const val ROOT_NAME = "reivex-metalink-scratch-v1"
        internal const val MARKER_NAME = "owner-v1.lease"
        internal const val MIN_ORPHAN_AGE_MS = 24L * 60 * 60 * 1_000
        private const val MAX_ORPHAN_CANDIDATES = 64
        private const val MAX_SESSION_ENTRIES = 128
        private val sessionName = Regex("session-[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
        private val pieceName = Regex("metalink-piece-[A-Za-z0-9_-]{1,80}\\.part")
        private val gate = Any()
        // A second channel in the same process can release locks on some systems when it closes.
        private val active = mutableSetOf<String>()

        internal fun open(cacheDir: File, nowMillis: Long = System.currentTimeMillis()): MetalinkScratchLease =
            synchronized(gate) {
                val cache = cacheDir.canonicalFile
                if (!cache.isDirectory) throw IOException("Espaço temporário Metalink indisponível.")
                val root = File(cache, ROOT_NAME)
                if (!root.exists()) root.mkdir()
                if (!canonicalDirectory(root)) throw IOException("Pasta temporária Metalink indisponível.")
                if (nowMillis > MIN_ORPHAN_AGE_MS) bestEffort { reap(root, nowMillis - MIN_ORPHAN_AGE_MS) }

                val directory = File(root, "session-${UUID.randomUUID()}")
                if (!directory.mkdir() || !canonicalDirectory(directory)) {
                    throw IOException("Sessão temporária Metalink indisponível.")
                }
                val marker = File(directory, MARKER_NAME)
                var file: RandomAccessFile? = null
                try {
                    if (!marker.createNewFile() || !canonicalRegularFile(marker)) {
                        throw IOException("Sessão temporária Metalink não pôde ser confirmada.")
                    }
                    val opened = RandomAccessFile(marker, "rw").also { file = it }
                    val lock = exclusiveLock(opened) ?: throw IOException("Sessão temporária Metalink já está em uso.")
                    opened.write(markerBytes(directory))
                    opened.fd.sync()
                    if (!canonicalDirectory(directory) || !canonicalRegularFile(marker)) {
                        throw IOException("Sessão temporária Metalink mudou.")
                    }
                    active.add(directory.path)
                    MetalinkScratchLease(directory, opened, lock)
                } catch (failure: Exception) {
                    // No stage has been handed out. An unregistered path is never reused.
                    bestEffort { file?.close() }
                    throw failure
                }
            }

        private fun reap(root: File, oldestAllowed: Long) {
            var matched = 0
            val candidates = root.list { _, name ->
                if (matched < MAX_ORPHAN_CANDIDATES && sessionName.matches(name)) {
                    matched++
                    true
                } else false
            } ?: return
            for (name in candidates) bestEffort {
                val directory = File(root, name)
                if (directory.path in active || !canonicalDirectory(directory) || !old(directory, oldestAllowed)) return@bestEffort
                val marker = File(directory, MARKER_NAME)
                if (!canonicalRegularFile(marker) || !old(marker, oldestAllowed) ||
                    marker.length() != markerBytes(directory).size.toLong()) return@bestEffort
                // No owner reuses a session UUID. An empty marker created during an external purge
                // cannot validate the session or authorize deletion.
                RandomAccessFile(marker, "rw").use { file ->
                    val lock = exclusiveLock(file) ?: return@use
                    lock.use { cleanRegisteredDirectory(directory, file, oldestAllowed) }
                }
            }
        }

        private fun cleanRegisteredDirectory(directory: File, leaseFile: RandomAccessFile, oldestAllowed: Long?) {
            if (!canonicalDirectory(directory) || !sessionName.matches(directory.name)) return
            val marker = File(directory, MARKER_NAME)
            if (!canonicalRegularFile(marker) || !registered(directory, leaseFile)) return
            if (oldestAllowed != null && (!old(directory, oldestAllowed) || !old(marker, oldestAllowed))) return
            val names = directory.list() ?: return
            if (names.size > MAX_SESSION_ENTRIES || MARKER_NAME !in names) return
            val parts = names.filter { it != MARKER_NAME }.map { File(directory, it) }
            if (parts.any { !pieceName.matches(it.name) || !canonicalRegularFile(it) ||
                    (oldestAllowed != null && !old(it, oldestAllowed))
                }) return
            for (part in parts) {
                if (!canonicalDirectory(directory) || !canonicalRegularFile(part) || !part.delete()) return
            }
            if (!canonicalDirectory(directory) || !canonicalRegularFile(marker) || !registered(directory, leaseFile)) return
            val remaining = directory.list() ?: return
            if (remaining.size == 1 && remaining[0] == MARKER_NAME && marker.delete()) directory.delete()
        }

        private fun registered(directory: File, file: RandomAccessFile): Boolean {
            val expected = markerBytes(directory)
            if (file.length() != expected.size.toLong()) return false
            val observed = ByteArray(expected.size)
            file.seek(0)
            file.readFully(observed)
            return observed.contentEquals(expected)
        }

        private fun markerBytes(directory: File): ByteArray =
            "reivex-metalink-scratch-v1\n${directory.name}\n".toByteArray(Charsets.US_ASCII)

        private fun canonicalDirectory(file: File): Boolean = file.canonicalFile == file && file.isDirectory
        private fun canonicalRegularFile(file: File): Boolean = file.canonicalFile == file && file.isFile
        private fun old(file: File, oldestAllowed: Long): Boolean = file.lastModified() in 1..oldestAllowed
        private fun exclusiveLock(file: RandomAccessFile): FileLock? = try {
            file.channel.tryLock()
        } catch (_: OverlappingFileLockException) {
            null
        }

        private inline fun bestEffort(operation: () -> Unit) {
            try {
                operation()
            } catch (_: IOException) {
                // Android may reclaim the cache during a scan. Keep this transfer independent.
            } catch (_: SecurityException) {
                // If ownership cannot be verified, leave the path untouched.
            }
        }
    }
}
