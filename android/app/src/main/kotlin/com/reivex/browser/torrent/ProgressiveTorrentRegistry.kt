package com.reivex.browser.torrent

import android.content.Context
import android.net.Uri
import com.reivex.browser.downloads.ProgressiveByteReader
import com.reivex.browser.downloads.ProgressiveByteRange
import com.reivex.browser.downloads.ProgressiveDownloadSession
import com.reivex.browser.downloads.ProgressiveMediaHandle
import com.reivex.browser.downloads.ProgressiveMediaKey
import com.reivex.browser.downloads.ProgressiveObservedState
import com.reivex.browser.downloads.ProgressiveMediaSnapshot
import com.reivex.browser.downloads.assessAvailablePrefix
import com.reivex.browser.downloads.isProgressiveMediaName
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.io.FileInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Stable local player handles for verified members of an active torrent. */
internal object ProgressiveTorrentRegistry {
    private val sessions = ConcurrentHashMap<ProgressiveMediaKey, ProgressiveDownloadSession>()
    private val generations = ConcurrentHashMap<String, AtomicLong>()
    private val memberCatalog = ConcurrentHashMap<String, ConcurrentHashMap<Int, TorrentMember>>()
    private val exported = ConcurrentHashMap<ProgressiveMediaKey, Uri>()
    private val pieceLengths = ConcurrentHashMap<String, Long>()

    fun handle(context: Context, torrentId: String, member: TorrentMember): ProgressiveMediaHandle {
        require(member.length > 0L && !member.symbolicLink && member.index >= 0 && isProgressiveMediaName(member.path))
        val key = ProgressiveMediaKey(torrentId, member.index.toLong())
        val app = context.applicationContext
        val dir = TorrentQueue.get(app).progressiveStagingDirectory(torrentId)
        runCatching {
            val manifest = org.json.JSONArray(File(dir, "files").readText())
            (0 until manifest.length()).asSequence().mapNotNull(manifest::optJSONObject)
                .firstOrNull { it.optInt("index", -1) == member.index }
                ?.optString("exportUri")?.takeIf(String::isNotBlank)?.let(Uri::parse)
                ?.let { exported[ProgressiveMediaKey(torrentId, member.index.toLong())] = it }
        }
        registerMembers(app, torrentId, dir, listOf(member), pieceLengths[torrentId] ?: 0L)
        val job = TorrentQueue.get(app).jobs.value.firstOrNull { it.id == torrentId }
        if (job?.phase in setOf(TorrentPhase.READY, TorrentPhase.SAVED)) {
            sessions[ProgressiveMediaKey(torrentId, member.index.toLong())]
                ?.replaceVerifiedRanges(listOf(ProgressiveByteRange(0L, member.length)), member.length)
        }
        return ProgressiveMediaHandle(key, mediaUri(context, key))
    }

    /** Simple video-member list from the already validated torrent manifest. */
    fun files(context: Context, torrentId: String, members: Iterable<TorrentMember>): List<ProgressiveMediaHandle> =
        members.asSequence().filter { it.length > 0L && !it.symbolicLink && isProgressiveMediaName(it.path) }
            .map { handle(context, torrentId, it) }.toList()

    data class CatalogFile(
        val name: String,
        val length: Long,
        val index: Int,
        val handle: ProgressiveMediaHandle,
        val state: String,
        val committedBytes: Long,
        val contiguousBytes: Long,
        val availableRanges: List<com.reivex.browser.downloads.ProgressiveByteRange>,
    )

    fun catalog(context: Context, jobs: Iterable<TorrentJob>): List<CatalogFile> = jobs.flatMap { job ->
        val rows = readMembers(context, job)
        rows.filter { it.length > 0L && !it.symbolicLink && isProgressiveMediaName(it.path) }.map { member ->
            val handle = handle(context, job.id, member)
            val snapshot = snapshot(context, handle)
            CatalogFile(member.path, member.length, member.index, handle,
                snapshot?.transferState ?: job.phase.name, snapshot?.committedBytes ?: 0L,
                snapshot?.contiguousBytes ?: 0L, snapshot?.availableRanges.orEmpty())
        }
    }

    /** Read-only catalog for the host that has queue jobs but no native TorrentMember objects. */
    fun files(context: Context, jobs: Iterable<TorrentJob>): List<ProgressiveMediaHandle> = jobs.flatMap { job ->
        files(context, job.id, readMembers(context, job))
    }

    private fun readMembers(context: Context, job: TorrentJob): List<TorrentMember> {
        val dir = TorrentQueue.get(context.applicationContext).progressiveStagingDirectory(job.id)
        val manifest = runCatching { org.json.JSONArray(File(dir, "files").readText()) }.getOrNull()
        val rows = manifest?.let { array -> (0 until array.length()).mapNotNull { i ->
            val row = array.optJSONObject(i) ?: return@mapNotNull null
            val index = row.optInt("index", -1)
            if (index < 0) null else TorrentMember(row.optString("path"), row.optLong("length"),
                index = index, fileOffset = row.optLong("fileOffset"))
        } }?.takeIf { it.isNotEmpty() } ?: memberCatalog[job.id]?.values?.toList()?.takeIf { it.isNotEmpty() }
            ?: runCatching {
                val source = File(dir, "source")
                val mode = File(dir, "mode").takeIf(File::isFile)?.readText()
                val descriptor = when (mode) {
                    "file" -> source.readBytes()
                    "magnet" -> File(dir, "metadata").takeIf(File::isFile)?.readBytes()
                    else -> null
                }
                val all = descriptor?.let(TorrentNativeRunner::descriptorManifest)?.files.orEmpty()
                all.filter { job.selectedFiles == null || it.index in job.selectedFiles }
            }.getOrDefault(emptyList())
        return rows
    }

    fun snapshot(context: Context, handle: ProgressiveMediaHandle): ProgressiveMediaSnapshot? =
        find(context.applicationContext, handle.uri)?.snapshot()

    /** One bounded read of already verified member bytes, suitable for list readiness. */
    fun assess(context: Context, handle: ProgressiveMediaHandle): ProgressiveMediaSnapshot? =
        find(context.applicationContext, handle.uri)?.let(::assessAvailablePrefix)

    fun beginTransfer(torrentId: String): Long {
        val generation = generations.computeIfAbsent(torrentId) { AtomicLong(0L) }.incrementAndGet()
        sessions.filterKeys { it.downloadId == torrentId }.values.forEach { it.bind(generation) }
        return generation
    }

    fun registerMembers(
        context: Context,
        torrentId: String,
        staging: File,
        members: List<TorrentMember>,
        pieceLength: Long,
    ) {
        if (pieceLength > 0L) pieceLengths[torrentId] = pieceLength
        val memberMap = memberCatalog.computeIfAbsent(torrentId) { ConcurrentHashMap() }
        val generation = generations.computeIfAbsent(torrentId) { AtomicLong(0L) }.get()
        val root = File(staging, "data").canonicalFile
        for (member in members) {
            if (member.length <= 0L || member.symbolicLink || !isProgressiveMediaName(member.path)) continue
            memberMap[member.index] = member
            val key = ProgressiveMediaKey(torrentId, member.index.toLong())
            val uri = mediaUri(context, key)
            val exportedUri = exported[key]
            val session = sessions.computeIfAbsent(key) {
                ProgressiveDownloadSession(
                    key, uri,
                    refreshObserved = {
                        val job = TorrentQueue.get(context.applicationContext).jobs.value.firstOrNull { it.id == torrentId }
                        if (job == null) ProgressiveObservedState("CANCELLED", generations[torrentId]?.get() ?: -1L, member.length)
                        else ProgressiveObservedState(job.phase.name, generations[torrentId]?.get() ?: -1L, member.length)
                    },
                    readerFactory = { openMember(context.applicationContext, root, member, exported[key] ?: exportedUri) },
                )
            }
            session.bind(generation)
            session.configure(generation, member.length, rangeSafe = pieceLength > 0L)
        }
    }

    /** Rechecking blocks new reads without replacing the player's existing generation. */
    fun invalidateVerifiedForRecheck(torrentId: String) {
        sessions.forEach { (key, session) ->
            if (key.downloadId == torrentId) {
                session.currentTotal()?.let { session.replaceVerifiedRanges(emptyList(), it) }
            }
        }
    }

    fun publishVerified(torrentId: String, availability: List<TorrentFileAvailability>) {
        val generation = generations[torrentId]?.get() ?: return
        for (file in availability) {
            val key = ProgressiveMediaKey(torrentId, file.member.index.toLong())
            val session = sessions[key] ?: continue
            session.bind(generation)
            session.replaceVerifiedRanges(file.ranges, file.member.length)
        }
    }

    fun takeUrgencies(torrentId: String): List<TorrentUrgentRange> = sessions.entries.asSequence()
        .filter { it.key.downloadId == torrentId }
        .flatMap { (key, session) ->
            session.takeUrgentRequests().asSequence().map { TorrentUrgentRange(key.episodeId.toInt(), it) }
        }.toList()

    fun find(context: Context, uri: Uri): ProgressiveDownloadSession? {
        if (uri.authority != context.packageName + ".downloads" || uri.pathSegments.firstOrNull() != "torrent") return null
        val parts = uri.pathSegments
        val id = parts.getOrNull(1)?.takeIf { it.matches(Regex("[a-f0-9-]{36}")) } ?: return null
        val index = parts.getOrNull(2)?.toLongOrNull()?.takeIf { it >= 0L } ?: return null
        return sessions[ProgressiveMediaKey(id, index)]
    }

    fun removeTorrent(torrentId: String) {
        sessions.keys.removeIf { it.downloadId == torrentId }
        generations.remove(torrentId)
        memberCatalog.remove(torrentId)
        pieceLengths.remove(torrentId)
        exported.keys.removeIf { it.downloadId == torrentId }
    }

    fun publishExportedMembers(context: Context, torrentId: String, values: List<Pair<Int, Uri>>) {
        for ((index, uri) in values) {
            val key = ProgressiveMediaKey(torrentId, index.toLong())
            exported[key] = uri
            sessions[key]?.wakeWaiters()
        }
    }

    private fun mediaUri(context: Context, key: ProgressiveMediaKey): Uri = Uri.parse(
        "content://${context.packageName}.downloads/torrent/${key.downloadId}/${key.episodeId}",
    )

    private fun openMember(context: Context, root: File, member: TorrentMember, exportedUri: Uri?): ProgressiveByteReader {
        if (exportedUri != null) {
            val descriptor = context.contentResolver.openFileDescriptor(exportedUri, "r")
                ?: throw java.io.IOException("Torrent export is not readable")
            val input = FileInputStream(descriptor.fileDescriptor)
            return object : ProgressiveByteReader {
                override fun readAt(position: Long, bytes: ByteArray, offset: Int, length: Int): Int =
                    input.channel.read(ByteBuffer.wrap(bytes, offset, length), position)
                override fun close() { runCatching { input.close() }; descriptor.close() }
            }
        }
        val file = File(root, member.path).canonicalFile
        if (!file.path.startsWith(root.path + File.separator) || !file.isFile)
            throw java.io.IOException("Torrent member is not readable yet")
        val random = RandomAccessFile(file, "r")
        return object : ProgressiveByteReader {
            override fun readAt(position: Long, bytes: ByteArray, offset: Int, length: Int): Int {
                require(position >= 0L && offset >= 0 && length >= 0 && offset <= bytes.size - length)
                return random.channel.read(ByteBuffer.wrap(bytes, offset, length), position)
            }

            override fun close() { random.close() }
        }
    }
}
