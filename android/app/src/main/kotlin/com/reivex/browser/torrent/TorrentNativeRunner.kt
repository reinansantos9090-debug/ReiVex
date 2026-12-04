package com.reivex.browser.torrent

import com.frostwire.jlibtorrent.AddTorrentParams
import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.SessionParams
import com.frostwire.jlibtorrent.SettingsPack
import com.frostwire.jlibtorrent.TorrentFlags
import com.frostwire.jlibtorrent.TorrentHandle
import com.frostwire.jlibtorrent.TorrentInfo
import com.frostwire.jlibtorrent.swig.error_code
import com.frostwire.jlibtorrent.swig.file_storage
import com.frostwire.jlibtorrent.swig.settings_pack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
            val pendingMagnet = if (magnet != null && !metadataCache.isFile) {
                fetchMagnetMetadata(session, magnet, staging)
            } else null
            val info = if (pendingMagnet != null) {
                pendingMagnet.torrentFile() ?: throw IOException("Metadados do torrent indisponíveis.")
            } else {
                val bytes = (if (magnet == null) source else metadataCache).readBytes()
                if (bytes.size !in 1..MAX_TORRENT_METADATA_BYTES) throw IOException("Arquivo .torrent fora do limite.")
                TorrentInfo(bytes)
            }
            if (!info.isValid || info.numFiles() !in 1..2048 || info.totalSize() !in 1..MAX_TORRENT_BYTES ||
                info.trackers().any { !torrentTrackerAllowed(it.url()) }) throw IOException("Torrent incompatível.")
            if (magnet != null) {
                val hash = if (magnet.identity.algorithm == "btih") info.infoHashV1()?.toHex() else info.infoHashV2()?.toHex()
                if (!magnet.identity.hex.equals(hash, true)) throw IOException("O identificador do torrent não confere.")
            }
            // Use actual peers, not extra URLs embedded as HTTP web seeds.
            info.setWebSeeds(emptyList())
            val storage = info.files()
            val exported = (0 until info.numFiles()).mapNotNull { i ->
                val flags = storage.fileFlags(i)
                // The virtual padding in a v2 torrent can appear under the name
                // of a real single-file payload. Libtorrent never writes it to disk.
                if (flags.and_(file_storage.flag_pad_file).nonZero()) null
                else TorrentMember(storage.filePath(i), storage.fileSize(i), flags.and_(file_storage.flag_symlink).nonZero())
            }
            require(torrentFilePlanIsSafe(exported)) { "Arquivos do torrent inválidos." }
            val parent = staging.canonicalFile
            for (member in exported) {
                val file = File(parent,member.path).canonicalFile
                require(file.path.startsWith(parent.path + File.separator))
            }
            val job = pendingMagnet ?: run {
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
                handle?.takeIf { it.isValid } ?: throw IOException("Não foi possível iniciar o motor de torrent.")
            }
            pendingMagnet?.unsetFlags(TorrentFlags.UPLOAD_MODE.or_(TorrentFlags.STOP_WHEN_READY))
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

    private suspend fun fetchMagnetMetadata(
        session: SessionManager,
        magnet: TorrentMagnetInput,
        staging: File,
    ): TorrentHandle {
        val params = AddTorrentParams.parseMagnetUri(magnet.source).apply {
            savePath(staging.absolutePath)
            flags(flags().and_(TorrentFlags.AUTO_MANAGED.inv()).or_(TorrentFlags.PAUSED)
                .or_(TorrentFlags.UPLOAD_MODE).or_(TorrentFlags.STOP_WHEN_READY))
        }
        val error = error_code()
        val handle = try {
            val added = TorrentHandle(session.swig().add_torrent(params.swig(), error))
            if (error.value() != 0 || !added.isValid) throw IOException("Não foi possível abrir o link magnet.")
            added
        } finally {
            error.delete()
        }
        handle.resume()
        // A hybrid torrent can switch its preferred hash when metadata arrives.
        // Keep its handle so v2 piece layers can come from the peer during transfer.
        return withTimeoutOrNull(45_000) {
            var status = handle.status()
            while (!status.hasMetadata()) {
                if (status.errorCode().isError) throw IOException("Não foi possível obter os metadados.")
                delay(500)
                status = handle.status()
            }
            handle
        } ?: throw IOException("Metadados do torrent indisponíveis.")
    }
}
