package com.reivex.browser.filehub

import java.io.Closeable
import java.io.InputStream
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException

internal object StorageDuplicateScan {
    const val MAX_RECORDS = 120
    const val MAX_READ_BYTES = 512L * 1024 * 1024
    const val TIMEOUT_MILLIS = 15_000L

    data class Candidate<T>(val id: String, val name: String, val knownBytes: Long?, val reference: T)
    data class FileIdentity(val device: Long, val inode: Long)
    data class FileTime(val seconds: Long, val nanoseconds: Long)
    data class Stamp(val identity: FileIdentity, val size: Long, val modified: FileTime, val changed: FileTime)

    interface ReadableFile : Closeable {
        val input: InputStream
        fun stamp(): Stamp?
    }

    data class Match(val id: String, val name: String)
    data class Group(val size: Long, val files: List<Match>)
    data class Result(val groups: List<Group>, val skipped: Int, val overBudget: Int, val aliases: Int)
    data class Limits(
        val records: Int = MAX_RECORDS,
        val bytes: Long = MAX_READ_BYTES,
        val nanos: Long = TIMEOUT_MILLIS * 1_000_000,
    )

    private class OutOfTime : RuntimeException()
    private data class ReadResult<T>(val candidate: Candidate<T>, val stamp: Stamp)

    /** The opener only accepts already authorized regular local files. Nothing here walks storage. */
    fun <T> scan(
        records: List<Candidate<T>>,
        open: (T) -> ReadableFile?,
        checkActive: () -> Unit,
        limits: Limits = Limits(),
        now: () -> Long = System::nanoTime,
    ): Result {
        require(limits.records in 1..MAX_RECORDS && limits.bytes in 1..MAX_READ_BYTES &&
            limits.nanos in 1..TIMEOUT_MILLIS * 1_000_000)
        val started = now()
        fun checkpoint() {
            checkActive()
            if (now() - started >= limits.nanos) throw OutOfTime()
        }
        var remainingBytes = limits.bytes
        var skipped = 0
        var aliases = 0
        var overBudget = (records.size - limits.records).coerceAtLeast(0)
        fun <R> inspect(reference: T, read: (ReadableFile) -> R?): R? {
            return try {
                checkpoint()
                val file = open(reference)
                if (file == null) {
                    checkpoint()
                    skipped++
                    return null
                }
                file.use {
                    checkpoint()
                    read(it)
                }
            } catch (_: OutOfTime) {
                overBudget++
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (interrupted: InterruptedException) {
                throw interrupted
            } catch (_: Exception) {
                checkActive()
                if (now() - started >= limits.nanos) overBudget++ else skipped++
                null
            }
        }
        val ids = hashSetOf<String>()
        val sizeBuckets = records.asSequence().take(limits.records).filter {
            checkActive()
            when {
                it.id.isBlank() || it.knownBytes == null || it.knownBytes <= 0L -> { skipped++; false }
                !ids.add(it.id) -> { aliases++; false }
                else -> true
            }
        }.groupBy { checkNotNull(it.knownBytes) }
        val buffer = ByteArray(64 * 1024)
        val identities = hashSetOf<FileIdentity>()
        val groups = mutableListOf<Group>()
        for ((size, files) in sizeBuckets) {
            if (files.size < 2) continue
            val byHash = linkedMapOf<String, MutableList<ReadResult<T>>>()
            for (candidate in files) {
                if (size > remainingBytes) {
                    overBudget++
                    continue
                }
                val hashed = inspect(candidate.reference) { file ->
                    val before = file.stamp()
                    if (before == null || before.size != size || before.identity.inode == 0L) {
                        skipped++
                        return@inspect null
                    }
                    if (before.identity in identities) {
                        aliases++
                        return@inspect null
                    }
                    // Reserve the full expected length, including attempts that later fail.
                    remainingBytes -= size
                    val sha = hash(file.input, size, buffer, ::checkpoint)
                    val after = file.stamp()
                    checkpoint()
                    if (sha != null && before == after) sha to before
                    else { skipped++; null }
                } ?: continue
                val (sha, stamp) = hashed
                identities += stamp.identity
                byHash.getOrPut(sha) { mutableListOf() }.add(ReadResult(candidate, stamp))
            }
            for (matches in byHash.values) {
                if (matches.size < 2) continue
                val current = matches.mapNotNull { (candidate, stamp) ->
                    inspect(candidate.reference) { file ->
                        val latest = file.stamp()
                        checkpoint()
                        if (latest == stamp) Match(candidate.id, candidate.name) else { skipped++; null }
                    }
                }
                if (current.size >= 2) groups.add(Group(size, current))
            }
        }
        checkActive()
        return Result(groups, skipped, overBudget, aliases)
    }

    private fun hash(input: InputStream, size: Long, buffer: ByteArray, checkpoint: () -> Unit): String? {
        val sha = MessageDigest.getInstance("SHA-256")
        var remaining = size
        while (remaining > 0) {
            checkpoint()
            val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (count <= 0) return null
            sha.update(buffer, 0, count)
            remaining -= count
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }
}
