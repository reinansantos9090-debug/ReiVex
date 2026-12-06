package com.reivex.browser.torrent

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import androidx.documentfile.provider.DocumentFile
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.reivex.browser.downloads.DOWNLOAD_DEFAULT_DESTINATION
import com.reivex.browser.downloads.DOWNLOAD_CHARGING_ONLY
import com.reivex.browser.downloads.ReiVexPreferences
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.StandardOpenOption
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

private val magnetPreviewLock = Mutex()

internal class TorrentDuplicateException : IOException("Este torrent já está na fila.")

internal enum class TorrentPhase { QUEUED, DOWNLOADING, PAUSED, READY, SAVED, ERROR }
internal data class TorrentJob(val id:String, val title:String, val phase:TorrentPhase, val downloaded:Long=0L,
    val total:Long=0L, val rate:Int=0, val error:String="", val identities: Set<TorrentIdentity> = emptySet(),
    val seedPending: Boolean = false, val seedBytes: Long = 0, val seedMillis: Long = 0,
    val seedingNow: Boolean = false, val uploadRate: Int = 0,
    /** Null keeps the original all-files behavior. */
    val selectedFiles: Set<Int>? = null,
    val highPriorityFiles: Set<Int> = emptySet(),
    val magnetManifestRevision: String? = null,
    val taskSeedLimits: TorrentTaskSeedLimits = TorrentTaskSeedLimits(),
    /** In-memory ownership: the old run is stopping but still owns its staged payload. */
    val seedFinishing: Boolean = false,
)

internal val TorrentJob.canEditSeedLimits: Boolean
    get() = !seedFinishing && (phase != TorrentPhase.SAVED || seedPending || seedingNow)

internal data class TorrentSeedTick(val eligible: Boolean, val waitingForSlot: Boolean, val uploadLimit: Int?)

internal val TorrentJob.canInspectLocalPieces: Boolean
    get() = (phase == TorrentPhase.PAUSED || phase == TorrentPhase.ERROR) && !seedPending && !seedingNow

internal class TorrentQueue(
    private val app: Context,
    private val scheduleSeedWork: (suspend (String) -> Unit)? = null,
    private val scheduleWork: (suspend (String) -> Unit)? = null,
) {
    private val prefs = app.getSharedPreferences("reivex.torrents",Context.MODE_PRIVATE)
    private val records = MutableStateFlow(loadJobs())
    val jobs = records.asStateFlow()
    val peerInspection = TorrentPeerInspection()
    val trackerInspection = TorrentTrackerStatusInspection()
    val pieceInspection = TorrentPieceInspection()
    private val lock = Mutex()
    private val lockTransfers = Mutex()
    private val engine = TorrentSessionPool()
    private val seedLock = Mutex()
    private val availabilityLock = Mutex()
    private val activeSeeds = linkedSetOf<String>()
    private val lockExports = Mutex()
    private val taskLocks = Array(32) { Mutex() }
    private fun taskLock(id: String) = taskLocks[id.hashCode() and 31]
    private val root get() = File(app.noBackupFilesDir,"reivex-torrents")
    private fun folder(id:String): File {
        require(id.matches(Regex("[0-9a-f-]{36}")))
        return File(root,id)
    }
    internal fun progressiveStagingDirectory(id: String): File = folder(id)
    private fun workName(id:String) = "reivex.torrent.$id"
    private fun seedWorkName(id:String) = "reivex.seed.$id"

    private fun loadJobs(): List<TorrentJob> = runCatching {
        val list=JSONArray(prefs.getString("jobs","[]"))
        (0 until minOf(list.length(),200)).mapNotNull { i ->
            val obj=list.optJSONObject(i) ?: return@mapNotNull null
            val phase=runCatching { TorrentPhase.valueOf(obj.getString("phase")) }.getOrElse { TorrentPhase.ERROR }
            val identities = obj.optJSONArray("infoHashes")?.let { hashes ->
                (0 until hashes.length()).mapNotNull { TorrentIdentity.parse(hashes.optString(it)) }.toSet()
            }.orEmpty()
            val selected = obj.optJSONArray("selectedFiles")?.let { files ->
                (0 until minOf(files.length(), 2048)).mapNotNull { files.optInt(it, -1).takeIf { index -> index >= 0 } }.toSet()
            }
            val high = obj.optJSONArray("highPriorityFiles")?.let { files ->
                (0 until minOf(files.length(), 2048)).mapNotNull { files.optInt(it, -1).takeIf { index ->
                    index >= 0 && selected?.contains(index) == true
                } }.toSet()
            }.orEmpty()
            TorrentJob(obj.getString("id"),obj.getString("title"),phase,obj.optLong("done"),obj.optLong("total"),0,
                obj.optString("error"), identities, obj.optBoolean("seedPending"),
                obj.optLong("seedBytes").coerceAtLeast(0), obj.optLong("seedMillis").coerceAtLeast(0),
                selectedFiles = selected, highPriorityFiles = high,
                magnetManifestRevision = obj.optString("magnetManifestRevision").takeUnless { obj.isNull("magnetManifestRevision") },
                taskSeedLimits = TorrentTaskSeedLimits.decode(obj.optJSONObject("taskSeedLimits")))
        }
    }.getOrDefault(emptyList())

    private fun saveJobs(next: List<TorrentJob>, durable: Boolean = false) {
        val list=JSONArray(next.map {
            JSONObject().put("id",it.id).put("title",it.title).put("phase",it.phase.name)
                .put("done",it.downloaded).put("total",it.total).put("error",it.error)
                .put("infoHashes", JSONArray(it.identities.map(TorrentIdentity::storedValue)))
                .put("seedPending", it.seedPending).put("seedBytes", it.seedBytes).put("seedMillis", it.seedMillis)
                .put("taskSeedLimits", it.taskSeedLimits.encode())
                .put("selectedFiles", it.selectedFiles?.let { selected -> JSONArray(selected.sorted()) })
                .put("magnetManifestRevision", it.magnetManifestRevision)
                .put("highPriorityFiles", it.highPriorityFiles.takeIf { high -> high.isNotEmpty() }?.let { high -> JSONArray(high.sorted()) })
        })
        val edit = prefs.edit().putString("jobs", list.toString())
        if (durable) check(edit.commit()) { "Não foi possível gravar a fila." } else edit.apply()
        records.value = next
    }

    private suspend fun change(id: String, persist: Boolean = true, transform: (TorrentJob)->TorrentJob) =
        lock.withLock {
            val next=records.value.map { if (it.id == id) transform(it) else it }
            if (persist) saveJobs(next) else records.value=next
        }

    fun readOptions(): TorrentOptions = TorrentOptions.decode(
        prefs.getString("options_v1", null),
        TorrentOptions(
            prefs.getInt("download_kib",0).coerceIn(0,65536),
            prefs.getInt("upload_kib",64).coerceIn(16,4096),
            prefs.getBoolean("dht",true),
        ),
    )

    fun saveOptions(value: TorrentOptions) {
        prefs.edit().putString("options_v1", value.encode()).apply()
    }

    /** Saving a cap changes only this row. It never starts or restarts seeding. */
    suspend fun setTaskSeedLimits(id: String, limits: TorrentTaskSeedLimits) = withContext(Dispatchers.IO) {
        lock.withLock {
            val current = records.value.firstOrNull { it.id == id }
                ?: throw IOException("Este torrent não está na fila.")
            if (current.seedFinishing) throw IOException("A semeadura deste torrent já está sendo encerrada.")
            if (!current.canEditSeedLimits) throw IOException("A semeadura deste torrent já terminou.")
            if (current.taskSeedLimits != limits) saveJobs(
                records.value.map { if (it.id == id) it.copy(taskSeedLimits = limits) else it },
                durable = true,
            )
            Unit
        }
    }

    /** Local-only tracker review. Magnet privacy stays unknown until verified metadata is cached. */
    suspend fun trackerReview(id: String): TorrentTrackerReview = withContext(Dispatchers.IO) {
        val job = records.value.firstOrNull { it.id == id } ?: throw IOException("Este torrent não está na fila.")
        val identities = if (job.identities.isNotEmpty()) job.identities else legacyIdentities(job)
        val metadata = verifiedTrackerMetadata(job, identities)
        val stableId = TorrentTrackerOverrides.stableId(metadata?.identities ?: identities)
        val overrides = trackerOverrides(stableId)
        TorrentTrackerOverrides.review(
            metadata?.identities ?: identities,
            metadata?.let { if (it.isPrivate) TorrentPrivacy.PRIVATE else TorrentPrivacy.PUBLIC }
                ?: TorrentPrivacy.UNKNOWN,
            metadata?.trackers.orEmpty(),
            if (metadata?.isPrivate == false) readOptions().defaultTrackers else emptyList(),
            overrides,
        )
    }

    /** Save a local override only after exact torrent identity and public privacy are verified. */
    suspend fun addTrackerOverride(id: String, rawUrl: String) = withContext(Dispatchers.IO) {
        check(readOptions().mayDownload) { "Ative o download de torrents nas configurações." }
        val job = records.value.firstOrNull { it.id == id } ?: throw IOException("Este torrent não está na fila.")
        val identities = if (job.identities.isNotEmpty()) job.identities else legacyIdentities(job)
        val metadata = verifiedTrackerMetadata(job, identities)
            ?: throw IOException("A privacidade deste torrent ainda não pôde ser confirmada.")
        if (metadata.isPrivate) throw IOException("Overrides não são permitidos em torrents privados.")
        val stableId = TorrentTrackerOverrides.stableId(metadata.identities)
            ?: throw IOException("Não foi possível identificar este torrent.")
        val alreadyPresent = (metadata.trackers + readOptions().defaultTrackers).toHashSet()
        val value = TorrentTrackerOverrides.validateUrl(rawUrl)
            ?: throw IOException("Informe um rastreador público sem credenciais ou parâmetros, com caminho /announce, /announce.php ou vazio.")
        synchronized(trackerOverridesLock) {
            val store = readTrackerOverrideStore()
            if (stableId !in store && store.size >= TorrentTrackerOverrides.MAX_STORED_TORRENTS) {
                throw IOException("O limite de torrents com overrides foi atingido.")
            }
            val updated = TorrentTrackerOverrides.add(store[stableId].orEmpty(), value, alreadyPresent)
                ?: throw IOException("Tracker duplicado ou limite de ${TorrentTrackerOverrides.MAX_PER_TORRENT} overrides atingido.")
            store[stableId] = updated
            check(prefs.edit().putString("tracker_overrides_v1", TorrentTrackerOverrides.encodeStore(store)).commit()) {
                "Não foi possível salvar o override do tracker."
            }
        }
    }

    /** Remove only the saved user override; embedded and global trackers are never rewritten. */
    suspend fun removeTrackerOverride(id: String, exactUrl: String) = withContext(Dispatchers.IO) {
        val job = records.value.firstOrNull { it.id == id } ?: throw IOException("Este torrent não está na fila.")
        val identities = if (job.identities.isNotEmpty()) job.identities else legacyIdentities(job)
        val metadata = verifiedTrackerMetadata(job, identities)
        val stableId = TorrentTrackerOverrides.stableId(metadata?.identities ?: identities)
            ?: throw IOException("Não foi possível identificar este torrent.")
        synchronized(trackerOverridesLock) {
            val store = readTrackerOverrideStore()
            val current = store[stableId].orEmpty()
            val updated = TorrentTrackerOverrides.remove(current, exactUrl)
            if (updated.size == current.size) return@synchronized
            if (updated.isEmpty()) store.remove(stableId) else store[stableId] = updated
            check(prefs.edit().putString("tracker_overrides_v1", TorrentTrackerOverrides.encodeStore(store)).commit()) {
                "Não foi possível remover o override do tracker."
            }
        }
    }

    private fun readTrackerOverrideStore(): MutableMap<String, List<String>> =
        TorrentTrackerOverrides.decodeStore(prefs.getString("tracker_overrides_v1", null)).toMutableMap()

    private fun trackerOverrides(stableId: String?): List<String> = synchronized(trackerOverridesLock) {
        if (stableId == null) emptyList() else readTrackerOverrideStore()[stableId].orEmpty()
    }

    private suspend fun overridesForIdentities(identities: Set<TorrentIdentity>): List<String> =
        trackerOverrides(TorrentTrackerOverrides.stableId(identities))

    private fun verifiedTrackerMetadata(
        job: TorrentJob,
        expectedIdentities: Set<TorrentIdentity>,
    ): TorrentTrackerMetadata? = runCatching {
        val dir = folder(job.id)
        val mode = File(dir, "mode").readText()
        val descriptor = when (mode) {
            "file" -> File(dir, "source")
            "magnet" -> File(dir, "metadata").takeIf { it.isFile } ?: return null
            else -> return null
        }
        if (!descriptor.isFile || descriptor.length() !in 1..MAX_TORRENT_METADATA_BYTES.toLong()) return null
        val metadata = TorrentNativeRunner.descriptorTrackerMetadata(descriptor.readBytes())
        if (expectedIdentities.isEmpty() || !metadata.identities.containsAll(expectedIdentities)) return null
        metadata
    }.getOrNull()

    suspend fun applyAvailability(previous: TorrentOptions, current: TorrentOptions) = withContext(NonCancellable + Dispatchers.IO) {
        availabilityLock.withLock { reconcileAvailability(previous, current) }
    }

    private suspend fun reconcileAvailability(previous: TorrentOptions, current: TorrentOptions) {
        val manager = WorkManager.getInstance(app)
        if (previous.mayDownload && !current.mayDownload) {
            for (job in records.value) if (job.phase in setOf(TorrentPhase.DOWNLOADING, TorrentPhase.QUEUED)) {
                manager.cancelUniqueWork(workName(job.id)).result.get()
            }
        } else if (!previous.mayDownload && current.mayDownload) {
            for (job in records.value) if (job.phase in setOf(TorrentPhase.DOWNLOADING, TorrentPhase.QUEUED)) {
                scheduleOrMarkError(job.id)
            }
        }
        if (previous.enabled && previous.seeding && (!current.enabled || !current.seeding)) {
            for (job in records.value) if (job.seedPending) stopSeed(job.id)
        }
        if (previous.watchTree != current.watchTree || previous.mayWatch != current.mayWatch) {
            TorrentWatchWorker.sync(app, current)
        }
    }

    private fun checkAdding() = check(readOptions().mayDownload) { "O download de torrents está desativado." }

    /** Explicit, cancellable lookup for a user who has confirmed a P2P metadata connection. */
    suspend fun inspectMagnet(raw: String): TorrentManifest = withContext(Dispatchers.IO) {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        checkAdding()
        val input = requireNotNull(torrentMagnetInput(raw)) { "Link magnet inválido." }
        if (!magnetPreviewLock.tryLock()) throw IOException("Já há uma busca de arquivos de torrent em andamento.")
        var temporary: File? = null
        try {
            val policy = ReiVexPreferences(app)
            suspend fun requireAllowedNetwork() {
                checkAdding()
                if (policy.getPreference("downloads.wifi_only", "false") == "true") {
                    val connectivity = app.getSystemService(ConnectivityManager::class.java)
                    if (connectivity?.activeNetwork == null || connectivity.isActiveNetworkMetered)
                        throw IOException("Conecte-se a uma rede sem limite de dados para buscar a lista.")
                }
                if (policy.getPreference(DOWNLOAD_CHARGING_ONLY, "false") == "true" &&
                    app.getSystemService(BatteryManager::class.java)?.isCharging != true)
                    throw IOException("Conecte o carregador para buscar a lista.")
            }
            requireAllowedNetwork()
            val preview = Files.createTempDirectory(app.cacheDir.toPath(), "torrent-metadata-").toFile()
            temporary = preview
            TorrentNativeRunner.inspectMagnet(
                input, preview, readOptions(),
                startSession = { session, params -> TorrentTrackerTrust.start(app, session, params) },
                onPoll = ::requireAllowedNetwork,
            )
        } catch (error: LinkageError) {
            throw IOException("O motor nativo não está disponível neste aparelho.", error)
        } finally {
            try { temporary?.deleteRecursively() } finally { magnetPreviewLock.unlock() }
        }
    }

    suspend fun enqueueMagnet(
        raw: String,
        selectedFiles: Set<Int>? = null,
        expectedManifest: TorrentManifest? = null,
        highPriorityFiles: Set<Int> = emptySet(),
        startImmediately: Boolean = true,
    ) = withContext(Dispatchers.IO) {
        checkAdding()
        val input = requireNotNull(torrentMagnetInput(raw)) { "Link magnet inválido." }
        if (selectedFiles == null) {
            require(expectedManifest == null && highPriorityFiles.isEmpty())
            add("magnet", input.identities, startImmediately = startImmediately) { it.writeText(input.source) }
        } else {
            val reviewed = reviewTorrentMagnetSelection(input,
                expectedManifest ?: throw TorrentMagnetSelectionChanged(), selectedFiles, highPriorityFiles)
            add("magnet", reviewed.identities, selectedFiles = reviewed.indices,
                highPriorityFiles = reviewed.highPriority, magnetManifestRevision = reviewed.revision,
                reviewedTitle = expectedManifest.title, startImmediately = startImmediately) {
                it.writeText(input.source)
            }
        }
    }

    /** Preflight a local descriptor without opening a session or contacting peers. */
    suspend fun inspectDocument(uri: Uri): TorrentManifest = withContext(Dispatchers.IO) {
        check(uri.scheme == "content") { "Selecione um arquivo .torrent." }
        val bytes = app.contentResolver.openInputStream(uri)?.use { readDescriptor(it) }
            ?: throw IOException("Não foi possível ler o arquivo.")
        try { TorrentNativeRunner.descriptorManifest(bytes) }
        catch (error: LinkageError) { throw IOException("O motor nativo não está disponível neste aparelho.", error) }
    }

    suspend fun enqueueDocument(
        uri: Uri,
        expectedWatchTree: String? = null,
        selectedFiles: Set<Int>? = null,
        expectedDescriptorRevision: String? = null,
        highPriorityFiles: Set<Int> = emptySet(),
        startImmediately: Boolean = true,
    ) = withContext(Dispatchers.IO) {
        check(Build.VERSION.SDK_INT >= 26)
        checkAdding()
        require(uri.scheme == "content") { "Selecione um arquivo .torrent." }
        val bytes = app.contentResolver.openInputStream(uri)?.use { readDescriptor(it) }
            ?: throw IOException("Não foi possível ler o arquivo.")
        val parsed = try {
            TorrentNativeRunner.descriptorManifest(bytes)
        } catch (error: LinkageError) {
            throw IOException("O motor nativo não está disponível neste aparelho.", error)
        }
        if (selectedFiles != null) require(parsed.descriptorRevision == expectedDescriptorRevision) {
            "O arquivo mudou depois da revisão. Abra-o novamente para escolher os arquivos."
        }
        val selected = selectTorrentMembers(parsed.files, selectedFiles).mapTo(linkedSetOf()) { it.index }
            .takeIf { selectedFiles != null }
        require(highPriorityFiles.all { selected?.contains(it) == true }) {
            "A prioridade alta só vale para arquivos selecionados."
        }
        add("file", parsed.identities, expectedWatchTree, selected, highPriorityFiles.toSet(),
            reviewedTitle = parsed.title, startImmediately = startImmediately) { it.writeBytes(bytes) }
    }

    private suspend fun readDescriptor(input: InputStream): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            currentCoroutineContext().ensureActive()
            require(output.size() + count <= MAX_TORRENT_METADATA_BYTES)
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private suspend fun legacyDescriptorIdentities(file: File): Set<TorrentIdentity> = try {
        file.inputStream().use { TorrentNativeRunner.descriptorIdentities(readDescriptor(it)) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        emptySet()
    } catch (_: LinkageError) {
        emptySet()
    }

    private suspend fun legacyIdentities(job: TorrentJob): Set<TorrentIdentity> = try {
        val dir = folder(job.id)
        val source = File(dir, "source")
        when (File(dir, "mode").readText()) {
            "file" -> legacyDescriptorIdentities(source)
            "magnet" -> {
                val input = if (source.length() in 1..(4L * MAX_TORRENT_MAGNET_CHARS))
                    torrentMagnetInput(source.readText()) else null
                val declared = input?.identities ?: File(dir, "identity").takeIf { it.length() in 1..69 }
                    ?.readText()?.let(TorrentIdentity::parse)?.let(::setOf).orEmpty()
                val metadata = File(dir, "metadata")
                if (declared.isEmpty() || !metadata.isFile) declared else {
                    val cached = legacyDescriptorIdentities(metadata)
                    if (cached.containsAll(declared)) cached else declared
                }
            }
            else -> emptySet()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        emptySet()
    }

    private suspend fun add(
        mode: String, identities: Set<TorrentIdentity>, expectedWatchTree: String? = null,
        selectedFiles: Set<Int>? = null, highPriorityFiles: Set<Int> = emptySet(),
        magnetManifestRevision: String? = null, reviewedTitle: String? = null,
        startImmediately: Boolean = true, copy: (File) -> Unit,
    ): String {
        check(Build.VERSION.SDK_INT>=26)
        val id=lock.withLock {
            checkAdding()
            if (expectedWatchTree != null) {
                val currentOptions = readOptions()
                check(currentOptions.mayWatch && currentOptions.watchTree == expectedWatchTree)
            }
            val stored = records.value
            val current = stored.map { job ->
                if (job.identities.isEmpty()) job.copy(identities = legacyIdentities(job)) else job
            }
            if (current.any { job -> job.identities.any { it in identities } }) {
                if (current != stored) saveJobs(current)
                throw TorrentDuplicateException()
            }
            require(current.size < 200)
            val id=UUID.randomUUID().toString()
            val dir=folder(id)
            check(dir.mkdirs())
            try {
                copy(File(dir,"source"))
                File(dir,"mode").writeText(mode)
                // A held import must never race a worker. Persist its initial phase in the same write.
                val title = reviewedTitle?.takeUnless { '/' in it || '\\' in it }
                    ?.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
                    ?.trim()?.take(160)?.takeIf { it.isNotBlank() } ?: "Torrent ${id.take(8)}"
                val initialPhase = if (startImmediately) TorrentPhase.QUEUED else TorrentPhase.PAUSED
                saveJobs(listOf(TorrentJob(id,title,initialPhase,
                    identities = identities, selectedFiles = selectedFiles, highPriorityFiles = highPriorityFiles,
                    magnetManifestRevision = magnetManifestRevision)) + current, durable = true)
            } catch (e: Exception) {
                dir.deleteRecursively()
                throw e
            }
            id
        }
        if (startImmediately) scheduleOrMarkError(id)
        return id
    }

    fun hasScheduledImport(id: String): Boolean =
        records.value.any { it.id == id && it.phase != TorrentPhase.ERROR }

    private suspend fun scheduleOrMarkError(id: String) {
        try {
            scheduleWork?.invoke(id) ?: schedule(id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            change(id) { if (it.phase == TorrentPhase.QUEUED) it.copy(
                phase = TorrentPhase.ERROR, error = "Não foi possível agendar. Toque em Retomar para tentar de novo.",
            ) else it }
        }
    }

    /**
     * Reconcile durable queue rows with WorkManager after process death. KEEP makes
     * this safe when the original unique work already survived the process.
     */
    internal suspend fun recoverPendingWork() = withContext(Dispatchers.IO) {
        val options = readOptions()
        if (options.mayDownload) {
            records.value.filter { it.phase in setOf(TorrentPhase.QUEUED, TorrentPhase.DOWNLOADING) }
                .forEach { scheduleOrMarkError(it.id) }
        }
        if (options.enabled && options.seeding) {
            records.value.filter { it.seedPending }.forEach { job ->
                val latest = lock.withLock { records.value.firstOrNull { it.id == job.id && it.seedPending } }
                    ?: return@forEach
                val shouldSchedule = (!latest.seedFinishing && latest.allowsSeedingNow(readOptions())) ||
                    taskLock(job.id).withLock {
                        val admission = admitSeedOrClaimFinish(job.id)
                        if (admission == null) finishClaimedSeed(job.id)
                        admission != null
                    }
                if (shouldSchedule) {
                    try {
                        scheduleSeedWork?.invoke(job.id) ?: schedule(job.id, seed = true)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        finishSeed(job.id, "Não foi possível agendar a semeadura.")
                    }
                }
            }
        }
    }

    private suspend fun schedule(id: String, seed: Boolean = false) = withContext(Dispatchers.IO) {
        val policy = ReiVexPreferences(app)
        val unmetered = policy.getPreference("downloads.wifi_only", "false") == "true"
        val charging = policy.getPreference(DOWNLOAD_CHARGING_ONLY, "false") == "true"
        val constraints = Constraints.Builder().setRequiredNetworkType(
            if (unmetered) NetworkType.UNMETERED else NetworkType.CONNECTED,
        ).setRequiresCharging(charging).build()
        val request = OneTimeWorkRequestBuilder<TorrentWorker>()
            .setConstraints(constraints).setInputData(workDataOf("id" to id, "seed" to seed)).build()
        WorkManager.getInstance(app).enqueueUniqueWork(
            if (seed) seedWorkName(id) else workName(id), ExistingWorkPolicy.KEEP, request,
        ).result.get()
        Unit
    }

    suspend fun pause(id:String) = withContext(Dispatchers.IO) {
        change(id) {
            if (it.phase in setOf(TorrentPhase.QUEUED,TorrentPhase.DOWNLOADING))
                it.copy(phase=TorrentPhase.PAUSED,rate=0) else it
        }
        WorkManager.getInstance(app).cancelUniqueWork(workName(id)).result.get()
        Unit
    }

    suspend fun resume(id:String) = withContext(Dispatchers.IO) {
        checkAdding()
        var runnable=false
        change(id) {
            if (it.phase in setOf(TorrentPhase.PAUSED,TorrentPhase.ERROR,TorrentPhase.QUEUED)) {
                runnable=true
                it.copy(phase=TorrentPhase.QUEUED,error="")
            } else it
        }
        if (runnable) scheduleOrMarkError(id)
    }

    /** An on-demand local inspection; it never schedules, changes or resumes the transfer. */
    suspend fun verifyLocalPieces(
        id: String,
        onProgress: suspend (Int, Int) -> Unit = { _, _ -> },
    ): TorrentLocalReport = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O)
            throw TorrentLocalCheckUnavailable("O Android não oferece este recurso neste aparelho.")
        val task = taskLock(id)
        if (!task.tryLock())
            throw TorrentLocalCheckUnavailable("Aguarde a transferência parar e tente novamente.")
        try {
            val job = records.value.firstOrNull { it.id == id }
            if (job == null || !job.canInspectLocalPieces)
                throw TorrentLocalCheckUnavailable("A verificação local só funciona em torrents pausados ou com falha.")
            // The pool lock is never held during the scan. Once the last native session
            // has closed, a new operation cannot touch this directory while task is held.
            if (!engine.canReadDetachedStaging())
                throw TorrentLocalCheckUnavailable("Aguarde as transferências e semeaduras de torrent pararem.")
            // Resolve Android's own noBackupFilesDir alias only; never resolve aliases
            // controlled by a torrent descriptor inside the private app tree.
            val base = File(app.noBackupFilesDir.canonicalFile, "reivex-torrents")
            val directory = File(base, folder(id).name)
            val path = directory.toPath()
            if (Files.isSymbolicLink(base.toPath()) || Files.isSymbolicLink(path))
                throw TorrentLocalCheckUnavailable("Não foi possível usar a pasta temporária com segurança.")
            fun openReadOnly(file: File): InputStream {
                val filePath = file.toPath()
                if (!Files.readAttributes(filePath, java.nio.file.attribute.BasicFileAttributes::class.java,
                        LinkOption.NOFOLLOW_LINKS).isRegularFile)
                    throw TorrentLocalCheckUnavailable("O arquivo de metadados não pode ser usado com segurança.")
                return Files.newInputStream(filePath, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
            }
            val mode = try { openReadOnly(File(directory, "mode")).use { stream ->
                val buffer = ByteArray(7)
                var size = 0
                while (size < buffer.size) {
                    val count = stream.read(buffer, size, buffer.size - size)
                    if (count <= 0) break
                    size += count
                }
                String(buffer, 0, size, Charsets.UTF_8)
            } } catch (_: NoSuchFileException) {
                throw TorrentLocalCheckUnavailable("Os metadados locais deste torrent não estão disponíveis.")
            }
            val descriptor = when (mode) {
                "file" -> File(directory, "source")
                "magnet" -> File(directory, "metadata")
                else -> throw TorrentLocalCheckUnavailable("Os metadados locais deste torrent não estão disponíveis.")
            }
            val bytes = try { openReadOnly(descriptor).use { readDescriptor(it) } }
                catch (_: NoSuchFileException) {
                    throw TorrentLocalCheckUnavailable("Os metadados locais deste torrent ainda não estão disponíveis.")
                }
            // An old row with no trusted stored ID must not bless the hash of its own
            // possibly replaced descriptor as the expected ID.
            withTimeoutOrNull(TorrentLocalIntegrity.MAX_CHECK_MILLIS) {
                TorrentNativeRunner.verifyLocalV1(bytes, job.identities, job.selectedFiles, File(directory, "data"), onProgress)
            } ?: throw TorrentLocalCheckUnavailable("A verificação atingiu o tempo limite. Nenhum arquivo foi alterado.")
        } catch (error: LinkageError) {
            throw TorrentLocalCheckUnavailable("O motor nativo não está disponível neste aparelho.")
        } finally {
            task.unlock()
        }
    }

    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        pause(id)
        stopSeed(id)
        taskLock(id).withLock {
            lockExports.withLock {
                lock.withLock state@{
                    if (records.value.none { it.id == id }) return@state
                    val directory = folder(id)
                    if (directory.exists() && !directory.deleteRecursively()) {
                        throw IOException("Não foi possível liberar os arquivos temporários.")
                    }
                    ProgressiveTorrentRegistry.removeTorrent(id)
                    saveJobs(records.value.filterNot { it.id == id })
                }
            }
        }
    }

    internal suspend fun transfer(id: String, onProgress: (TorrentJob) -> Unit): Boolean =
        lockTransfers.withLock { taskLock(id).withLock { transferLocked(id, onProgress) } }

    private suspend fun transferLocked(id: String, onProgress: (TorrentJob) -> Unit): Boolean {
        if (!readOptions().mayDownload) return false
        var started = false
        change(id) {
            if (it.phase in setOf(TorrentPhase.QUEUED, TorrentPhase.DOWNLOADING)) {
                started = true
                it.copy(phase=TorrentPhase.DOWNLOADING,error="")
            } else it
        }
        if (!started) return false
        val dir=folder(id)
        val initial = records.value.firstOrNull { it.id == id } ?: return false
        ProgressiveTorrentRegistry.beginTransfer(id)
        trackerInspection.activate(id)
        return try {
            val verified=withTimeoutOrNull(8*60_000L) {
                TorrentNativeRunner.run(File(dir,"source"),File(dir,"mode").readText(),File(dir,"data"),
                    File(dir,"metadata"),readOptions(),
                    selectedFiles = initial.selectedFiles,
                    highPriorityFiles = initial.highPriorityFiles,
                    expectedMagnetRevision = initial.magnetManifestRevision,
                    userTrackerOverridesFor = { overridesForIdentities(it) },
                    startSession = { session, params -> TorrentTrackerTrust.start(app, session, params) },
                    pool = engine,
                    onMetadata = { identities ->
                        lock.withLock {
                            val current = records.value
                            val next = current.map { if (it.id == id) it.copy(identities = identities) else it }
                            if (next != current) saveJobs(next)
                        }
                    },
                    onMembers = { members, pieceLength ->
                        ProgressiveTorrentRegistry.registerMembers(app, id, dir, members, pieceLength)
                    },
                    onVerifiedFileRanges = { availability ->
                        ProgressiveTorrentRegistry.publishVerified(id, availability)
                    },
                    urgentRanges = { ProgressiveTorrentRegistry.takeUrgencies(id) },
                    onPeerTick = { handle, pieces, status ->
                        peerInspection.tick(id, handle, pieces, status)
                        trackerInspection.tick(id, handle)
                    },
                    pieceInspection = pieceInspection.target(id),
                ) { progress ->
                    // Native progress is in memory; don't write preferences every second.
                    change(id, persist=false) { item ->
                        if (item.phase==TorrentPhase.DOWNLOADING)
                            item.copy(downloaded=progress.done,total=progress.total,rate=progress.rate)
                        else item
                    }
                    records.value.firstOrNull { it.id==id && it.phase==TorrentPhase.DOWNLOADING }?.let(onProgress)
                }
            }
            if (verified == null) {
                change(id) { if (it.phase==TorrentPhase.DOWNLOADING) it.copy(phase=TorrentPhase.QUEUED,rate=0) else it }
                return true
            }
            val list=JSONArray(verified.files.map { JSONObject().put("path",it.path).put("length",it.length)
                .put("index",it.index).put("fileOffset",it.fileOffset) })
            File(dir,"files").writeText(list.toString())
            val total=verified.files.sumOf { it.length }
            val options = readOptions()
            change(id) {
                if (it.phase==TorrentPhase.DOWNLOADING) it.copy(
                    phase=TorrentPhase.READY, seedPending = it.taskSeedLimits.effective(readOptions()).allowsSeeding(0, 0, total),
                    title=verified.title.filterNot(Char::isISOControl).ifBlank { it.title },
                    downloaded=total,total=total,rate=0,
                ) else it
            }
            if (records.value.any { it.id == id && it.seedPending }) {
                try { schedule(id, seed = true) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { finishSeed(id, "Não foi possível agendar a semeadura.") }
            }
            val output = when {
                options.separateStorage -> options.outputTree
                else -> ReiVexPreferences(app).getPreference(DOWNLOAD_DEFAULT_DESTINATION, "").takeIf { it.startsWith("content://") }
            }
            if (output != null) {
                try { export(id, Uri.parse(output)) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { change(id) { job ->
                    if (job.phase == TorrentPhase.READY) job.copy(error = "Não foi possível salvar automaticamente. Escolha outra pasta.") else job
                } }
            }
            false
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                change(id) { if (it.phase==TorrentPhase.DOWNLOADING) it.copy(phase=TorrentPhase.QUEUED,rate=0) else it }
            }
            throw cancelled
        } catch (mismatch: TorrentMagnetSelectionChanged) {
            change(id) { if (it.phase == TorrentPhase.DOWNLOADING)
                it.copy(phase = TorrentPhase.ERROR, rate = 0, error = mismatch.message.orEmpty()) else it }
            false
        } catch (_: Exception) {
            change(id) { if (it.phase==TorrentPhase.DOWNLOADING)
                it.copy(phase=TorrentPhase.ERROR,rate=0,error="Confira o arquivo, a conexão e se há pares disponíveis.") else it }
            false
        } catch (_: LinkageError) {
            change(id) { if (it.phase==TorrentPhase.DOWNLOADING)
                it.copy(phase=TorrentPhase.ERROR,rate=0,error="O motor nativo não está disponível neste aparelho.") else it }
            false
        } finally {
            trackerInspection.clear(id)
        }
    }

    suspend fun stopSeed(id: String) = withContext(Dispatchers.IO) {
        // Cancel first so a SAVED torrent's files are not removed underneath its live handle.
        WorkManager.getInstance(app).cancelUniqueWork(seedWorkName(id)).result.get()
        taskLock(id).withLock { finishSeed(id) }
    }

    private suspend fun finishSeed(id: String, note: String? = null) {
        change(id) {
            it.copy(seedPending = false, seedingNow = false, seedFinishing = false, uploadRate = 0, error = note ?: it.error)
        }
        lockExports.withLock {
            if (records.value.any { it.id == id && it.phase == TorrentPhase.SAVED && !it.seedPending }) {
                File(folder(id), "data").deleteRecursively()
            }
        }
    }

    private fun TorrentJob.allowsSeedingNow(global: TorrentOptions): Boolean =
        taskSeedLimits.effective(global).allowsSeeding(seedBytes, seedMillis / 1000, total)

    /** Caller owns taskLock; claim a stop before the row lock can admit another edit. */
    private suspend fun admitSeedOrClaimFinish(id: String): Pair<TorrentJob, TorrentOptions>? = lock.withLock {
        val current = records.value.firstOrNull { it.id == id && it.seedPending } ?: return@withLock null
        if (current.seedFinishing) return@withLock null
        val options = readOptions()
        if (current.allowsSeedingNow(options)) return@withLock current to options
        // This marker is deliberately never encoded; persisted counters and pending intent remain the source of truth.
        records.value = records.value.map { if (it.id == id) it.copy(seedFinishing = true) else it }
        null
    }

    /** Called with taskLock after the native loop has returned, or when it never opened. */
    private suspend fun finishClaimedSeed(id: String) {
        if (records.value.any { it.id == id && it.seedFinishing }) finishSeed(id)
    }

    /**
     * Run under the same row lock as user edits. The worker's initial row may carry an
     * older cap: it supplies counter baselines only, never seeding policy.
     */
    internal suspend fun applySeedProgress(initial: TorrentJob, progress: TorrentSeedProgress): TorrentSeedTick = lock.withLock {
        val id = initial.id
        val current = records.value.firstOrNull { it.id == id && it.seedPending && !it.seedFinishing }
            ?: return@withLock TorrentSeedTick(false, false, null)
        val bytes = advanceSeedCounter(initial.seedBytes, progress.bytes)
        val time = advanceSeedCounter(initial.seedMillis, progress.millis)
        val options = current.taskSeedLimits.effective(readOptions())
        val eligible = options.allowsSeeding(bytes, time / 1000, current.total)
        val slot = eligible && seedLock.withLock { id in activeSeeds.take(options.simultaneousSeeds) }
        val next = records.value.map {
            if (it.id == id) it.copy(
                seedBytes = bytes, seedMillis = time, seedingNow = slot, seedFinishing = !eligible, uploadRate = progress.rate,
            )
            else it
        }
        if ((progress.millis / 1000) % 15 == 0L || !slot) saveJobs(next) else records.value = next
        val uploadLimit = if (slot) {
            // Reserve a share for each possible active seed, even if some slots are empty.
            val globalShare = if (options.seedUploadKiB == 0) 0 else
                (options.seedUploadKiB * 1024 / options.simultaneousSeeds).coerceAtLeast(1)
            val remaining = if (options.seedRatioPercent == 0) 0 else
                ((current.total.toDouble() * options.seedRatioPercent / 100.0 - bytes)
                    .toLong()).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
            if (globalShare == 0 || remaining == 0) maxOf(globalShare, remaining) else minOf(globalShare, remaining)
        } else null
        TorrentSeedTick(eligible, eligible && !slot, uploadLimit)
    }

    private fun advanceSeedCounter(base: Long, increment: Long): Long =
        base + increment.coerceIn(0L, Long.MAX_VALUE - base)

    internal suspend fun seed(id: String, notify: (TorrentJob) -> Unit): Boolean {
        val item = records.value.firstOrNull { it.id == id && it.seedPending } ?: return false
        val options = readOptions()
        if (item.seedFinishing || !item.allowsSeedingNow(options)) {
            return taskLock(id).withLock {
                val admission = admitSeedOrClaimFinish(id)
                if (admission == null) finishClaimedSeed(id)
                // If a concurrent edit made an idle task eligible, let the existing worker retry normally.
                admission != null
            }
        }
        if (!seedLock.withLock {
                if (activeSeeds.size >= options.simultaneousSeeds) false else activeSeeds.add(id)
            }) return true
        try {
            return taskLock(id).withLock {
                val admission = admitSeedOrClaimFinish(id)
                if (admission == null) {
                    finishClaimedSeed(id)
                    return@withLock false
                }
                val (initial, seedOptions) = admission
                val dir = folder(id)
                trackerInspection.activate(id)
                var exhausted = false
                var waitingForSlot = false
                try {
                    val ran = withTimeoutOrNull(7 * 60_000L) {
                        TorrentNativeRunner.run(File(dir,"source"), File(dir,"mode").readText(), File(dir,"data"),
                            File(dir,"metadata"), seedOptions,
                            selectedFiles = initial.selectedFiles,
                            highPriorityFiles = initial.highPriorityFiles,
                            expectedMagnetRevision = initial.magnetManifestRevision,
                            userTrackerOverridesFor = { overridesForIdentities(it) },
                            startSession = { session, params -> TorrentTrackerTrust.start(app, session, params) },
                            pool = engine,
                            onPeerTick = { handle, pieces, status ->
                                peerInspection.tick(id, handle, pieces, status)
                                trackerInspection.tick(id, handle)
                            },
                            pieceInspection = pieceInspection.target(id),
                            seed = { progress ->
                                val tick = applySeedProgress(initial, progress)
                                records.value.firstOrNull { it.id == id }?.let(notify)
                                exhausted = !tick.eligible
                                waitingForSlot = tick.waitingForSlot
                                tick.uploadLimit
                            },
                        ) {}
                    }
                    when {
                        exhausted -> { finishSeed(id); false }
                        ran == null || waitingForSlot -> true
                        else -> { finishSeed(id, "A semeadura foi interrompida pelo motor."); false }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    finishSeed(id, "Não foi possível semear este torrent.")
                    false
                } catch (_: LinkageError) {
                    finishSeed(id, "O motor nativo não está disponível neste aparelho.")
                    false
                } finally {
                    trackerInspection.clear(id)
                    withContext(NonCancellable) {
                        finishClaimedSeed(id)
                        change(id) { it.copy(seedingNow = false, uploadRate = 0) }
                    }
                }
            }
        } finally {
            withContext(NonCancellable) { seedLock.withLock { activeSeeds.remove(id) } }
        }
    }

    suspend fun export(id:String, destination:Uri) = withContext(Dispatchers.IO) {
        lockExports.withLock { exportLocked(id, destination) }
    }

    private suspend fun exportLocked(id: String, destination: Uri) {
        val job=records.value.firstOrNull { it.id==id && it.phase==TorrentPhase.READY }
            ?: throw IOException("O torrent ainda não terminou.")
        val tree=DocumentFile.fromTreeUri(app,destination)?.takeIf { it.isDirectory && it.canWrite() }
            ?: throw IOException("A pasta não permite gravar.")
        val dir=folder(id)
        val list=JSONArray(File(dir,"files").readText())
        val files=(0 until list.length()).map { i ->
            val item=list.getJSONObject(i)
            TorrentMember(item.getString("path"),item.getLong("length"), index=item.optInt("index", -1),
                fileOffset=item.optLong("fileOffset", 0L))
        }
        require(torrentFilePlanIsSafe(files))
        val options = readOptions()
        val createdDocuments = mutableListOf<DocumentFile>()
        val exportedMembers = mutableListOf<Pair<Int, Uri>>()
        val base=File(dir,"data").canonicalFile
        try {
            val output = if (!options.separateStorage || options.catalog) {
                val label = "ReiVex-${id.take(8)}"
                require(tree.findFile(label) == null) { "Já existe uma pasta para este torrent." }
                tree.createDirectory(label)?.also(createdDocuments::add)
                    ?: throw IOException("Não foi possível criar a pasta.")
            } else tree
            for ((fileIndex, file) in files.withIndex()) {
                currentCoroutineContext().ensureActive()
                val input=File(base,file.path).canonicalFile
                if (!input.path.startsWith(base.path+File.separator) || !input.isFile || input.length()!=file.length)
                    throw IOException("Arquivo do torrent incompleto.")
                val parts=file.path.split('/')
                var parent=output
                for (segment in parts.dropLast(1)) {
                    parent=parent.findFile(segment)?.takeIf { it.isDirectory }
                        ?: parent.createDirectory(segment)?.also(createdDocuments::add)
                        ?: throw IOException("Não foi possível criar a pasta.")
                }
                val name=parts.last()
                require(parent.findFile(name)==null)
                val mime=android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.',"").lowercase())
                    ?: "application/octet-stream"
                val created = parent.createFile(mime, name)?.also(createdDocuments::add)
                    ?: throw IOException("Não foi possível gravar.")
                list.getJSONObject(fileIndex).put("exportUri", created.uri.toString())
                if (file.index >= 0) exportedMembers += file.index to created.uri
                val to=app.contentResolver.openOutputStream(created.uri) ?: throw IOException("Não foi possível gravar.")
                to.use { target -> input.inputStream().use { from ->
                    val buffer=ByteArray(64*1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n=from.read(buffer)
                        if (n < 0) break
                        target.write(buffer,0,n)
                    }
                } }
            }
            File(dir,"files").writeText(list.toString())
            ProgressiveTorrentRegistry.publishExportedMembers(app, id, exportedMembers)
            change(id) { if(it.phase==job.phase) it.copy(phase=TorrentPhase.SAVED, error = "") else it }
            if (records.value.none { it.id == id && (it.seedPending || it.seedingNow) }) base.deleteRecursively()
        } catch (e: Exception) {
            createdDocuments.asReversed().forEach { document ->
                runCatching {
                    if (!document.isDirectory || document.listFiles().isEmpty()) document.delete()
                }
            }
            throw e
        }
    }

    companion object {
        @Volatile private var instance: TorrentQueue? = null
        private val trackerOverridesLock = Any()
        fun get(context:Context): TorrentQueue = instance ?: synchronized(this) {
            instance ?: TorrentQueue(context.applicationContext).also { instance=it }
        }
    }
}
