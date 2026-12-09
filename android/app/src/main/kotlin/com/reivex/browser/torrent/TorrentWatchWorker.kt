package com.reivex.browser.torrent

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.util.Base64
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Scans only immediate .torrent files in the user-granted tree. Downloads retain their own network constraints. */
internal class TorrentWatchWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 26) return@withContext Result.success()
        val queue = TorrentQueue.get(applicationContext)
        val options = queue.readOptions()
        if (!options.mayWatch) return@withContext Result.success()
        val tree = Uri.parse(options.watchTree ?: return@withContext Result.success())
        val resolver = applicationContext.contentResolver
        if (resolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission })
            return@withContext Result.success()
        try {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            val history = applicationContext.getSharedPreferences("reivex.torrent-watch", Context.MODE_PRIVATE)
            val signatures = LinkedHashSet(history.getStringSet(tree.toString(), emptySet()).orEmpty())
            val nextRowKey = "next-row:$tree"
            val previousRow = history.getInt(nextRowKey, 0).coerceAtLeast(0)
            val window = TorrentWatchScanWindow(previousRow)
            resolver.query(children, cols, null, null, null)?.use { rows ->
                if (previousRow > 0) rows.moveToPosition(previousRow - 1)
                while (window.canInspect) {
                    currentCoroutineContext().ensureActive()
                    if (!rows.moveToNext()) {
                        window.endOfDirectory()
                        break
                    }
                    window.inspected(rows.position)
                    val name = rows.getString(1).orEmpty()
                    if (!name.endsWith(".torrent", true) || rows.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR ||
                        rows.getLong(3) > MAX_TORRENT_METADATA_BYTES) continue
                    val current = queue.readOptions()
                    if (!current.mayWatch || current.watchTree != options.watchTree) break
                    val id = rows.getString(0) ?: continue
                    val size = rows.getLong(3)
                    val modified = rows.getLong(4)
                    val signature = if (size > 0 && modified > 0) {
                        Base64.encodeToString(id.toByteArray(Charsets.UTF_8), Base64.NO_WRAP) + ":$size:$modified"
                    } else null
                    if (signature != null && signature in signatures) continue
                    val document = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    window.attemptedImport()
                    try {
                        val added = queue.enqueueDocument(document, expectedWatchTree = tree.toString())
                        signature?.let(signatures::add)
                        val after = queue.readOptions()
                        if (after.mayWatch && after.watchTree == options.watchTree && after.removeImported &&
                            queue.hasScheduledImport(added) &&
                            signature != null && resolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }) {
                            // If the provider cannot identify the same version, leave the original in place.
                            val sameVersion = resolver.query(document, cols, null, null, null)?.use { check ->
                                check.moveToFirst() && check.getString(0) == id && check.getString(1) == name &&
                                    check.getLong(3) == size && check.getLong(4) == modified
                            } == true
                            val latest = queue.readOptions()
                            if (sameVersion && latest.mayWatch && latest.removeImported && latest.watchTree == options.watchTree) {
                                runCatching { DocumentsContract.deleteDocument(resolver, document) }
                            }
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: TorrentDuplicateException) { signature?.let(signatures::add) }
                    catch (_: Exception) {
                        // Leave unreadable and invalid descriptors alone; a provider may still be writing them.
                    }
                }
            }
            history.edit()
                .putStringSet(tree.toString(), signatures.toList().takeLast(512).toSet())
                .putInt(nextRowKey, window.nextRow)
                .apply()
            Result.success()
        } catch (e: CancellationException) { throw e }
        catch (_: SecurityException) { Result.success() }
        catch (_: Exception) { Result.retry() }
    }

    companion object {
        private const val UNIQUE = "reivex.torrent.watch"
        fun sync(context: Context, options: TorrentOptions) {
            val manager = WorkManager.getInstance(context)
            if (options.mayWatch) {
                manager.enqueueUniquePeriodicWork(UNIQUE, ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<TorrentWatchWorker>(15, TimeUnit.MINUTES).build())
            } else manager.cancelUniqueWork(UNIQUE)
        }
    }
}


/** Rotates the bounded scan so large folders cannot starve later entries. */
internal class TorrentWatchScanWindow(startRow: Int) {
    var nextRow = startRow
        private set
    private var seen = 0
    private var attempted = 0
    val canInspect: Boolean get() = seen < 2048 && attempted < 24

    fun inspected(position: Int) {
        seen++
        nextRow = position + 1
    }

    fun attemptedImport() { attempted++ }
    fun endOfDirectory() { nextRow = 0 }
}
