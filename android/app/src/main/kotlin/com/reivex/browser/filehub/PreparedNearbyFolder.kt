package com.reivex.browser.filehub

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class PreparedNearbyFolder(val name: String, private val path: File) {
    val bytes get() = path.length()
    fun open() = path.takeIf(File::isFile)?.inputStream()
    fun dispose() { path.delete() }
}

internal suspend fun prepareNearbyFolder(context: Context, uri: Uri): PreparedNearbyFolder {
    var pendingFile: File? = null
    try {
        return withContext(Dispatchers.IO) {
            val io = currentCoroutineContext()
            val root = DocumentFile.fromTreeUri(context, uri) ?: throw IOException("Folder unavailable")
            if (!root.isDirectory) throw IOException("Folder unavailable")
            val label = NearbyFolderArchive.safeSegment(root.name ?: "Pasta")
            val entries = ArrayList<NearbyFolderEntry>()
            val saw = HashSet<Uri>()
            fun visit(file: DocumentFile, parts: List<String>) {
                io.ensureActive()
                if (!saw.add(file.uri) || parts.size > NearbyFolderArchive.MAX_DEPTH ||
                    entries.size >= NearbyFolderArchive.MAX_ENTRIES) throw NearbyFolderArchiveLimit()
                val path = parts + NearbyFolderArchive.safeSegment(file.name ?: if (parts.isEmpty()) label else throw IOException("Unnamed entry"))
                if (path.size > NearbyFolderArchive.MAX_DEPTH) throw NearbyFolderArchiveLimit()
                if (file.isDirectory) {
                    entries += NearbyFolderEntry(path)
                    file.listFiles().forEach { visit(it, path) }
                } else if (file.isFile) {
                    entries += NearbyFolderEntry(path) { context.contentResolver.openInputStream(file.uri) }
                } else {
                    throw IOException("Unsupported folder member")
                }
            }
            visit(root, emptyList())
            val storage = File(context.cacheDir, "nearby-prepared")
            if (!storage.isDirectory && !storage.mkdirs()) throw IOException("Folder cache unavailable")
            val oldest = System.currentTimeMillis() - 2 * 60 * 60_000L
            storage.listFiles()?.filter { it.name.startsWith("share-") && it.extension == "zip" && it.lastModified() < oldest }
                ?.forEach { it.delete() }
            val out = File.createTempFile("share-", ".zip", storage).also { pendingFile = it }
            out.outputStream().use { stream -> NearbyFolderArchive.write(entries, stream) { io.ensureActive() } }
            io.ensureActive()
            PreparedNearbyFolder(label.take(154) + ".zip", out)
        }
    } catch (error: Throwable) {
        pendingFile?.delete()
        throw error
    }
}
