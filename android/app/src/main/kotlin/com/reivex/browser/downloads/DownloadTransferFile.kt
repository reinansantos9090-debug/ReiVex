package com.reivex.browser.downloads

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

internal enum class TransferUriCleanupResult {
    DELETED, MISSING, FAILED;
    val resolved: Boolean get() = this != FAILED
}

internal fun classifyTransferUriCleanup(deleteCount: Int, itemExists: Boolean?): TransferUriCleanupResult =
    when {
        deleteCount > 0 -> TransferUriCleanupResult.DELETED
        itemExists == false -> TransferUriCleanupResult.MISSING
        else -> TransferUriCleanupResult.FAILED
    }

internal fun mayAttachTransferUri(state: String, generation: Long, expectedGeneration: Long, cleanupPending: Boolean): Boolean =
    state == "DOWNLOADING" && generation == expectedGeneration && !cleanupPending

internal fun shouldRetryCancelledTransferCleanup(state: String, cleanupPending: Boolean, active: Boolean): Boolean =
    state == "CANCELLED" && cleanupPending && !active

internal inline fun deleteTransferUri(
    usesSafTree: Boolean,
    deleteDocument: () -> Boolean,
    deleteContent: () -> Int,
): Int = if (usesSafTree) {
    if (deleteDocument()) 1 else 0
} else deleteContent()

/**
 * Newly queued downloads use their final public storage volume from the first byte.
 * Previously started private .part files remain readable and resume without a forced
 * copy/migration, and Android <29 retains the prior safe implementation.
 *
 * A persisted transferUri survives process death. No app-private full-episode staging
 * or second copy is made for normal downloads on Android 10+.
 */
internal class DownloadTransferFile(private val context: Context, private val store: DownloadStore, val id: String) {
    val legacyFile: File get() = store.partial(id)
    val uri: Uri? get() = store.get(id)?.json?.optString("transferUri")
        ?.takeIf(String::isNotBlank)?.let(Uri::parse)
    val isPublic: Boolean get() = uri != null

    fun prepare(adaptiveSource: Boolean = false) = withDownloadStorageAccess {
        if(uri != null) {
            // Resume downloads created by an older ReiVex build without
            // keeping their MediaStore row hidden under "pending-...part".
            runCatching { syncName() }
            return@withDownloadStorageAccess
        }
        val item = store.get(id) ?: throw IOException("Download não encontrado")
        val expectedGeneration = item.generation
        // A previously started private transfer must continue from its committed bytes.
        if ((item.bytes > 0L || legacyFile.length() > 0L) && legacyFile.exists()) return@withDownloadStorageAccess
        val advanced = DownloadAdvancedPreferences(context)
        val adaptive = adaptiveSource || item.json.optBoolean("hls") || item.json.optBoolean("adaptiveDash")
        val stageLocally = item.json.optString("destination").isBlank() && adaptive &&
            advanced.enabled(AdvancedDownloadFlag.INTERNAL_MEDIA)
        if(Build.VERSION.SDK_INT < 29 || stageLocally) {
            // Android 7-9 continue using the existing private staging/export
            // path; create the old placeholder only for those devices.
            if(!legacyFile.exists()) legacyFile.createNewFile()
            return@withDownloadStorageAccess
        }
        val destination=item.json.optString("destination")
        val created = if(destination.isNotBlank()) {
            val parent = DocumentFile.fromTreeUri(context, Uri.parse(destination))
                ?: throw IOException("Pasta de download indisponível")
            parent.createFile(item.mime, item.name)?.uri
                ?: throw IOException("Não foi possível criar arquivo na pasta selecionada")
        } else {
            context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,ContentValues().apply {
                // The public download is deliberately visible with its actual filename
                // from the first byte. Keep unfinished rows out of the ReiVex
                // Android Downloads using their persisted transfer URI, not a .part name.
                put(MediaStore.Downloads.DISPLAY_NAME,item.name)
                put(MediaStore.Downloads.MIME_TYPE,item.mime)
                put(MediaStore.Downloads.RELATIVE_PATH, advancedDownloadPublicDirectory(item.name, advanced))
                put(MediaStore.Downloads.IS_PENDING,0)
            }) ?: throw IOException("Não foi possível iniciar arquivo em Downloads/ReiVex")
        }
        try {
            // Reject non-seekable cloud/tree providers; pause, ranges and player
            // depend on true positional I/O rather than an app-private fallback.
            context.contentResolver.openFileDescriptor(created,"rw")?.use { descriptor ->
                // The ParcelFileDescriptor owns the FD for this probe.
                FileOutputStream(descriptor.fileDescriptor).channel.position(0)
            } ?: throw IOException("Destino não permite gravação direta")
            store.mutate(id) {
                if (!mayAttachTransferUri(it.optString("state"), it.optLong("generation"), expectedGeneration,
                        it.optBoolean("transferCleanupPending"))) {
                    // An obsolete transfer must not cancel the coroutine processing the queue.
                    throw IOException("A tarefa de download mudou durante a preparação.")
                }
                it.put("transferUri",created.toString())
            }
        } catch(error:Exception) {
            if (!discardForCleanup(created).resolved) runCatching {
                store.mutate(id) {
                    if (it.optLong("generation") == expectedGeneration && it.optString("transferUri").isBlank()) {
                        it.put("transferUri", created.toString())
                        if (it.optString("state") == "CANCELLED") it.put("transferCleanupPending", true)
                        it.put("message", "O arquivo parcial ainda está na pasta. Autorize novamente a pasta para removê-lo.")
                    }
                }
            }
            throw error
        }
    }

    /**
     * Keep the name in Samsung My Files synchronized when the server later
     * identifies a different extension/filename. The content URI remains stable.
     */
    fun syncName() = withDownloadStorageAccess {
        val transfer=uri ?: return@withDownloadStorageAccess
        val item=store.get(id) ?: return@withDownloadStorageAccess
        if(transfer.authority==MediaStore.AUTHORITY && Build.VERSION.SDK_INT>=29) {
            val changed=context.contentResolver.update(transfer,ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME,item.name)
                put(MediaStore.Downloads.MIME_TYPE,item.mime)
                put(MediaStore.Downloads.IS_PENDING,0)
            },null,null)
            if(changed<=0) throw IOException("Não foi possível atualizar o nome público do download")
        } else if(transfer.scheme=="content") {
            val renamed=DocumentsContract.renameDocument(context.contentResolver,transfer,item.name)
                ?: throw IOException("Não foi possível atualizar o nome do download")
            if(renamed!=transfer) store.mutate(id) { it.put("transferUri",renamed.toString()) }
        }
    }

    fun open(write: Boolean=true): DownloadRandomFile = withDownloadStorageAccess {
        val target=uri
        if(target!=null) {
            val descriptor=context.contentResolver.openFileDescriptor(target,if(write) "rw" else "r")
                ?: throw IOException("O armazenamento público não está acessível")
            DownloadRandomFile.openDescriptor(descriptor,write)
        } else DownloadRandomFile.openLegacy(legacyFile,write)
    }

    fun readUri(): Uri = uri ?: Uri.fromFile(legacyFile)

    /** Positional reader over the same partial file; never exposes bytes by file length alone. */
    fun openReader(requireExplicitSeekability: Boolean = false): DownloadRandomFile = withDownloadStorageAccess {
        val transfer = uri
        if (transfer == null) {
            DownloadRandomFile.openLegacy(legacyFile, write = false)
        } else {
            val descriptor = context.contentResolver.openFileDescriptor(transfer, "r")
                ?: throw IOException("Destino não permite leitura posicionada")
            try {
                // SEEK_CUR at offset zero checks a provider's descriptor without moving it or reading data.
                if (requireExplicitSeekability) {
                    try { android.system.Os.lseek(descriptor.fileDescriptor, 0L, android.system.OsConstants.SEEK_CUR) }
                    catch (error: android.system.ErrnoException) {
                        if (error.errno == android.system.OsConstants.ESPIPE)
                            throw ProgressiveReaderNotSeekableException(error)
                        throw IOException("Não foi possível abrir a leitura posicionada", error)
                    }
                }
                DownloadRandomFile.openDescriptor(descriptor, write = false)
            } catch (error: Exception) {
                runCatching { descriptor.close() }
                throw error
            }
        }
    }
    fun inputStream(): InputStream = withDownloadStorageAccess {
        uri?.let {
            context.contentResolver.openInputStream(it) ?: throw IOException("Falha ao ler download")
        } ?: FileInputStream(legacyFile)
    }
    fun size(): Long = open(false).use {it.length()}
    fun sizeOf(candidate: Uri):Long = withDownloadStorageAccess {
        context.contentResolver.openFileDescriptor(candidate,"r")?.use { descriptor ->
            val stat=descriptor.statSize
            if(stat>=0) stat else FileInputStream(descriptor.fileDescriptor).channel.use {it.size()}
        } ?: throw IOException("Não foi possível confirmar o tamanho final")
    }
    fun discardSource() {
        uri?.let {runCatching {context.contentResolver.delete(it,null,null)}} ?: legacyFile.delete()
    }

    fun sibling(suffix: String, mime: String = "video/mp4"): Uri = withDownloadStorageAccess {
        val current=store.get(id) ?: throw IOException("Download não encontrado")
        val destination=current.json.optString("destination")
        val siblingName="ReiVex-$id.$suffix"
        if(destination.isNotBlank()) {
            val parent=DocumentFile.fromTreeUri(context,Uri.parse(destination))
                ?: throw IOException("Pasta de download indisponível")
            parent.createFile(mime,siblingName)?.uri
                ?: throw IOException("Não foi possível criar a mídia temporária")
        } else {
            if(Build.VERSION.SDK_INT<29) throw IOException("Destino público indisponível")
            context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME,".$siblingName")
                put(MediaStore.Downloads.MIME_TYPE,mime)
                put(MediaStore.Downloads.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS+"/ReiVex/")
                put(MediaStore.Downloads.IS_PENDING,1)
            }) ?: throw IOException("Não foi possível criar a mídia temporária")
        }
    }

    fun publish(candidate: Uri, name: String, mime: String): Uri = withDownloadStorageAccess {
        if(candidate.authority==MediaStore.AUTHORITY && Build.VERSION.SDK_INT>=29) {
            val changed=context.contentResolver.update(candidate,ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME,name)
                put(MediaStore.Downloads.MIME_TYPE,mime)
                put(MediaStore.Downloads.IS_PENDING,0)
            },null,null)
            if(changed<=0) throw IOException("Não foi possível publicar o vídeo no armazenamento público")
            candidate
        }
        else if(candidate.scheme=="content") {
            DocumentsContract.renameDocument(context.contentResolver,candidate,name)
                ?: throw IOException("Não foi possível renomear o arquivo na pasta selecionada")
        } else candidate
    }
    fun discard(uri: Uri) {
        runCatching { context.contentResolver.delete(uri, null, null) }
    }

    fun discardForCleanup(uri: Uri): TransferUriCleanupResult {
        val destination = store.get(id)?.json?.optString("destination").orEmpty()
        if (destination.isNotBlank() && selectedDownloadTree(context, destination) == null)
            return TransferUriCleanupResult.FAILED
        return try {
            val deleted = deleteTransferUri(
                usesSafTree = destination.isNotBlank(),
                deleteDocument = { DocumentsContract.deleteDocument(context.contentResolver, uri) },
                deleteContent = { context.contentResolver.delete(uri, null, null) },
            )
            if (deleted > 0) return TransferUriCleanupResult.DELETED
            val cursor = context.contentResolver.query(uri, null, null, null, null)
                ?: return TransferUriCleanupResult.FAILED
            val exists = cursor.use { it.moveToFirst() }
            classifyTransferUriCleanup(deleted, exists)
        } catch (_: Exception) {
            TransferUriCleanupResult.FAILED
        }
    }
}

/** Seekable descriptor for both MediaStore and older app-private partial files. */
internal class DownloadRandomFile private constructor(
    private val legacy: RandomAccessFile?,
    private val descriptor: ParcelFileDescriptor?,
    private val stream: Closeable?,
    private val channel: FileChannel,
): ProgressiveByteReader {
    companion object {
        fun openLegacy(file: File,write: Boolean): DownloadRandomFile {
            return withDownloadStorageAccess {
                val random=RandomAccessFile(file,if(write) "rw" else "r")
                DownloadRandomFile(random,null,null,random.channel)
            }
        }
        fun openDescriptor(pfd: ParcelFileDescriptor,write: Boolean): DownloadRandomFile {
            return withDownloadStorageAccess {
                val handle: Closeable = if(write) FileOutputStream(pfd.fileDescriptor) else FileInputStream(pfd.fileDescriptor)
                val channel=if(write) (handle as FileOutputStream).channel else (handle as FileInputStream).channel
                DownloadRandomFile(null,pfd,handle,channel)
            }
        }
    }
    fun length(): Long = withDownloadStorageAccess { channel.size() }
    fun setLength(length: Long) = withDownloadStorageAccess {
        require(length>=0)
        if(length<channel.size()) channel.truncate(length)
        else if(length>channel.size()) {
            channel.position(length-1)
            channel.write(ByteBuffer.wrap(byteArrayOf(0)))
        }
    }
    fun seek(position: Long) = withDownloadStorageAccess { channel.position(position) }
    val filePointer: Long get() = channel.position()
    fun write(bytes: ByteArray,offset: Int=0,length: Int=bytes.size-offset) = withDownloadStorageAccess {
        val buffer=ByteBuffer.wrap(bytes,offset,length)
        while(buffer.hasRemaining()) {
            if(channel.write(buffer)<=0) throw IOException("Destino parou de aceitar dados")
        }
    }
    fun read(bytes: ByteArray,offset: Int,length: Int):Int =
        withDownloadStorageAccess { channel.read(ByteBuffer.wrap(bytes,offset,length)) }
    override fun readAt(position: Long, bytes: ByteArray, offset: Int, length: Int): Int =
        withDownloadStorageAccess {
            require(position >= 0L && offset >= 0 && length >= 0 && offset <= bytes.size - length)
            channel.read(ByteBuffer.wrap(bytes, offset, length), position)
        }
    /**
     * Flushes file data to storage. [metadata] also forces file metadata
     * (timestamps and other attributes); periodic progress checkpoints only
     * need the data and the size required to read it back, which
     * force(false) already guarantees, so they skip the metadata flush.
     * Truncation, pause and finalization keep the full sync.
     */
    fun sync(metadata: Boolean = true) = withDownloadStorageAccess { channel.force(metadata) }
    override fun close() {
        // The stream/channel and ParcelFileDescriptor share the native FD.
        // Closing one may implicitly close the others; clean up every owner.
        runCatching {channel.close()}
        runCatching {stream?.close()}
        runCatching {legacy?.close()}
        runCatching {descriptor?.close()}
    }
}
