package com.reivex.browser.torrent

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.documentfile.provider.DocumentFile
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.reivex.browser.downloads.DOWNLOAD_CHARGING_ONLY
import com.reivex.browser.downloads.ReiVexPreferences
import java.io.File
import java.io.IOException
import java.io.InputStream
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

internal enum class TorrentPhase { QUEUED, DOWNLOADING, PAUSED, READY, SAVED, ERROR }
internal data class TorrentJob(val id:String, val title:String, val phase:TorrentPhase, val downloaded:Long=0L,
    val total:Long=0L, val rate:Int=0, val error:String="", val identities: Set<TorrentIdentity> = emptySet())

internal class TorrentQueue(
    private val app: Context,
    private val scheduleWork: (suspend (String) -> Unit)? = null,
) {
    private val prefs = app.getSharedPreferences("reivex.torrents",Context.MODE_PRIVATE)
    private val records = MutableStateFlow(loadJobs())
    val jobs = records.asStateFlow()
    private val lock = Mutex()
    private val lockTransfers = Mutex()
    private val lockExports = Mutex()
    private val taskLocks = Array(32) { Mutex() }
    private fun taskLock(id: String) = taskLocks[id.hashCode() and 31]
    private val root get() = File(app.noBackupFilesDir,"reivex-torrents")
    private fun folder(id:String): File {
        require(id.matches(Regex("[0-9a-f-]{36}")))
        return File(root,id)
    }
    private fun workName(id:String) = "reivex.torrent.$id"

    private fun loadJobs(): List<TorrentJob> = runCatching {
        val list=JSONArray(prefs.getString("jobs","[]"))
        (0 until minOf(list.length(),200)).mapNotNull { i ->
            val obj=list.optJSONObject(i) ?: return@mapNotNull null
            val phase=runCatching { TorrentPhase.valueOf(obj.getString("phase")) }.getOrElse { TorrentPhase.ERROR }
            val identities = obj.optJSONArray("infoHashes")?.let { hashes ->
                (0 until hashes.length()).mapNotNull { TorrentIdentity.parse(hashes.optString(it)) }.toSet()
            }.orEmpty()
            TorrentJob(obj.getString("id"),obj.getString("title"),phase,obj.optLong("done"),obj.optLong("total"),0,
                obj.optString("error"), identities)
        }
    }.getOrDefault(emptyList())

    private fun saveJobs(next: List<TorrentJob>) {
        val list=JSONArray(next.map {
            JSONObject().put("id",it.id).put("title",it.title).put("phase",it.phase.name)
                .put("done",it.downloaded).put("total",it.total).put("error",it.error)
                .put("infoHashes", JSONArray(it.identities.map(TorrentIdentity::storedValue)))
        })
        prefs.edit().putString("jobs",list.toString()).apply()
        records.value = next
    }

    private suspend fun change(id: String, persist: Boolean = true, transform: (TorrentJob)->TorrentJob) =
        lock.withLock {
            val next=records.value.map { if (it.id == id) transform(it) else it }
            if (persist) saveJobs(next) else records.value=next
        }

    fun readOptions(): TorrentOptions = TorrentOptions(
        prefs.getInt("download_kib",0).coerceIn(0,64*1024),
        prefs.getInt("upload_kib",64).coerceIn(16,4096),
        prefs.getBoolean("dht",true),
    )

    fun saveOptions(value: TorrentOptions) {
        prefs.edit().putInt("download_kib",value.maxDownloadKiB.coerceIn(0,64*1024))
            .putInt("upload_kib",value.maxUploadKiB.coerceIn(16,4096)).putBoolean("dht",value.dht).apply()
    }

    suspend fun enqueueMagnet(raw: String) = withContext(Dispatchers.IO) {
        val input= requireNotNull(torrentMagnetInput(raw)) { "Link magnet inválido." }
        add("magnet", input.identities) { it.writeText(input.source) }
    }

    suspend fun enqueueDocument(uri: Uri) = withContext(Dispatchers.IO) {
        check(Build.VERSION.SDK_INT >= 26)
        require(uri.scheme == "content") { "Selecione um arquivo .torrent." }
        val bytes = app.contentResolver.openInputStream(uri)?.use { readDescriptor(it) }
            ?: throw IOException("Não foi possível ler o arquivo.")
        val identities = try {
            TorrentNativeRunner.descriptorIdentities(bytes)
        } catch (error: LinkageError) {
            throw IOException("O motor nativo não está disponível neste aparelho.", error)
        }
        add("file", identities) { it.writeBytes(bytes) }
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

    private suspend fun add(mode:String, identities: Set<TorrentIdentity>, copy:(File)->Unit) {
        check(Build.VERSION.SDK_INT>=26)
        val id=lock.withLock {
            val stored = records.value
            val current = stored.map { job ->
                if (job.identities.isEmpty()) job.copy(identities = legacyIdentities(job)) else job
            }
            if (current.any { job -> job.identities.any { it in identities } }) {
                if (current != stored) saveJobs(current)
                throw IOException("Este torrent já está na fila.")
            }
            require(current.size < 200)
            val id=UUID.randomUUID().toString()
            val dir=folder(id)
            check(dir.mkdirs())
            try {
                copy(File(dir,"source"))
                File(dir,"mode").writeText(mode)
                saveJobs(listOf(TorrentJob(id,"Torrent ${id.take(8)}",TorrentPhase.QUEUED, identities = identities))+current)
            } catch (e: Exception) {
                dir.deleteRecursively()
                throw e
            }
            id
        }
        scheduleOrMarkError(id)
    }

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

    private suspend fun schedule(id:String) = withContext(Dispatchers.IO) {
        val policy=ReiVexPreferences(app)
        val unmetered=policy.getPreference("downloads.wifi_only","false")=="true"
        val charging=policy.getPreference(DOWNLOAD_CHARGING_ONLY,"false")=="true"
        val constraints=Constraints.Builder().setRequiredNetworkType(
            if (unmetered) NetworkType.UNMETERED else NetworkType.CONNECTED,
        ).setRequiresCharging(charging).build()
        val request=OneTimeWorkRequestBuilder<TorrentWorker>()
            .setConstraints(constraints).setInputData(workDataOf("id" to id)).build()
        WorkManager.getInstance(app).enqueueUniqueWork(workName(id),ExistingWorkPolicy.KEEP,request).result.get()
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
        var runnable=false
        change(id) {
            if (it.phase in setOf(TorrentPhase.PAUSED,TorrentPhase.ERROR,TorrentPhase.QUEUED)) {
                runnable=true
                it.copy(phase=TorrentPhase.QUEUED,error="")
            } else it
        }
        if (runnable) scheduleOrMarkError(id)
    }

    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        pause(id)
        taskLock(id).withLock {
            lockExports.withLock {
                lock.withLock state@{
                    if (records.value.none { it.id == id }) return@state
                    val directory = folder(id)
                    if (directory.exists() && !directory.deleteRecursively()) {
                        throw IOException("Não foi possível liberar os arquivos temporários.")
                    }
                    saveJobs(records.value.filterNot { it.id == id })
                }
            }
        }
    }

    internal suspend fun transfer(id: String, onProgress: (TorrentJob) -> Unit): Boolean =
        lockTransfers.withLock { taskLock(id).withLock { transferLocked(id, onProgress) } }

    private suspend fun transferLocked(id: String, onProgress: (TorrentJob) -> Unit): Boolean {
        var started = false
        change(id) {
            if (it.phase in setOf(TorrentPhase.QUEUED, TorrentPhase.DOWNLOADING)) {
                started = true
                it.copy(phase=TorrentPhase.DOWNLOADING,error="")
            } else it
        }
        if (!started) return false
        val dir=folder(id)
        return try {
            val verified=withTimeoutOrNull(8*60_000L) {
                TorrentNativeRunner.run(File(dir,"source"),File(dir,"mode").readText(),File(dir,"data"),
                    File(dir,"metadata"),readOptions(),
                    startSession = { session, params -> TorrentTrackerTrust.start(app, session, params) },
                    onMetadata = { identities ->
                        lock.withLock {
                            val current = records.value
                            val next = current.map { if (it.id == id) it.copy(identities = identities) else it }
                            if (next != current) saveJobs(next)
                        }
                    },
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
            val list=JSONArray(verified.files.map { JSONObject().put("path",it.path).put("length",it.length) })
            File(dir,"files").writeText(list.toString())
            val total=verified.files.sumOf { it.length }
            change(id) {
                if (it.phase==TorrentPhase.DOWNLOADING) it.copy(
                    phase=TorrentPhase.READY,
                    title=verified.title.filterNot(Char::isISOControl).ifBlank { it.title },
                    downloaded=total,total=total,rate=0,
                ) else it
            }
            false
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                change(id) { if (it.phase==TorrentPhase.DOWNLOADING) it.copy(phase=TorrentPhase.QUEUED,rate=0) else it }
            }
            throw cancelled
        } catch (_: Exception) {
            change(id) { if (it.phase==TorrentPhase.DOWNLOADING)
                it.copy(phase=TorrentPhase.ERROR,rate=0,error="Confira o arquivo, a conexão e se há pares disponíveis.") else it }
            false
        } catch (_: LinkageError) {
            change(id) { if (it.phase==TorrentPhase.DOWNLOADING)
                it.copy(phase=TorrentPhase.ERROR,rate=0,error="O motor nativo não está disponível neste aparelho.") else it }
            false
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
            TorrentMember(item.getString("path"),item.getLong("length"))
        }
        require(torrentFilePlanIsSafe(files))
        val label="ReiVex-${id.take(8)}"
        require(tree.findFile(label)==null) { "Já existe uma pasta para este torrent." }
        val output=tree.createDirectory(label) ?: throw IOException("Não foi possível criar a pasta.")
        val base=File(dir,"data").canonicalFile
        try {
            for (file in files) {
                currentCoroutineContext().ensureActive()
                val input=File(base,file.path).canonicalFile
                if (!input.path.startsWith(base.path+File.separator) || !input.isFile || input.length()!=file.length)
                    throw IOException("Arquivo do torrent incompleto.")
                val parts=file.path.split('/')
                var parent=output
                for (segment in parts.dropLast(1)) {
                    parent=parent.findFile(segment)?.takeIf { it.isDirectory }
                        ?: parent.createDirectory(segment) ?: throw IOException("Não foi possível criar a pasta.")
                }
                val name=parts.last()
                require(parent.findFile(name)==null)
                val mime=android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.',"").lowercase())
                    ?: "application/octet-stream"
                val created=parent.createFile(mime,name) ?: throw IOException("Não foi possível gravar.")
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
            change(id) { if(it.phase==job.phase) it.copy(phase=TorrentPhase.SAVED) else it }
            base.deleteRecursively()
        } catch (e: Exception) {
            runCatching { output.delete() }
            throw e
        }
    }

    companion object {
        @Volatile private var instance: TorrentQueue? = null
        fun get(context:Context): TorrentQueue = instance ?: synchronized(this) {
            instance ?: TorrentQueue(context.applicationContext).also { instance=it }
        }
    }
}
