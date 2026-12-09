package com.reivex.browser.downloads

import android.content.Context
import java.io.File
import java.io.IOException

/** The download runner and the statistics screen run in the same process. */
internal object DownloadBodyStats {
    const val CHECKPOINT_MILLIS = 30_000L
    private var history: DownloadBodyByteHistory? = null

    @Synchronized
    fun local(context: Context): DownloadBodyByteHistory =
        history ?: DownloadBodyByteHistory(
            object : DownloadBodyBytePersistence {
                private val disk by lazy {
                    val dir = context.applicationContext.noBackupFilesDir
                        ?: throw IOException("Local statistics directory unavailable")
                    DownloadBodyByteFile(File(dir, "download-body-bytes-v1"))
                }

                override fun read(): DownloadBodyByteSnapshot = disk.read()
                override fun write(snapshot: DownloadBodyByteSnapshot) = disk.write(snapshot)
            },
            System::currentTimeMillis,
        ).also { history = it }

    fun checkpoint(history: DownloadBodyByteHistory) {
        try {
            history.flush()
        } catch (_: IOException) {
            // Statistics are optional and must never fail a transfer.
        } catch (_: SecurityException) {
        }
    }
}
