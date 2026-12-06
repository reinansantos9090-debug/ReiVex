package com.reivex.browser.downloads

import android.content.Context
import androidx.annotation.RequiresApi
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/** Read-only observation. A missing queue record is not proof that a file is safe to delete. */
@RequiresApi(26)
internal object DownloadPartialStorageInventory {
    private const val MAX_OBSERVED_ENTRIES = 4096
    private val partialName =
        Regex("([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})(?:\\.metalink)?\\.part")

    data class Result(
        val files: Int,
        val logicalBytes: Long,
        val filesWithoutQueueRecord: Int,
        val complete: Boolean,
    )

    fun scan(root: Path, existingQueueIds: (Set<String>) -> Set<String>): Result {
        val rootAttributes = attributesOrMissing(root) ?: return Result(0, 0, 0, true)
        if (!rootAttributes.isDirectory || root.toRealPath() != root.toAbsolutePath().normalize()) {
            throw IOException("Private partial directory is unavailable")
        }
        val records = ArrayList<Pair<String, Long>>()
        var complete = true
        Files.newDirectoryStream(root).use { files ->
            val entries = files.iterator()
            var observed = 0
            while (entries.hasNext()) {
                if (observed++ >= MAX_OBSERVED_ENTRIES) {
                    complete = false
                    break
                }
                val entry = entries.next()
                val id = partialName.matchEntire(entry.fileName.toString())?.groupValues?.get(1) ?: continue
                val attrs = attributesOrMissing(entry) ?: continue
                if (attrs.isRegularFile) records += id to attrs.size().coerceAtLeast(0)
            }
        }
        val known = if (records.isEmpty()) emptySet() else existingQueueIds(records.mapTo(HashSet()) { it.first })
        var bytes = 0L
        var withoutRecord = 0
        for ((id, size) in records) {
            if (size > Long.MAX_VALUE - bytes) {
                complete = false
                bytes = Long.MAX_VALUE
            } else bytes += size
            if (id !in known) withoutRecord++
        }
        return Result(records.size, bytes, withoutRecord, complete)
    }

    private fun attributesOrMissing(path: Path): BasicFileAttributes? = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) {
        null
    }
}

@RequiresApi(26)
internal fun readPrivatePartialInventory(context: Context): DownloadPartialStorageInventory.Result {
    val root = File(context.filesDir.canonicalFile, NATIVE_DOWNLOADS_DIRECTORY).toPath()
    return DownloadPartialStorageInventory.scan(root) { ids ->
        ReiVexDownloadsDatabase(context).use { db ->
            db.read { connection ->
                buildSet {
                    for (chunk in ids.chunked(250)) {
                        val placeholders = chunk.joinToString(",") { "?" }
                        connection.rawQuery("SELECT id FROM native_downloads WHERE id IN ($placeholders)", chunk.toTypedArray())
                            .use { rows -> while (rows.moveToNext()) add(rows.getString(0)) }
                    }
                }
            }
        }
    }
}
