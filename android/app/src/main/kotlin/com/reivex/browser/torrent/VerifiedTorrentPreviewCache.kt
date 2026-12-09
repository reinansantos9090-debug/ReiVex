package com.reivex.browser.torrent

import kotlinx.coroutines.CancellationException
import java.security.MessageDigest

/**
 * Revisit a verified public v1 preview without a new discovery session.
 * The only retained data are a canonical BTIH and the bounded info-only descriptor.
 * A caller still checks the current request, selected file and download policies.
 */
internal class VerifiedTorrentPreviewCache(
    private val inspectDescriptor: (ByteArray) -> TorrentTrackerMetadata,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val ttlMs: Long = 15 * 60 * 1_000L,
    private val entryLimit: Int = 4,
    private val byteLimit: Int = 6 * 1024 * 1024,
) {
    init {
        require(ttlMs in 1..(15 * 60 * 1_000L))
        require(entryLimit in 1..16 && byteLimit in 1..(8 * 1024 * 1024))
    }

    private class Slot(val savedAt: Long, val bytes: ByteArray)

    private val entries = LinkedHashMap<TorrentIdentity, Slot>(entryLimit + 1, 0.75f, true)
    private var storedBytes = 0
    private var privacyEpoch = 0L

    internal class Snapshot internal constructor(
        val bytes: ByteArray,
        internal val privacyEpoch: Long,
    )

    fun find(requested: Set<TorrentIdentity>, anonymous: Boolean): ByteArray? =
        readSnapshot(requested, anonymous)?.bytes

    @Synchronized
    fun readSnapshot(requested: Set<TorrentIdentity>, anonymous: Boolean): Snapshot? {
        if (anonymous) {
            clear()
            return null
        }
        expire(clockMs())
        return canonicalV1(requested)?.let(entries::get)?.let { Snapshot(it.bytes.copyOf(), privacyEpoch) }
    }

    /** Discard the parse even if anonymity was turned on and off before it completed. */
    @Synchronized
    fun isStillPublic(snapshot: Snapshot, anonymous: Boolean): Boolean {
        if (anonymous) {
            clear()
            return false
        }
        return snapshot.privacyEpoch == privacyEpoch
    }

    fun remember(
        requested: Set<TorrentIdentity>,
        verified: TorrentManifest,
        anonymous: Boolean,
    ): Boolean {
        if (anonymous) {
            clear()
            return false
        }
        val epoch = synchronized(this) { privacyEpoch }
        val identity = canonicalV1(requested) ?: return false
        if (verified.identities != setOf(identity)) return false
        val snapshot = verified.verifiedV1PreviewDescriptor
            ?.takeIf { it.size in 1..minOf(byteLimit, MAX_TORRENT_METADATA_BYTES) }
            ?.copyOf() ?: return false
        // Bind every retained byte to the single info dictionary whose raw hash is the requested BTIH.
        if (!matchesInfoOnly(snapshot, identity)) return false
        val origin = try {
            inspectDescriptor(snapshot.copyOf())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: LinkageError) {
            return false
        } catch (_: Exception) {
            return false
        }
        if (origin.isPrivate || origin.trackers.isNotEmpty() || origin.identities != setOf(identity)) return false
        return store(identity, snapshot, epoch)
    }

    @Synchronized
    fun remove(requested: Set<TorrentIdentity>) {
        canonicalV1(requested)?.let { identity ->
            storedBytes -= entries.remove(identity)?.bytes?.size ?: 0
        }
    }

    @Synchronized
    fun invalidate() = clear()

    private fun clear() {
        privacyEpoch++
        entries.clear()
        storedBytes = 0
    }

    @Synchronized
    private fun store(identity: TorrentIdentity, bytes: ByteArray, epoch: Long): Boolean {
        if (privacyEpoch != epoch) return false
        val now = clockMs()
        expire(now)
        storedBytes -= entries.remove(identity)?.bytes?.size ?: 0
        val iterator = entries.values.iterator()
        while (entries.size >= entryLimit || storedBytes + bytes.size > byteLimit) {
            storedBytes -= iterator.next().bytes.size
            iterator.remove()
        }
        entries[identity] = Slot(now, bytes)
        storedBytes += bytes.size
        return true
    }

    // Caller holds the monitor. Reads never extend a descriptor's lifetime.
    private fun expire(now: Long) {
        val iterator = entries.values.iterator()
        while (iterator.hasNext()) {
            val slot = iterator.next()
            if (now - slot.savedAt !in 0 until ttlMs) {
                storedBytes -= slot.bytes.size
                iterator.remove()
            }
        }
    }

    private fun canonicalV1(identities: Set<TorrentIdentity>): TorrentIdentity? =
        identities.singleOrNull()?.takeIf { it.algorithm == "btih" && TorrentIdentity.parse(it.storedValue()) == it }

    private fun matchesInfoOnly(bytes: ByteArray, identity: TorrentIdentity): Boolean {
        if (bytes.size < INFO_PREFIX.size + 3 || bytes[INFO_PREFIX.size] != 'd'.code.toByte() ||
            bytes[bytes.lastIndex] != 'e'.code.toByte() ||
            bytes[bytes.lastIndex - 1] != 'e'.code.toByte() ||
            INFO_PREFIX.indices.any { bytes[it] != INFO_PREFIX[it] }) return false
        val hash = MessageDigest.getInstance("SHA-1").apply {
            update(bytes, INFO_PREFIX.size, bytes.size - INFO_PREFIX.size - 1)
        }.digest()
        return hash.indices.all { i ->
            hash[i].toInt() and 0xff == (identity.hex[i * 2].digitToInt(16) * 16 + identity.hex[i * 2 + 1].digitToInt(16))
        }
    }

    private companion object {
        val INFO_PREFIX = "d4:info".encodeToByteArray()
    }
}
