package com.reivex.browser.torrent

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest

/** The local SAF document is copied as checked numeric rules; no source URI or grant is saved. */
internal class TorrentIpBlocklistStore(context: Context) {
    private val base = File(context.applicationContext.noBackupFilesDir, "torrent-peer-blocklist-v1")
    private val atomic = AtomicFile(base)

    @Throws(IOException::class)
    fun read(): List<TorrentIpBlocklist.Rule> = synchronized(lock) {
        try { readLocked() }
        catch (_: IOException) { throw IOException(UNAVAILABLE) }
        catch (_: SecurityException) { throw IOException(UNAVAILABLE) }
    }

    @Throws(IOException::class)
    fun replace(review: TorrentIpBlocklist.Review) {
        require(review.rules.size in 1..TorrentIpBlocklist.MAX_RULES)
        write(review.rules)
    }

    @Throws(IOException::class)
    fun remove() = write(emptyList())

    private fun write(rules: List<TorrentIpBlocklist.Rule>) = synchronized(lock) {
        val payload = rules.joinToString("\n", transform = TorrentIpBlocklist.Rule::encoded).toByteArray(Charsets.US_ASCII)
        check(payload.size <= TorrentIpBlocklist.MAX_BYTES)
        val header = "$MARKER${digest(payload)}\n".toByteArray(Charsets.US_ASCII)
        try {
            val output = atomic.startWrite()
            try {
                output.write(header)
                output.write(payload)
            } catch (error: Exception) {
                atomic.failWrite(output)
                throw error
            }
            atomic.finishWrite(output)
            // AtomicFile reports some device/filesystem failures only via Android logging.
            // Don't tell the user that an uncommitted preference was saved.
            if (readLocked() != rules) throw IOException(UNAVAILABLE)
        } catch (_: IOException) {
            throw IOException("Não foi possível salvar a lista de bloqueio de IP.")
        } catch (_: SecurityException) {
            throw IOException("Não foi possível salvar a lista de bloqueio de IP.")
        }
    }

    private fun readLocked(): List<TorrentIpBlocklist.Rule> {
        val input = try { atomic.openRead() } catch (error: FileNotFoundException) {
            val parent = base.parentFile ?: throw IOException(UNAVAILABLE)
            // Listing distinguishes an unconfigured app from an unreadable/corrupt existing file.
            val entries = parent.list() ?: throw IOException(UNAVAILABLE)
            if (entries.none { it == base.name || it == "${base.name}.bak" || it == "${base.name}.new" }) return emptyList()
            throw error
        }
        val bytes = input.use { TorrentIpBlocklist.readBounded(it, TorrentIpBlocklist.MAX_BYTES + HEADER_BYTES) }
        if (bytes.size < HEADER_BYTES || bytes[HEADER_BYTES - 1] != '\n'.code.toByte()) throw IOException(UNAVAILABLE)
        val header = String(bytes, 0, HEADER_BYTES - 1, Charsets.US_ASCII)
        val payload = bytes.copyOfRange(HEADER_BYTES, bytes.size)
        if (header != "$MARKER${digest(payload)}") throw IOException(UNAVAILABLE)
        return TorrentIpBlocklist.parse(payload, allowEmpty = true).rules
    }

    private companion object {
        val lock = Any()
        const val MARKER = "REIVEX-TORRENT-IP-V1 "
        val HEADER_BYTES = MARKER.length + 64 + 1
        const val UNAVAILABLE = "A lista de bloqueio de IP não pôde ser validada. Confira as configurações de torrent."
        const val DIGITS = "0123456789abcdef"

        fun digest(payload: ByteArray): String = buildString(64) {
            for (byte in MessageDigest.getInstance("SHA-256").digest(payload)) {
                val n = byte.toInt() and 255
                append(DIGITS[n ushr 4]); append(DIGITS[n and 15])
            }
        }
    }
}
