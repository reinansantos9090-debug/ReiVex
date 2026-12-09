package com.reivex.browser.torrent

import com.reivex.browser.downloads.isProgressiveMediaName
import com.frostwire.jlibtorrent.AddTorrentParams
import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.SessionParams
import com.frostwire.jlibtorrent.AnnounceEntry
import com.frostwire.jlibtorrent.TorrentFlags
import com.frostwire.jlibtorrent.TorrentHandle
import com.frostwire.jlibtorrent.Priority
import com.frostwire.jlibtorrent.TorrentInfo
import com.frostwire.jlibtorrent.TorrentStatus
import com.frostwire.jlibtorrent.Entry
import com.frostwire.jlibtorrent.swig.entry
import com.frostwire.jlibtorrent.swig.error_code
import com.frostwire.jlibtorrent.swig.file_storage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException

internal data class TorrentProgress(val done:Long, val total:Long, val rate:Int)
internal data class TorrentSeedProgress(val bytes: Long, val millis: Long, val rate: Int)
internal data class TorrentPayload(val title:String, val files:List<TorrentMember>)
internal data class TorrentManifest(
    val title: String,
    val files: List<TorrentMember>,
    val identities: Set<TorrentIdentity>,
    val descriptorRevision: String,
    val verifiedV1PreviewDescriptor: ByteArray? = null,
    val previewDiagnosis: TorrentMetadataDiagnosis? = null,
)
internal data class TorrentTrackerMetadata(
    val identities: Set<TorrentIdentity>,
    val isPrivate: Boolean,
    val trackers: List<String>,
)

internal object TorrentNativeRunner {
    /** Parse the bounded descriptor locally, without creating a session. */
    fun descriptorIdentities(bytes: ByteArray): Set<TorrentIdentity> {
        val info = readTorrentInfo(bytes)
        try {
            validatedFiles(info)
            return torrentIdentities(info)
        } finally {
            info.swigParams().delete()
        }
    }

    /** Read safe file metadata locally so the user can choose files before any peer connection starts. */
    fun descriptorManifest(bytes: ByteArray): TorrentManifest {
        val info = readTorrentInfo(bytes)
        try {
            return TorrentManifest(info.name().trim().take(120).ifBlank { "Torrent" }, validatedFiles(info),
                torrentIdentities(info), torrentDescriptorRevision(bytes))
        } finally {
            info.swigParams().delete()
        }
    }

    /**
     * Copy only the info dictionary of already verified public v1 metadata. Do not
     * mutate the live handle or carry trackers, web seeds, bootstrap nodes or comments.
     * BEP 9 does not deliver the outer v2 piece layers.
     */
    internal fun verifiedV1PreviewDescriptor(
        info: TorrentInfo,
        identities: Set<TorrentIdentity>,
        files: List<TorrentMember>,
    ): ByteArray? {
        if (info.isPrivate || identities.size != 1 || identities.single().algorithm != "btih") return null
        return try {
            val original = info.toEntry().swig()
            try {
                val clean = entry(entry.data_type.dictionary_t)
                try {
                    val section = original.get("info")
                    try {
                        clean.set("info", section)
                        Entry(clean).bencode().takeIf { it.size in 1..MAX_TORRENT_METADATA_BYTES }?.also { bytes ->
                            val decoded = descriptorManifest(bytes)
                            check(decoded.identities == identities && decoded.files == files)
                        }
                    } finally { section.delete() }
                } finally { clean.delete() }
            } finally { original.delete() }
        } catch (failure: kotlinx.coroutines.CancellationException) {
            throw failure
        } catch (_: Exception) {
            null // Retaining a valid preview must not depend on serialization.
        }
    }

    /** Privacy and embedded tracker metadata from the verified local .torrent info dictionary. */
    fun descriptorTrackerMetadata(bytes: ByteArray): TorrentTrackerMetadata {
        val info = readTorrentInfo(bytes)
        try {
            validatedFiles(info)
            return TorrentTrackerMetadata(torrentIdentities(info), info.isPrivate,
                info.trackers().map { it.url() }.distinct())
        } finally {
            info.swigParams().delete()
        }
    }

    /** Parses local metadata only. Never creates or resumes a native network session. */
    @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.O)
    suspend fun verifyLocalV1(
        bytes: ByteArray,
        expected: Set<TorrentIdentity>,
        selectedFiles: Set<Int>?,
        staging: File,
        onProgress: suspend (Int, Int) -> Unit,
    ): TorrentLocalReport {
        val info = readTorrentInfo(bytes)
        try {
            val members = validatedFiles(info)
            val identities = torrentIdentities(info)
            TorrentLocalIntegrity.requireIdentity(expected, identities)
            if (identities.none { it.algorithm == "btih" })
                throw TorrentLocalCheckUnavailable("Esta verificação é apenas para peças v1. O torrent é v2.")
            val byIndex = members.associateBy { it.index }
            if (selectedFiles != null &&
                (!byIndex.keys.containsAll(selectedFiles) || selectedFiles.none { (byIndex[it]?.length ?: 0L) > 0L })
            ) throw TorrentLocalCheckUnavailable("A seleção de arquivos não corresponde aos metadados deste torrent.")
            val storage = info.files()
            val parts = (0 until info.numFiles()).map { index ->
                if (storage.padFileAt(index)) TorrentLocalPart(null, storage.fileOffset(index), storage.fileSize(index))
                else {
                    val member = byIndex.getValue(index)
                    TorrentLocalPart(member.path, member.fileOffset, member.length,
                        selected = selectedFiles == null || member.index in selectedFiles)
                }
            }
            return TorrentLocalIntegrity.verify(staging.toPath(), parts, info.totalSize(), info.pieceLength(),
                info.numPieces(), hashAt = { index ->
                    val hash = info.hashForPiece(index)
                    try { hash.toHex() } finally { hash.swig().delete() }
                }, onProgress = onProgress)
        } finally {
            info.swigParams().delete()
        }
    }

    /**
     * Connect only to obtain BEP 9 metadata. Never clear UPLOAD_MODE / STOP_WHEN_READY
     * in this session, and do not turn potentially incomplete v2 metadata into a descriptor.
     */
    suspend fun inspectMagnet(
        magnet: TorrentMagnetInput,
        staging: File,
        options: TorrentOptions,
        startSession: (SessionManager, SessionParams) -> Unit = SessionManager::start,
        onPoll: suspend () -> Unit = {},
        latency: TorrentMetadataLatency? = null,
        pool: TorrentSessionPool = TorrentSessionPool(),
    ): TorrentManifest = withContext(Dispatchers.IO) {
        require(staging.isDirectory)
        val connectionLimit = options.magnetPreviewConnectionLimit()
        val limited = options.copy(
            globalConnections = connectionLimit,
            perTorrentConnections = connectionLimit,
            incoming = false, randomPort = true, upnp = false, natPmp = false, lsd = false,
        )
        onPoll()
        latency?.beginSession()
        val wakeup = TorrentMetadataWakeup()
        val listener = TorrentMetadataAlerts(latency ?: TorrentMetadataLatency(), wakeup)
        val session = try {
            pool.acquire(limited) { manager, params ->
                // Register before start so the initial socket events can be captured.
                manager.addListener(listener)
                // The isolated preview can race already-provided trackers. The normal
                // download/seed pool still follows the original tracker-tier policy.
                configureMagnetPreviewTrackerRace(params.getSettings(), magnet, limited)
                startSession(manager, params)
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: TorrentProxyUnavailable) {
            throw TorrentMetadataPreflightFailure(TORRENT_PROXY_BLOCKED)
        } catch (error: LinkageError) {
            latency?.observe(TorrentMetadataSignal.JNI_ERROR)
            throw error
        } catch (error: Exception) {
            latency?.observe(TorrentMetadataSignal.SESSION_START_ERROR)
            throw error
        }
        latency?.sessionReady()
        var added: TorrentHandle? = null
        try {
            val handle = fetchMagnetMetadata(
                session, magnet, staging, onPoll, latency,
                awaitDhtStartup = limited.waitForDhtBeforeTrackerlessPreview(magnet),
                wakeup = wakeup,
            ) { added = it }
            latency?.metadataReceived()
            val info = handle.torrentFile() ?: throw IOException("Metadados do torrent indisponíveis.")
            try {
                val files = validatedFiles(info)
                val identities = torrentIdentities(info)
                if (!identities.containsAll(magnet.identities))
                    throw IOException("O identificador do torrent não confere.")
                latency?.metadataVerified()
                val revision = torrentMagnetRevision(identities, files)
                val descriptor = verifiedV1PreviewDescriptor(info, identities, files)
                TorrentManifest(info.name().filterNot(Char::isISOControl).trim().take(120).ifBlank { "Torrent" },
                    files, identities, revision, descriptor)
            } finally {
                info.swigParams().delete()
            }
        } catch (error: LinkageError) {
            latency?.observe(TorrentMetadataSignal.JNI_ERROR)
            throw error
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                latency?.cleanupStarted()
                try { added?.let { session.remove(it) } } finally {
                    try {
                        pool.release(session)
                        latency?.cleanupCompleted()
                    } finally {
                        session.removeListener(listener)
                    }
                }
            }
        }
    }

    suspend fun run(
        source: File,
        mode: String,
        staging: File,
        metadataCache: File,
        options: TorrentOptions,
        selectedFiles: Set<Int>? = null,
        highPriorityFiles: Set<Int> = emptySet(),
        expectedMagnetRevision: String? = null,
        userTrackerOverrideId: String? = null,
        userTrackerOverrides: List<String> = emptyList(),
        userTrackerOverridesFor: suspend (Set<TorrentIdentity>) -> List<String> = { emptyList() },
        startSession: (SessionManager, SessionParams) -> Unit = SessionManager::start,
        onMetadata: suspend (Set<TorrentIdentity>) -> Unit = {},
        pool: TorrentSessionPool = TorrentSessionPool(),
        seed: (suspend (TorrentSeedProgress) -> Int?)? = null,
        onMembers: suspend (List<TorrentMember>, Long) -> Unit = { _, _ -> },
        onVerifiedFileRanges: suspend (List<TorrentFileAvailability>) -> Unit = {},
        urgentRanges: () -> List<TorrentUrgentRange> = { emptyList() },
        onPeerTick: (TorrentHandle, Int, TorrentStatus) -> Unit = { _, _, _ -> },
        pieceInspection: TorrentPieceInspection.Target? = null,
        commandInbox: TorrentEngineCommandInbox? = null,
        commandLease: TorrentEngineCommandInbox.Lease? = null,
        mayRunCommand: (TorrentEngineCommand) -> Boolean = { false },
        beforeRecheck: () -> Unit = {},
        checkSelectedPayload: suspend (Long, Boolean) -> Unit = { _, _ -> },
        onProgress: suspend (TorrentProgress) -> Unit,
    ): TorrentPayload = withContext(Dispatchers.IO) {
        check(staging.isDirectory || staging.mkdirs())
        val magnet = if (mode == "magnet") torrentMagnetInput(source.readText())
            ?: throw IOException("Link magnet inválido") else null
        if (magnet != null &&
            ((selectedFiles == null) != (expectedMagnetRevision == null) ||
                (expectedMagnetRevision != null && !isTorrentMagnetRevision(expectedMagnetRevision)))
        ) throw TorrentMagnetSelectionChanged()
        val session = pool.acquire(options, startSession)
        val commands = if (commandInbox != null && commandLease != null)
            TorrentNativeCommands(session, commandInbox, commandLease) else null
        var added: TorrentHandle? = null
        var ownedDescriptor: TorrentInfo? = null
        try {
            val pendingMagnet = if (magnet != null && !metadataCache.isFile) {
                fetchMagnetMetadata(session, magnet, staging) { added = it }
            } else null
            val info = if (pendingMagnet != null) {
                pendingMagnet.torrentFile() ?: throw IOException("Metadados do torrent indisponíveis.")
            } else {
                readTorrentInfo((if (magnet == null) source else metadataCache).readBytes()).also { ownedDescriptor = it }
            }
            val allFiles = validatedFiles(info)
            val pieceLength = info.pieceLength().toLong()
            val identities = torrentIdentities(info)
            if (magnet != null && !identities.containsAll(magnet.identities))
                throw IOException("O identificador do torrent não confere.")
            if (magnet != null && selectedFiles != null)
                verifyTorrentMagnetSelection(magnet, identities, allFiles, expectedMagnetRevision)
            val exported = selectTorrentMembers(allFiles, selectedFiles)
            val selectedPayloadBytes = if (seed == null) selectedTorrentPayloadBytes(exported) else null
            // A pending magnet still has UPLOAD_MODE and STOP_WHEN_READY; never publish
            // members or enable payload requests until the verified selection fits.
            if (selectedPayloadBytes != null) checkSelectedPayload(selectedPayloadBytes, true)
            // Use actual peers, not extra URLs embedded as HTTP web seeds.
            info.setWebSeeds(emptyList())
            val parent = staging.canonicalFile
            for (member in exported) {
                val file = File(parent,member.path).canonicalFile
                require(file.path.startsWith(parent.path + File.separator))
            }
            onMetadata(identities)
            val job = pendingMagnet ?: run {
                val params = AddTorrentParams().apply {
                    torrentInfo(info)
                    if (magnet != null && magnet.trackers.isNotEmpty()) trackers(magnet.trackers)
                    savePath(parent.absolutePath)
                    val initial = flags().and_(TorrentFlags.AUTO_MANAGED.inv()).or_(TorrentFlags.PAUSED)
                        .or_(TorrentFlags.DUPLICATE_IS_ERROR).or_(TorrentFlags.APPLY_IP_FILTER)
                    flags(if (seed != null) initial.or_(TorrentFlags.UPLOAD_MODE) else initial)
                }
                addHandle(session, params).also { added = it }
            }
            if (options.usesSequentialTransfer(seed != null)) job.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
            if (selectedFiles != null) {
                // Skip unselected files before resume. Pieces shared with a selected file can still be fetched,
                // but unselected files are never included in the returned/exported manifest.
                val priorities = nativeTorrentFilePriorities(info.numFiles(), allFiles, selectedFiles, highPriorityFiles)
                job.prioritizeFiles(priorities)
                if (magnet != null) {
                    val applied = withTimeoutOrNull(5_000L) {
                        while (true) {
                            val current = job.filePriorities()
                            if (allFiles.all { current.getOrNull(it.index) == priorities[it.index] }) break
                            delay(50)
                        }
                        true
                    } ?: false
                    if (!applied) throw IOException("Não foi possível aplicar a seleção de arquivos do torrent.")
                }
            }
            if (info.isPrivate) job.setFlags(TorrentFlags.DISABLE_DHT.or_(TorrentFlags.DISABLE_LSD))
            else {
                val verifiedOverrideList = if (userTrackerOverrideId == null && userTrackerOverrides.isEmpty())
                    userTrackerOverridesFor(identities) else TorrentTrackerOverrides.verifiedOverrides(
                    identities, userTrackerOverrideId, userTrackerOverrides,
                )
                val additions = TorrentTrackerOverrides.additionalTrackers(
                    TorrentPrivacy.PUBLIC,
                    job.trackers().map { it.url() },
                    options.defaultTrackers,
                    verifiedOverrideList,
                )
                additions.forEach { job.addTracker(AnnounceEntry(it)) }
            }
            job.swig().set_max_connections(options.effectivePerTorrentConnections)
            job.swig().set_max_uploads(options.uploadSlots)
            job.setUploadLimit(if (seed == null) options.maxUploadKiB * 1024 else 1)
            onMembers(exported, pieceLength)
            if (selectedPayloadBytes != null) checkSelectedPayload(selectedPayloadBytes, true)
            // No suspension between permission check and enabling requests.
            pendingMagnet?.unsetFlags(if (seed == null) TorrentFlags.UPLOAD_MODE.or_(TorrentFlags.STOP_WHEN_READY)
                else TorrentFlags.STOP_WHEN_READY)
            job.resume()
            val checkStarted = System.nanoTime()
            val deadlinePieces = hashSetOf<Int>()
            val trackProgressiveMedia = seed == null && exported.any { isProgressiveMediaName(it.path) }
            val pieceCount = info.numPieces()
            while (true) {
                currentCoroutineContext().ensureActive()
                if (selectedPayloadBytes != null) checkSelectedPayload(selectedPayloadBytes, false)
                commands?.tick(job, mayRunCommand, beforeRecheck)
                if (commands?.waitingForRecheck == true) {
                    val status = job.status(true)
                    if (status.errorCode().isError) throw IOException("O motor não conseguiu verificar este torrent.")
                    if (!commands.recheckCompleted(status)) {
                        // A cached native snapshot must not republish formerly verified ranges.
                        delay(1_000)
                        continue
                    }
                    deadlinePieces.clear()
                    onMembers(exported, pieceLength)
                }
                val sample = if (seed == null) pieceInspection?.claim(pieceCount) else null
                val finished = withTickStatus(job, trackProgressiveMedia, sample) { status ->
                    if (status.errorCode().isError) throw IOException("O motor não conseguiu continuar esta transferência.")
                    if (trackProgressiveMedia && pieceLength > 0L) {
                        val verifiedPieces = status.pieces()
                        try {
                            val availability = exported.asSequence().filter {
                                it.length > 0L && !it.symbolicLink && isProgressiveMediaName(it.path)
                            }
                                .map { member ->
                                    TorrentFileAvailability(member, ProgressiveTorrentMapping.verifiedRanges(
                                        member, pieceLength, pieceCount, verifiedPieces::getBit,
                                    ))
                                }.toList()
                            onVerifiedFileRanges(availability)
                            for (request in urgentRanges()) {
                                val member = exported.firstOrNull { it.index == request.fileIndex } ?: continue
                                val pieces = ProgressiveTorrentMapping.piecesFor(member, request.range, pieceLength, pieceCount)
                                for (piece in pieces) {
                                    if (piece >= 0 && piece < pieceCount && !verifiedPieces.getBit(piece) && deadlinePieces.add(piece)) {
                                        // A zero deadline asks libtorrent for the missing piece promptly;
                                        // bytes still become readable only after libtorrent verifies it.
                                        job.setPieceDeadline(piece, 0)
                                    }
                                }
                            }
                        } finally {
                            verifiedPieces.swig().delete()
                        }
                    }
                    if (seed == null) onPeerTick(job, pieceCount, status)
                    onProgress(TorrentProgress(status.totalWantedDone(),status.totalWanted(),status.downloadRate()))
                    status.isFinished && status.totalWanted() > 0 && status.totalWantedDone() >= status.totalWanted()
                }
                if (finished) break
                if (seed != null && System.nanoTime() - checkStarted >= 120_000_000_000L)
                    throw IOException("Não foi possível confirmar os dados completos para semear.")
                delay(1_000)
            }
            val payload = TorrentPayload(info.name().trim().take(120), exported)
            if (seed == null && magnet != null && !metadataCache.isFile) {
                // v2 piece layers are only available once a magnet has completed.
                runCatching {
                    job.torrentFileWithHashes()?.let { complete ->
                        try {
                            // Cache the original magnet trackers, not user defaults (they may change).
                            complete.clearTrackers()
                            magnet.trackers.forEach { complete.addTracker(it) }
                            val bytes = complete.bencode()
                            if (bytes.size in 1..MAX_TORRENT_METADATA_BYTES) {
                                val temp = File(metadataCache.parentFile, "metadata.new")
                                temp.writeBytes(bytes)
                                if (!temp.renameTo(metadataCache)) temp.delete()
                            }
                        } finally { complete.swigParams().delete() }
                    }
                }
            }
            if (seed != null) {
                val seedStarted = System.nanoTime()
                val before = job.status().totalPayloadUpload()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    commands?.tick(job, mayRunCommand, beforeRecheck)
                    val sample = pieceInspection?.claim(pieceCount)
                    val rate = withTickStatus(job, false, sample) { status ->
                        if (status.errorCode().isError || !status.isSeeding) null
                        else {
                            onPeerTick(job, pieceCount, status)
                            seed(TorrentSeedProgress((status.totalPayloadUpload() - before).coerceAtLeast(0),
                                (System.nanoTime() - seedStarted) / 1_000_000, status.uploadRate()))
                        }
                    } ?: break
                    job.setUploadLimit(rate)
                    delay(1_000)
                }
            }
            payload
        } finally {
            pieceInspection?.finish()
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                try {
                    try { commands?.clearCheck() } finally { added?.let { session.remove(it) } }
                } finally {
                    // Descriptor constructors own a bdecoded add_torrent_params.
                    // A handle's torrentFile() is session metadata, not ours to delete.
                    try { ownedDescriptor?.swigParams()?.delete() } finally { pool.release(session) }
                }
            }
        }
    }

    private inline fun <T> withTickStatus(
        handle: TorrentHandle,
        progressive: Boolean,
        sample: TorrentPieceInspection.Sample?,
        read: (TorrentStatus) -> T,
    ): T {
        if (!progressive && sample == null) return read(handle.status())
        // Upgrade this existing status read when the foreground panel requests a sample.
        val status = try {
            handle.status(TorrentHandle.QUERY_PIECES)
        } catch (failure: Exception) {
            if (progressive || failure is kotlinx.coroutines.CancellationException) throw failure
            sample?.unavailable()
            return read(handle.status())
        } catch (failure: LinkageError) {
            if (progressive) throw failure
            sample?.unavailable()
            return read(handle.status())
        }
        return try {
            sample?.capture(status)
            read(status)
        } finally {
            // status(flags) returns a fresh owned snapshot; status() may return a cached one.
            status.swig().delete()
        }
    }

    private fun readTorrentInfo(bytes: ByteArray): TorrentInfo {
        if (bytes.size !in 1..MAX_TORRENT_METADATA_BYTES) throw IOException("Arquivo .torrent fora do limite.")
        return TorrentInfo(bytes)
    }

    private fun torrentIdentities(info: TorrentInfo): Set<TorrentIdentity> = buildSet {
        val hashes = info.infoHashType()
        if (hashes.has_v1()) TorrentIdentity.parse("btih:${info.infoHashV1()?.toHex()}")?.let(::add)
        if (hashes.has_v2()) TorrentIdentity.parse("btmh:${info.infoHashV2()?.toHex()}")?.let(::add)
    }.also { require(it.isNotEmpty()) { "Torrent sem identificador válido." } }

    private fun validatedFiles(info: TorrentInfo): List<TorrentMember> {
        if (!info.isValid || info.numFiles() !in 1..2048 || info.totalSize() !in 1..MAX_TORRENT_BYTES ||
            info.trackers().any { !torrentTrackerAllowed(it.url()) }) throw IOException("Torrent incompatível.")
        val storage = info.files()
        val files = (0 until info.numFiles()).mapNotNull { i ->
            val flags = storage.fileFlags(i)
            // Virtual v2 padding is never written to disk.
            if (flags.and_(file_storage.flag_pad_file).nonZero()) null
            else TorrentMember(storage.filePath(i), storage.fileSize(i), flags.and_(file_storage.flag_symlink).nonZero(),
                i, storage.fileOffset(i))
        }
        require(torrentFilePlanIsSafe(files)) { "Arquivos do torrent inválidos." }
        return files
    }

    private fun addHandle(session: SessionManager, params: AddTorrentParams): TorrentHandle {
        val error = error_code()
        return try {
            val handle = TorrentHandle(session.swig().add_torrent(params.swig(), error))
            if (error.value() != 0 || !handle.isValid) throw IOException("Não foi possível iniciar o motor de torrent.")
            handle
        } finally {
            error.delete()
        }
    }

    private suspend fun fetchMagnetMetadata(
        session: SessionManager,
        magnet: TorrentMagnetInput,
        staging: File,
        onPoll: suspend () -> Unit = {},
        latency: TorrentMetadataLatency? = null,
        awaitDhtStartup: Boolean = false,
        wakeup: TorrentMetadataWakeup? = null,
        onAdded: (TorrentHandle) -> Unit,
    ): TorrentHandle {
        val params = AddTorrentParams.parseMagnetUri(magnet.source).apply {
            savePath(staging.absolutePath)
            flags(flags().and_(TorrentFlags.AUTO_MANAGED.inv()).or_(TorrentFlags.PAUSED).or_(TorrentFlags.DUPLICATE_IS_ERROR)
                .or_(TorrentFlags.UPLOAD_MODE).or_(TorrentFlags.STOP_WHEN_READY).or_(TorrentFlags.APPLY_IP_FILTER))
        }
        val handle = try {
            addHandle(session, params).also(onAdded)
        } catch (error: IOException) {
            latency?.observe(TorrentMetadataSignal.NATIVE_ADD_ERROR)
            throw error
        }
        // A hybrid torrent can switch its preferred hash when metadata arrives.
        // Keep its handle so v2 piece layers can come from the peer during transfer.
        return withTimeoutOrNull(45_000) {
            resumeTorrentPreview(
                awaitDhtStartup = awaitDhtStartup,
                isDhtRunning = session::isDhtRunning,
                checkAllowed = onPoll,
                wait = { delay(250) },
                onWaiting = { latency?.observe(TorrentMetadataSignal.DHT_STARTUP_WAIT) },
                resume = {
                    latency?.discoveryStarted()
                    handle.resume()
                },
            )
            var status = handle.status()
            latency?.observeConnectedPeers(status.numPeers())
            while (!status.hasMetadata()) {
                onPoll()
                if (status.errorCode().isError) {
                    latency?.observe(TorrentMetadataSignal.NATIVE_STATUS_ERROR)
                    throw IOException("Não foi possível obter os metadados.")
                }
                if (wakeup == null) delay(500) else wakeup.awaitOrPoll()
                // An alert can arrive within the wrapper's 500 ms status cache.
                // Force a fresh snapshot; the alert alone is not proof of valid metadata.
                status = handle.status(wakeup != null)
                latency?.observeConnectedPeers(status.numPeers())
            }
            onPoll()
            handle
        } ?: throw TorrentMetadataNotAvailable()
    }
}

/** Only reviewed per-descriptor indices can change a selected file's native priority. */
internal fun nativeTorrentFilePriorities(
    fileCount: Int,
    members: List<TorrentMember>,
    selected: Set<Int>,
    high: Set<Int>,
): Array<Priority> {
    require(fileCount in 1..TorrentFilePriorityPolicy.MAX_FILES)
    require(high.all { it in selected })
    val ids = members.map { it.index.toString() }
    val requested = members.map { member ->
        TorrentFilePriorityPolicy.FilePreference(member.index.toString(), when {
            member.index !in selected -> TorrentFilePriorityPolicy.Preference.SKIPPED
            member.index in high -> TorrentFilePriorityPolicy.Preference.HIGH
            else -> TorrentFilePriorityPolicy.Preference.NORMAL
        })
    }
    val assignments = requireNotNull(TorrentFilePriorityPolicy.assignments(ids, requested))
    val result = Array(fileCount) { Priority.IGNORE }
    for (assignment in assignments) {
        val index = assignment.fileId.toInt()
        require(index in result.indices && assignment.preference != null)
        result[index] = when (assignment.preference) {
            TorrentFilePriorityPolicy.Preference.HIGH -> Priority.SEVEN
            TorrentFilePriorityPolicy.Preference.NORMAL -> Priority.NORMAL
            else -> Priority.IGNORE
        }
    }
    return result
}
