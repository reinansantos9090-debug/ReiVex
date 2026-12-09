package com.reivex.browser.filehub.sftp

import java.io.InputStream
import java.io.OutputStream
import kotlin.math.min

internal data class SftpAttributes(
    val type: Type,
    val size: Long? = null,
    val modified: Int? = null,
) {
    enum class Type { DIRECTORY, FILE, UNSUPPORTED }
}

/** Deliberately has no remote write, shell, discovery, or transfer of credentials outside SSH. */
internal interface SftpReadTransport {
    fun lstat(path: String): SftpAttributes
    fun canonicalPath(path: String): String
    fun list(path: String, visit: (name: String, attributes: SftpAttributes) -> Boolean)
    fun openRead(path: String): InputStream
}

internal class SftpScopedFiles(
    private val transport: SftpReadTransport,
    val root: SftpPath,
) {
    fun list(folder: SftpPath): SftpListing {
        checked(folder, SftpAttributes.Type.DIRECTORY)
        val entries = LinkedHashMap<SftpPath, SftpEntry>()
        var scanned = 0
        var truncated = false
        transport.list(folder.absolute) visit@{ name, attributes ->
            if (++scanned > MAX_SCANNED) {
                truncated = true
                false
            } else {
                val child = folder.child(name)
                val directory = attributes.type == SftpAttributes.Type.DIRECTORY
                val supported = directory || attributes.type == SftpAttributes.Type.FILE
                if (child != null && supported && child !in entries) {
                    if (entries.size >= MAX_DISPLAYED) {
                        truncated = true
                        return@visit false
                    }
                    entries[child] = SftpEntry(child, directory, attributes.size, attributes.modified)
                }
                true
            }
        }
        checked(folder, SftpAttributes.Type.DIRECTORY)
        return SftpListing(entries.values.sortedWith(
            compareByDescending<SftpEntry> { it.isDirectory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
        ), truncated)
    }

    /**
     * Revalidate the reviewed file immediately before and after OPEN and after the copy. SFTP v3
     * lacks atomic no-follow OPEN/OPENDIR; use a dedicated read-only, server-confined account when
     * another writer might race these checks. Byte count catches truncation, not same-size edits.
     */
    fun save(
        entry: SftpEntry,
        openDestination: () -> OutputStream,
        checkActive: () -> Unit,
        progress: (Long) -> Unit,
        activity: () -> Unit = {},
    ): Long {
        if (entry.isDirectory) throw SftpReadException(SftpFailure.PATH)
        val attributes = checked(entry.path, SftpAttributes.Type.FILE)
        val expected = attributes.size ?: throw SftpReadException(SftpFailure.CHANGED)
        if (entry.size != null && entry.size != expected ||
            entry.modified != null && entry.modified != attributes.modified
        ) throw SftpReadException(SftpFailure.CHANGED)
        checkActive()
        transport.openRead(entry.path.absolute).use { source ->
            if (attributes != checked(entry.path, SftpAttributes.Type.FILE)) {
                throw SftpReadException(SftpFailure.CHANGED)
            }
            checkActive()
            openDestination().use { destination ->
                val buffer = ByteArray(128 * 1024)
                var saved = 0L
                var lastReported = 0L
                while (saved < expected) {
                    checkActive()
                    val count = source.read(buffer, 0, min(buffer.size.toLong(), expected - saved).toInt())
                    if (count <= 0) throw SftpReadException(SftpFailure.CHANGED)
                    checkActive()
                    destination.write(buffer, 0, count)
                    saved += count
                    activity()
                    if (saved - lastReported >= REPORT_INTERVAL_BYTES) {
                        progress(saved)
                        lastReported = saved
                    }
                }
                checkActive()
                if (source.read() != -1 || attributes != checked(entry.path, SftpAttributes.Type.FILE)) {
                    throw SftpReadException(SftpFailure.CHANGED)
                }
                checkActive()
                progress(saved)
                return saved
            }
        }
    }

    private fun checked(path: SftpPath, expected: SftpAttributes.Type): SftpAttributes {
        if (!root.contains(path)) throw SftpReadException(SftpFailure.PATH)
        val prefixes = path.prefixes()
        var entry: SftpAttributes? = null
        prefixes.forEachIndexed { index, prefix ->
            val current = transport.lstat(prefix.absolute)
            val required = if (index == prefixes.lastIndex) expected else SftpAttributes.Type.DIRECTORY
            if (current.type != required) throw SftpReadException(SftpFailure.PATH)
            entry = current
        }
        if (SftpPath.parse(transport.canonicalPath(path.absolute)) != path) {
            throw SftpReadException(SftpFailure.PATH)
        }
        return requireNotNull(entry)
    }

    private companion object {
        const val MAX_SCANNED = 4_000
        const val MAX_DISPLAYED = 500
        const val REPORT_INTERVAL_BYTES = 1024 * 1024
    }
}
