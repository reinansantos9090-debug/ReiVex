package com.reivex.browser.torrent

import com.frostwire.jlibtorrent.AddTorrentParams
import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.SessionParams
import com.frostwire.jlibtorrent.SettingsPack
import com.frostwire.jlibtorrent.TorrentFlags
import com.frostwire.jlibtorrent.TorrentInfo
import com.frostwire.jlibtorrent.swig.file_storage
import com.frostwire.jlibtorrent.swig.settings_pack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal data class TorrentOptions(val maxDownloadKiB:Int=0, val maxUploadKiB:Int=64, val dht:Boolean=true)
internal data class TorrentProgress(val done:Long, val total:Long, val rate:Int)
internal data class TorrentPayload(val title:String, val files:List<TorrentMember>)

/** All calls are isolated behind the Android/ABI gate in TorrentWorker. */
internal object TorrentNativeRunner {
    suspend fun run(
        source: File,
        mode: String,
        staging: File,
        metadataCache: File,
        options: TorrentOptions,
        startSession: (SessionManager, SessionParams) -> Unit = SessionManager::start,
        onProgress: suspend (TorrentProgress) -> Unit,
    ): TorrentPayload = withContext(Dispatchers.IO) {
        check(staging.isDirectory || staging.mkdirs())
        val magnet = if (mode == "magnet") torrentMagnetInput(source.readText())
            ?: throw IOException("Link magnet inválido") else null
        val settings = SettingsPack()
            .connectionsLimit(80).activeDownloads(1)
            .downloadRateLimit(options.maxDownloadKiB * 1024)
            .uploadRateLimit(options.maxUploadKiB * 1024)
            .validateHttpsTrackers(true)
            .listenInterfaces("0.0.0.0:0,[::]:0")
        settings.setEnableDht(options.dht)
        settings.setEnableLsd(false)
        settings.setWebtorrentStunServer("")
        settings.setMaxMetadataSize(MAX_TORRENT_METADATA_BYTES)
        settings.setBoolean(settings_pack.bool_types.enable_upnp.swigValue(),false)
        settings.setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(),false)
        settings.setBoolean(settings_pack.bool_types.ssrf_mitigation.swigValue(),true)
        val session = SessionManager()
        try {
            startSession(session, SessionParams(settings))
            // jlibtorrent 2.1 starts the native session paused. Resuming only
            // the torrent cannot start hashing existing pieces or announcing.
            session.resume()
            val bytes = when {
                magnet == null -> source.readBytes()
                metadataCache.isFile -> metadataCache.readBytes()
                else -> {
                    val fetched = runInterruptible { session.fetchMagnet(magnet.source,45,staging) }
                        ?: throw IOException("Metadados do torrent indisponíveis.")
                    if (fetched.size !in 1..MAX_TORRENT_METADATA_BYTES)
                        throw IOException("Metadados do torrent fora do limite.")
                    val temp = File(metadataCache.parentFile,"metadata.partial")
                    temp.writeBytes(fetched)
                    check(temp.renameTo(metadataCache))
                    fetched
                }
            }
            if (bytes.size !in 1..MAX_TORRENT_METADATA_BYTES) throw IOException("Arquivo .torrent fora do limite.")
            val info = TorrentInfo(bytes)
            if (!info.isValid || info.numFiles() !in 1..2048 ||
                info.trackers().any { !torrentTrackerAllowed(it.url()) }) throw IOException("Torrent incompatível.")
            if (magnet != null) {
                val hash = if (magnet.identity.algorithm == "btih") info.infoHashV1()?.toHex() else info.infoHashV2()?.toHex()
                if (!magnet.identity.hex.equals(hash, true)) throw IOException("O identificador do torrent não confere.")
            }
            // Use actual peers, not extra URLs embedded as HTTP web seeds.
            info.setWebSeeds(emptyList())
            val storage = info.files()
            val all = (0 until info.numFiles()).map { i ->
                val flags=storage.fileFlags(i)
                TorrentMember(storage.filePath(i),storage.fileSize(i),flags.and_(file_storage.flag_symlink).nonZero())
            }
            require(torrentFilePlanIsSafe(all)) { "Arquivos do torrent inválidos." }
            val exported = all.filterIndexed { i,_ ->
                !storage.fileFlags(i).and_(file_storage.flag_pad_file).nonZero()
            }
            require(exported.isNotEmpty() && exported.sumOf { it.length } > 0L)
            val parent = staging.canonicalFile
            for (member in all) {
                val file = File(parent,member.path).canonicalFile
                require(file.path.startsWith(parent.path + File.separator))
            }
            val params = AddTorrentParams().apply {
                torrentInfo(info)
                if (magnet != null && magnet.trackers.isNotEmpty()) trackers(magnet.trackers)
                savePath(parent.absolutePath)
                flags(flags().and_(TorrentFlags.AUTO_MANAGED.inv()).or_(TorrentFlags.PAUSED))
            }
            session.swig().async_add_torrent(params.swig())
            var handle = session.find(info)
            var remaining = 100
            while (handle?.isValid != true && remaining-- > 0) {
                delay(100)
                handle = session.find(info)
            }
            val job = handle?.takeIf { it.isValid } ?: throw IOException("Não foi possível iniciar o motor de torrent.")
            job.resume()
            while (true) {
                currentCoroutineContext().ensureActive()
                val status = job.status()
                if (status.errorCode().isError) throw IOException("O motor não conseguiu continuar esta transferência.")
                onProgress(TorrentProgress(status.totalWantedDone(),status.totalWanted(),status.downloadRate()))
                if (status.isFinished && status.totalWanted() > 0 && status.totalWantedDone() >= status.totalWanted()) {
                    job.pause()
                    break
                }
                delay(1_000)
            }
            TorrentPayload(info.name().trim().take(120),exported)
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { session.stop() }
        }
    }
}
