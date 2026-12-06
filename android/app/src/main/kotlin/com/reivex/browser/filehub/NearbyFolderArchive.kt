package com.reivex.browser.filehub

import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.Normalizer
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal class NearbyFolderArchiveLimit : IOException()
internal data class NearbyFolderEntry(
    val segments: List<String>,
    val file: (() -> InputStream?)? = null,
)

/** Packages a selection, never extracts another archive. Relative entry names are generated here. */
internal object NearbyFolderArchive {
    const val MAX_ENTRIES = 300
    const val MAX_DEPTH = 12
    const val MAX_BYTES = 256L * 1024 * 1024
    private val reserved = Regex("(?i)^(con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\\.|$)")

    fun write(entries: List<NearbyFolderEntry>, output: OutputStream, limit: Long = MAX_BYTES,
        checkActive: () -> Unit = {}) {
        require(limit > 0)
        if (entries.isEmpty() || entries.size > MAX_ENTRIES) throw NearbyFolderArchiveLimit()
        val checked = linkedMapOf<String, Pair<String, NearbyFolderEntry>>()
        for (entry in entries) {
            checkActive()
            if (entry.segments.isEmpty() || entry.segments.size > MAX_DEPTH) throw NearbyFolderArchiveLimit()
            val path = entry.segments.joinToString("/") { safeSegment(it) }
            val key = path.lowercase(Locale.ROOT)
            if (checked.put(key, path to entry) != null) throw IOException("Ambiguous archive entry")
        }
        checked.forEach { (key, entry) ->
            val parent = key.substringBeforeLast('/', "")
            if (parent.isNotEmpty() && checked[parent]?.second?.file != null) throw IOException("Invalid archive tree")
            if (entry.first.length > 1024) throw NearbyFolderArchiveLimit()
        }
        var rawBytes = 0L
        ZipOutputStream(LimitedOutput(output, limit)).use { zip ->
            zip.setLevel(Deflater.BEST_SPEED)
            val buffer = ByteArray(64 * 1024)
            checked.values.forEach { (path, item) ->
                checkActive()
                val open = item.file
                val entry = ZipEntry(if (open == null) "$path/" else path)
                // A neutral ZIP timestamp; unnecessary provider metadata is not shared.
                entry.time = 315532800000L
                zip.putNextEntry(entry)
                if (open != null) (open() ?: throw IOException("Unavailable folder member")).use { source ->
                    while (true) {
                        checkActive()
                        val count = source.read(buffer)
                        if (count < 0) break
                        if (count == 0) throw IOException("No progress while reading folder member")
                        if (count > limit - rawBytes) throw NearbyFolderArchiveLimit()
                        rawBytes += count
                        zip.write(buffer, 0, count)
                    }
                }
                zip.closeEntry()
            }
        }
    }

    fun safeSegment(value: String): String {
        val name = Normalizer.normalize(value, Normalizer.Form.NFC)
        if (name.length !in 1..160 || name.trim() != name || name.endsWith('.') || name == "." || name == ".." ||
            name.any { it.isISOControl() || it.category == CharCategory.FORMAT || it in "/\\:<>\"|?*" } ||
            reserved.containsMatchIn(name)) throw IOException("Incompatible folder name")
        return name
    }

    private class LimitedOutput(output: OutputStream, private val limit: Long) : FilterOutputStream(output) {
        private var used = 0L
        private fun reserve(n: Int) {
            if (n < 0 || n > limit - used) throw NearbyFolderArchiveLimit()
            used += n
        }
        override fun write(value: Int) { reserve(1); out.write(value) }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            reserve(length)
            out.write(bytes, offset, length)
        }
    }
}
