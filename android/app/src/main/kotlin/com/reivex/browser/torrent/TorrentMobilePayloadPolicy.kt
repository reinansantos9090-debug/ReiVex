package com.reivex.browser.torrent

import com.reivex.browser.downloads.mobileFileSizeBlocked

/** The queue item is immutable as to identity/selection; bytes never describe unselected files. */
internal data class TorrentMobilePayloadHold(val verifiedSelectedBytes: Long?) {
    val message: String get() = if (verifiedSelectedBytes == null)
        "Tamanho do torrent não confirmado. Aguardando Wi-Fi ou Ethernet."
    else "Arquivos selecionados acima do limite nos dados móveis. Aguardando Wi-Fi ou Ethernet."
}

internal fun selectedTorrentPayloadBytes(members: List<TorrentMember>): Long =
    members.sumOf { it.length }

internal fun TorrentJob.waitForMobileTorrent(hold: TorrentMobilePayloadHold): TorrentJob =
    copy(phase = TorrentPhase.QUEUED, rate = 0, mobilePayloadHold = hold)

internal class TorrentMobilePayloadDeferred(val hold: TorrentMobilePayloadHold) : Exception()

/**
 * Per-worker guard. Refresh saved policy occasionally, but use current network capabilities
 * on every native tick when a supported cap could block this payload.
 */
internal class TorrentMobilePayloadPolicy(
    private val readLimit: suspend () -> Long,
    private val networkIsRestricted: () -> Boolean,
    private val elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private var lastRead: Long? = null
    private var limit = 0L

    suspend fun holdFor(verifiedSelectedBytes: Long?, refresh: Boolean = false): TorrentMobilePayloadHold? {
        val now = elapsedMillis()
        val previous = lastRead
        if (refresh || previous == null || now - previous !in 0 until 3_000L) {
            limit = readLimit()
            lastRead = now
        }
        return if (limit > 0L && (verifiedSelectedBytes == null || verifiedSelectedBytes > limit) &&
            mobileFileSizeBlocked(limit, networkIsRestricted(), verifiedSelectedBytes))
            TorrentMobilePayloadHold(verifiedSelectedBytes)
        else null
    }
}

/** A nonresponsive magnet is distinct from malformed or mismatched metadata. */
internal class TorrentMetadataNotAvailable : java.io.IOException("Metadados do torrent indisponíveis.")
