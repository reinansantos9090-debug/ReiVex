package com.reivex.browser.medialibrary.inspection

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout

internal object LocalSubtitleExport {
    data class Identity(
        val device: Long, val inode: Long, val size: Long,
        val modified: Long, val changed: Long, val modifiedNanos: Long, val changedNanos: Long,
    )
    data class Inspection(val identity: Identity, val tracks: List<MatroskaSubtitleExport.Track>)
    data class Prepared(val source: Uri, val identity: Identity, val bytes: ByteArray)

    suspend fun inspect(context: Context, source: Uri): Inspection =
        read(context, source, expected = null) { parser, identity -> Inspection(identity, parser.tracks()) }

    suspend fun prepare(
        context: Context,
        source: Uri,
        inspection: Inspection,
        track: MatroskaSubtitleExport.Track,
    ): Prepared = read(context, source, inspection.identity) { parser, identity ->
        Prepared(source, identity, parser.export(track))
    }

    private suspend fun <T> read(
        context: Context,
        uri: Uri,
        expected: Identity?,
        operation: (MatroskaSubtitleExport, Identity) -> T,
    ): T = withTimeout(WORK_LIMIT_MS) {
        runInterruptible(Dispatchers.IO) {
            requireLocalDocument(context, uri)
            val deadline = SystemClock.elapsedRealtime() + WORK_LIMIT_MS
            val descriptor = context.contentResolver.openAssetFileDescriptor(uri, "r") ?: throw IOException()
            descriptor.use { asset ->
                val before = identity(asset.fileDescriptor)
                if (expected != null && before != expected) {
                    throw MatroskaSubtitleExport.Rejected(MatroskaSubtitleExport.Reason.CHANGED_TRACK)
                }
                val start = asset.startOffset
                val available = before.size - start
                val length = asset.declaredLength.takeIf { it >= 0 } ?: available
                if (start < 0 || length <= 0 || length > available) throw IOException()
                asset.createInputStream().use { input ->
                    val parser = MatroskaSubtitleExport(length, { offset, data ->
                        val buffer = ByteBuffer.wrap(data)
                        while (buffer.hasRemaining()) {
                            budget(deadline)
                            if (input.channel.read(buffer, start + offset + buffer.position()) <= 0) throw EOFException()
                        }
                    }, { budget(deadline) })
                    val result = operation(parser, before)
                    if (identity(asset.fileDescriptor) != before) {
                        throw MatroskaSubtitleExport.Rejected(MatroskaSubtitleExport.Reason.CHANGED_TRACK)
                    }
                    result
                }
            }
        }
    }

    suspend fun save(context: Context, target: Uri, prepared: Prepared) = withTimeout(WORK_LIMIT_MS) {
        runInterruptible(Dispatchers.IO) {
            requireLocalDocument(context, target)
            if (prepared.source == target) throw IOException()
            val deadline = SystemClock.elapsedRealtime() + WORK_LIMIT_MS
            val fd = context.contentResolver.openFileDescriptor(target, "rw") ?: throw IOException()
            ParcelFileDescriptor.AutoCloseOutputStream(fd).use { stream ->
                val outputIdentity = identity(fd.fileDescriptor)
                if (outputIdentity.size != 0L || (outputIdentity.device == prepared.identity.device &&
                        outputIdentity.inode == prepared.identity.inode)) throw IOException()
                try {
                    var offset = 0
                    while (offset < prepared.bytes.size) {
                        budget(deadline)
                        val count = minOf(32 * 1024, prepared.bytes.size - offset)
                        stream.write(prepared.bytes, offset, count)
                        offset += count
                    }
                    stream.channel.force(true)
                    if (stream.channel.size() != prepared.bytes.size.toLong()) throw IOException()
                } catch (failure: Exception) {
                    // Best effort rollback of the new, originally empty document. No delete on a provider URI.
                    runCatching { stream.channel.truncate(0) }
                    throw failure
                }
            }
        }
    }

    private fun requireLocalDocument(context: Context, uri: Uri) {
        if (!LocalMediaInspectionPolicy.isLocalDocumentUri(uri.scheme, uri.authority,
                uri.query != null, uri.fragment != null, DocumentsContract.isDocumentUri(context, uri))) {
            throw SecurityException()
        }
    }

    private fun identity(fd: java.io.FileDescriptor): Identity {
        val stat = Os.fstat(fd)
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_ino == 0L || stat.st_size < 0L) throw IOException()
        return Identity(stat.st_dev, stat.st_ino, stat.st_size, stat.st_mtime, stat.st_ctime,
            if (Build.VERSION.SDK_INT >= 27) stat.st_mtim.tv_nsec else 0L,
            if (Build.VERSION.SDK_INT >= 27) stat.st_ctim.tv_nsec else 0L)
    }

    private fun budget(deadline: Long) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        if (SystemClock.elapsedRealtime() >= deadline) throw MatroskaSubtitleExport.Rejected(MatroskaSubtitleExport.Reason.LIMIT)
    }

    private const val WORK_LIMIT_MS = 12_000L
}
