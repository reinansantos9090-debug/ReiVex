package com.reivex.browser.downloads

import com.reivex.browser.filehub.ftps.FtpsQueuedSecret
import com.reivex.browser.filehub.sftp.SftpQueuedSecret

import com.reivex.browser.activity.ActivityKind
import com.reivex.browser.activity.LocalActivityLog
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.webkit.MimeTypeMap
import com.reivex.browser.profiles.BrowserProfileRepository
import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import com.reivex.browser.profiles.isProfileId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object DownloadState {
    val pending = setOf("QUEUED", "DOWNLOADING", "WAITING", "VERIFYING", "SAVING")
    val labels = mapOf("QUEUED" to "Na fila", "DOWNLOADING" to "Baixando", "WAITING" to "Aguardando conexão / nova tentativa",
        "VERIFYING" to "Preparando arquivo", "SAVING" to "Salvando na pasta", "PAUSED" to "Pausado",
        "COMPLETE" to "Concluído", "ERROR" to "Falhou", "CORRUPT" to "Integridade não confere", "CANCELLED" to "Cancelado")
}

data class DownloadItem(val json: JSONObject) {
    val id: String get() = json.getString("id")
    internal val queueGroupId: String get() = json.downloadQueueGroupId()
    // The app-controlled virtual URI protects the original episode filename from
    // a generic CDN/provider rename. When remux changes TS <-> MP4, the new
    // container extension recorded by the engine must take precedence instead.
    val name: String get() {
        val stored = json.optString("name")
        if(json.optBoolean("serverNameResolved")) return stored
        val virtual = Uri.parse(json.optString("virtualUri")).lastPathSegment
            ?.takeIf { it.isNotBlank() } ?: return stored
        val mimeExtension = when (json.optString("mime").substringBefore(';').lowercase()) {
            "video/mp4" -> "mp4"
            "video/mp2t" -> "ts"
            "video/x-matroska" -> "mkv"
            "video/webm" -> "webm"
            "video/x-msvideo" -> "avi"
            "video/quicktime" -> "mov"
            "video/x-ms-wmv" -> "wmv"
            "video/x-flv" -> "flv"
            "video/3gpp" -> "3gp"
            else -> null
        }
        val storedExtension = stored.substringAfterLast('.', "").lowercase()
        val virtualExtension = virtual.substringAfterLast('.', "").lowercase()
        if (mimeExtension != null && storedExtension == mimeExtension &&
            virtualExtension != mimeExtension) return stored
        return virtual
    }
    val state: String get() = json.optString("state", "QUEUED")
    val bytes: Long get() = json.optLong("bytes")
    val total: Long get() = json.optLong("total", -1)
    val generation: Long get() = json.optLong("generation")
    internal val completedAtEpochMillis: Long? get() =
        (json.opt("completedAtEpochMillis") as? Number)?.toLong()?.takeIf { state == "COMPLETE" && it > 0 }
    val mime: String get() = json.optString("mime", "application/octet-stream")
    val output: String get() = json.optString("output")
    val virtualUri: Uri get() = Uri.parse(json.getString("virtualUri"))
}

internal fun DownloadItem.currentFailureNotice(): DownloadFailureNoticeSession.Stamp? =
    if (state == "ERROR") DownloadFailureNoticeSession.current.read(
        json.optString(DownloadFailureNoticeSession.ROW_KEY), id, generation,
    ) else null

internal data class DownloadSessionBinding(val workspaceId:String,val browserProfileBound:Boolean)

/** Parse one already-decrypted request secret without silently downgrading a damaged binding. */
internal fun downloadSessionBinding(payload:JSONObject):DownloadSessionBinding {
    val bound=payload.optBoolean("browserProfileBound",false)
    val raw=payload.optString("workspaceId")
    val workspace=when {
        raw==DEFAULT_BROWSER_PROFILE_ID -> DEFAULT_BROWSER_PROFILE_ID
        bound && isProfileId(raw) -> raw
        !bound && raw.isBlank() -> DEFAULT_BROWSER_PROFILE_ID // old queue entries
        else -> throw DownloadSessionUnavailableException()
    }
    return DownloadSessionBinding(workspace,bound)
}

private fun serverRetryDeadline(row: JSONObject): Long = protectedDownloadRetryUntil(
    row.optString("state"), row.optLong("nextAttempt"), row.optInt("lastHttpStatus"),
    row.optLong(DOWNLOAD_SERVER_RETRY_UNTIL),
)

/** Use the same eligibility for the runner's candidate scan and transaction. */
internal fun downloadQueueEligible(row: JSONObject, now: Long): Boolean =
    row.optString("state") in DownloadState.pending && downloadQueueNextAt(row, now) <= now

/** Earliest durable wake for a queued start, retry backoff, or server Retry-After. */
internal fun downloadQueueNextAt(row: JSONObject, now: Long = System.currentTimeMillis()): Long {
    val scheduled = downloadQueueDeadlineAt(row.optLong("earliestStart"), row.optLong("nextAttempt"), serverRetryDeadline(row))
    val hold = row.capacityQueueHold() ?: return scheduled
    return maxOf(scheduled, hold.nextCheckAtMillis.takeIf { hold.delayUntilCheck(now) > 0L } ?: 0L)
}

/** Stable identity for a registered alarm, including a capacity deadline after it becomes due. */
internal fun downloadQueueWakeIdentity(row: JSONObject): Long =
    maxOf(downloadQueueDeadlineAt(row.optLong("earliestStart"), row.optLong("nextAttempt"), serverRetryDeadline(row)),
        row.capacityQueueHold()?.nextCheckAtMillis ?: 0L)

internal const val NATIVE_DOWNLOADS_DIRECTORY = "native-downloads"

/** Queue records live in ReiVex's private download database. */
internal class DownloadPackageDuplicateException : IllegalStateException()

class DownloadStore internal constructor(context: Context, private val secretCodec: DownloadSecretCodec) {
    constructor(context: Context) : this(context, DownloadSecrets)

    private val context = context.applicationContext
    private val db = ReiVexDownloadsDatabase(context)
    private val queueGroups = DownloadQueueGroups(context)
    val directory: File get() = File(context.filesDir, NATIVE_DOWNLOADS_DIRECTORY).apply { mkdirs() }
    fun partial(id: String): File {
        require(id.matches(Regex("[a-f0-9-]{36}")))
        return File(directory, "$id.part")
    }
    /** A separate namespace from ordinary resumable downloads, reachable only through ownership checks. */
    internal fun verifiedMetalinkFile(id: String): File {
        require(id.matches(Regex("[a-f0-9-]{36}")))
        val trusted = File(context.filesDir.canonicalFile, NATIVE_DOWNLOADS_DIRECTORY)
        val dir = directory
        check(dir.canonicalFile == trusted && dir.isDirectory) { "Destino privado não está disponível." }
        val file = File(trusted, "$id.metalink.part")
        check(file.canonicalFile == file && (!file.exists() || file.isFile)) {
            "Arquivo privado da transferência não corresponde ao esperado."
        }
        return file
    }

    private fun deleteVerifiedMetalinkPartial(item: DownloadItem): Boolean = runCatching {
        if (item.json.verifiedMetalinkOwnerGeneration() != item.generation ||
            item.json.optString("transferUri").isNotBlank() || item.json.optString("destination").isNotBlank()
        ) return@runCatching false
        val file = verifiedMetalinkFile(item.id)
        !file.exists() || file.delete()
    }.getOrDefault(false)

    internal fun ftpsPrivateStage(item: DownloadItem): File {
        require(item.json.optBoolean(DOWNLOAD_FTPS_SOURCE) && item.id.matches(Regex("[a-f0-9-]{36}")) &&
            item.generation >= 0L && item.json.optString("transferUri").isBlank())
        val root = File(context.filesDir.canonicalFile, "ftps-queue")
        if (!root.exists()) root.mkdir()
        check(root.canonicalFile == root && root.isDirectory) { "Armazenamento temporário FTPS indisponível." }
        val file = File(root, "${item.id}.${item.generation}.ftps.part")
        check(file.canonicalFile == file && (!file.exists() || file.isFile)) { "Arquivo temporário FTPS indisponível." }
        return file
    }

    /** Not reachable through the ordinary resumable stage, and never exposed to a reader. */
    internal fun sftpPrivateStage(item: DownloadItem): File {
        require(item.json.isReviewedSftpRow() && item.id.isCanonicalDownloadId() &&
            item.generation >= 0L && item.json.optString("transferUri").isBlank())
        val root = File(context.filesDir.canonicalFile, "sftp-queue")
        if (!root.exists()) root.mkdir()
        check(root.canonicalFile == root && root.isDirectory) { "Armazenamento temporário SFTP indisponível." }
        val file = File(root, "${item.id}.${item.generation}.sftp.part")
        check(file.canonicalFile == file && (!file.exists() || file.isFile)) { "Arquivo temporário SFTP indisponível." }
        return file
    }

    suspend fun ready() = withContext(Dispatchers.IO) {
        db.read { Unit }
    }
    fun all(): List<DownloadItem> {
        val now = System.currentTimeMillis()
        val expiredIds = mutableListOf<String>()
        val visible = db.read { connection ->
            connection.rawQuery("SELECT id,data FROM native_downloads ORDER BY rowid DESC", null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val data = JSONObject(cursor.getString(1))
                        if (data.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY)) {
                            if (data.optLong(CompletedDownloadRecordUndoPolicy.EXPIRES_KEY) <= now) expiredIds += cursor.getString(0)
                        } else add(DownloadItem(data))
                    }
                }
            }
        }
        if (expiredIds.isNotEmpty()) db.transaction { connection ->
            expiredIds.forEach { id ->
                val stillExpired = connection.rawQuery(
                    "SELECT data FROM native_downloads WHERE id=?", arrayOf(id),
                ).use { cursor ->
                    cursor.moveToFirst() && JSONObject(cursor.getString(0)).let { data ->
                        data.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) &&
                            data.optLong(CompletedDownloadRecordUndoPolicy.EXPIRES_KEY) <= now
                    }
                }
                if (stillExpired) connection.delete("native_downloads", "id=?", arrayOf(id))
            }
        }
        return visible
    }
    /** Unlike the public gallery snapshot, this includes hidden/undo rows as conflicts. */
    internal fun reviewSafBatchOwners(candidates: Map<Uri, Set<String>>): Map<Uri, SafRenameOwnership> {
        require(candidates.size <= SAF_BATCH_RENAME_LIMIT)
        if (candidates.isEmpty()) return emptyMap()
        val candidateRefs = candidates.map { (uri, keys) -> SafBatchCandidateReference(uri, keys) }
        return db.read { connection ->
            val owner = mutableMapOf<Uri, SafRenameOwnership>()
            val ambiguous = hashSetOf<Uri>()
            connection.rawQuery("SELECT id,data FROM native_downloads", null).use { rows ->
                while (rows.moveToNext()) {
                    val row = JSONObject(rows.getString(1))
                    val refs = SafBatchRowReferences(row)
                    for (candidate in candidateRefs) {
                        val uri = candidate.uri
                        if (uri in ambiguous || !refs.hasReference(candidate)) continue
                        val output = candidate.raw
                        if (uri in owner || !safBatchRowIsCompleteOwner(row, output)) {
                            ambiguous.add(uri)
                            owner.remove(uri)
                        } else {
                            owner[uri] = SafRenameOwnership(rows.getString(0), row.optLong("generation"), output, candidate.keys)
                        }
                    }
                }
            }
            owner
        }
    }

    internal fun withSafBatchOwner(owner: SafRenameOwnership, action: () -> Unit): Boolean =
        withTransferMaintenanceLock(owner.downloadId) {
            if (reviewSafBatchOwners(mapOf(Uri.parse(owner.output) to owner.keys)).values.singleOrNull() != owner) {
                return@withTransferMaintenanceLock false
            }
            action()
            true
        }

    /** No provider calls in SQLite; the returned URI and actual name were already verified. */
    internal fun rebindSafBatchOutput(
        owner: SafRenameOwnership,
        newUri: Uri,
        actualName: String,
        newKeys: Set<String>,
    ): Boolean = db.transaction { connection ->
        val oldUri = Uri.parse(owner.output)
        val checkedKeys = owner.keys + newKeys
        val checked = listOf(oldUri, newUri).distinct().map { SafBatchCandidateReference(it, checkedKeys) }
        var completeRow: JSONObject? = null
        connection.rawQuery("SELECT id,data FROM native_downloads", null).use { rows ->
            while (rows.moveToNext()) {
                val row = JSONObject(rows.getString(1))
                if (rows.getString(0) == owner.downloadId) {
                    if (row.optLong("generation") != owner.generation || !safBatchRowIsCompleteOwner(row, owner.output))
                        return@transaction false
                    completeRow = row
                } else {
                    val refs = SafBatchRowReferences(row)
                    if (checked.any(refs::hasReference)) return@transaction false
                }
            }
        }
        val row = completeRow ?: return@transaction false
        if (safBatchReferenceMatches(row.optString("transferUri"), oldUri)) row.put("transferUri", newUri.toString())
        row.put("output", newUri.toString()).put("name", actualName).put("serverNameResolved", true)
            .put("outputKeys", org.json.JSONArray(newKeys.toList())).put("outputKeysAt", System.currentTimeMillis())
        // Keep the stable download ID and existing virtual URI for saved links and bookmarks.
        connection.update("native_downloads", ContentValues().apply { put("data", row.toString()) },
            "id=?", arrayOf(owner.downloadId)) == 1
    }

    fun get(id: String): DownloadItem? = db.read { connection ->
        connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(id)).use {
            if (it.moveToFirst()) DownloadItem(JSONObject(it.getString(0)))
                .takeUnless { item -> item.json.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) }
            else null
        }
    }
    internal fun latestCompletedRecordUndo(
        scopeProfileId: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): CompletedDownloadRecordUndo? {
        if (scopeProfileId != DEFAULT_BROWSER_PROFILE_ID && !isProfileId(scopeProfileId)) return null
        return db.read { connection ->
            connection.rawQuery("SELECT data FROM native_downloads ORDER BY rowid DESC", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val data = JSONObject(cursor.getString(0))
                    if (!data.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) ||
                        data.optString(CompletedDownloadRecordUndoPolicy.SCOPE_KEY) != scopeProfileId ||
                        data.optLong(CompletedDownloadRecordUndoPolicy.EXPIRES_KEY) <= nowMillis ||
                        data.optString("state") != "COMPLETE" || data.optString("output").isBlank() ||
                        data.optString(CompletedDownloadRecordUndoPolicy.TOKEN_KEY).isBlank()) continue
                    val item = DownloadItem(data)
                    val binding = runCatching { sessionBinding(item) }.getOrNull() ?: continue
                    return@use CompletedDownloadRecordUndo(
                        id = item.id,
                        token = data.optString(CompletedDownloadRecordUndoPolicy.TOKEN_KEY),
                        scopeProfileId = scopeProfileId,
                        recordProfileId = binding.workspaceId,
                        generation = item.generation,
                        output = item.output,
                        signature = data.optString("signature"),
                        secretFingerprint = digest(data.optString("secret").toByteArray(Charsets.UTF_8)),
                        expiresAtMillis = data.optLong(CompletedDownloadRecordUndoPolicy.EXPIRES_KEY),
                    )
                }
                null
            }
        }
    }
    fun mutate(id: String, change: (JSONObject) -> Unit): DownloadItem =
        checkNotNull(mutateTransfer(id, skipMissing = false, change))

    internal fun mutateTransferIfPresent(id: String, change: (JSONObject) -> Unit): DownloadItem? =
        mutateTransfer(id, skipMissing = true, change)

    private fun mutateTransfer(id: String, skipMissing: Boolean, change: (JSONObject) -> Unit): DownloadItem? {
        var oldState = ""
        val item = db.transaction { connection ->
            val data = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(id)).use {
                if (it.moveToFirst()) JSONObject(it.getString(0)) else null
            }
            if (skipMissing && (data == null || data.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY))) {
                return@transaction null
            }
            checkNotNull(data) { "Download não encontrado" }
            check(!data.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY)) { "Este registro está temporariamente removido do histórico." }
            oldState = data.optString("state", "QUEUED")
            val previousSignature = data.optString("signature")
            val previousGeneration = data.optLong("generation")
            change(data)
            val newState = data.optString("state", "QUEUED")
            val sameTransfer = data.optString("signature") == previousSignature &&
                data.optLong("generation") == previousGeneration
            if (newState == "ERROR" && oldState in DownloadFailureNoticeSession.activeStates &&
                sameTransfer && previousGeneration >= 0L) {
                val session = DownloadFailureNoticeSession.current
                data.put(DownloadFailureNoticeSession.ROW_KEY,
                    session.encode(session.newKey(id, previousGeneration), handled = false))
            } else if (newState != "ERROR" || !sameTransfer || oldState != "ERROR") {
                data.remove(DownloadFailureNoticeSession.ROW_KEY)
            }
            connection.update("native_downloads", ContentValues().apply {
                put("data", data.toString())
                if (data.optString("signature") != previousSignature) put("signature", queueSignature(data))
            }, "id=?", arrayOf(id))
            DownloadItem(data)
        } ?: return null
        if (oldState != item.state) {
            val title = when (item.state) {
                "DOWNLOADING" -> "Download iniciado"
                "CANCELLED" -> "Download cancelado"
                "PAUSED", "WAITING" -> "Download interrompido"
                "ERROR", "CORRUPT" -> "Falha de download"
                else -> null
            }
            if (title != null) LocalActivityLog.record(context, ActivityKind.DOWNLOAD, title)
        }
        return item
    }
    /** Claims one outcome even when permission or quiet settings suppress its delivery. */
    internal fun handleFailureNotice(
        key: DownloadFailureNoticeSession.Key,
        deliver: (DownloadItem) -> Unit,
    ): Unit = withTransferMaintenanceLock(key.taskId) {
        // Commit the claim before touching NotificationManager. No binder operations run in SQLite.
        val claimed = db.transaction { connection ->
            val row = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(key.taskId)).use {
                if (it.moveToFirst()) JSONObject(it.getString(0)) else return@transaction false
            }
            if (row.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) ||
                DownloadItem(row).currentFailureNotice() != DownloadFailureNoticeSession.Stamp(key, handled = false)) {
                return@transaction false
            }
            row.put(DownloadFailureNoticeSession.ROW_KEY,
                DownloadFailureNoticeSession.current.encode(key, handled = true))
            connection.update("native_downloads", ContentValues().apply { put("data", row.toString()) },
                "id=?", arrayOf(key.taskId)) == 1
        }
        if (claimed) {
            // Validate again against e.g. replaced source. The same lock also protects resume/cancel.
            val item = get(key.taskId)
            if (item != null && item.currentFailureNotice() == DownloadFailureNoticeSession.Stamp(key, handled = true)) {
                deliver(item)
            }
        }
    }

    internal suspend fun enqueue(url: String, name: String, destination: String, expectedHash: String, hashType: String,
        headers: Map<String, String>, automaticName: Boolean = false,
        playerCapture: JSONObject? = null, hlsHint: Boolean = false,
        detectedSize: Long? = null, detectedExact: Boolean = false,
        initialQueueStart: Long = 0L, initialHighPriority: Boolean = false,
        preserveExisting: Boolean = false, initialPaused: Boolean = false,
        initialQueueGroupId: String? = null,
        beforePackageInsert: (suspend () -> Unit)? = null,
        recordQueueActivity: Boolean = true,
        sessionWorkspaceId: String? = null,
        metalinkSources: List<String> = emptyList(),
        pausedCopy: DownloadCopySettings? = null,
        webDavScope: String? = null,
        metalinkPieceReference: MetalinkPieceReference? = null,
        metalinkDeclaredSize: Long? = null,
    ): DownloadItem = withContext(Dispatchers.IO) {
        ready()
        val workspaceId = sessionWorkspaceId ?: DEFAULT_BROWSER_PROFILE_ID
        val browserProfileBound = sessionWorkspaceId != null
        validateDownloadWorkspace(context, workspaceId, browserProfileBound)
        val validatedUrl = DownloadHttp.validateUrl(url)
        if (webDavScope != null) {
            require(webDavScope.matches(Regex("[a-f0-9-]{36}")) &&
                validatedUrl.scheme == "https" && validatedUrl.rawQuery == null && validatedUrl.rawFragment == null &&
                sessionWorkspaceId == null && metalinkSources.isEmpty() && playerCapture == null &&
                !hlsHint && pausedCopy == null && headers.all { (key, value) ->
                    key == "Authorization" && value.startsWith("Basic ")
                }) { "O arquivo não foi validado para a sessão WebDAV." }
        }
        require(url.length<=16384) { "O link é longo demais" }
        require(initialQueueStart >= 0L) { "Horário de início inválido" }
        require(headers.values.all { it.length<=16384 && it.none { c -> c=='\r' || c=='\n' } }) { "Cabeçalho de autenticação inválido" }
        require(name.isNotBlank() && name.length <= 200 && name !in setOf(".", "..") && name.none { it == '/' || it == '\\' || it.code < 32 }) { "Nome de arquivo inválido" }
        require(hashType in downloadReferenceHashChoices)
        val hash = expectedHash.trim().lowercase()
        require(hash.isEmpty() || normalizeExpectedDownloadDigest(hash, hashType) != null) { "Hash de referência inválido" }
        if(playerCapture!=null)require(PlayerMediaCandidate.parse(playerCapture)?.url==url.trim()) {"Não foi possível confirmar o player principal"}
        val confirmedSources = metalinkSources.distinct()
        if (confirmedSources.isNotEmpty()) {
            require(confirmedSources.first() == url && confirmedSources.size <= MetalinkMirrorPolicy.MAX_SOURCES &&
                confirmedSources.sumOf { it.length } <= 128 * 1024) { "As fontes deste manifesto não são válidas." }
            confirmedSources.forEach { source ->
                require(source.length <= 16384)
                DownloadHttp.validateUrl(source)
            }
            require(sessionWorkspaceId == null && headers.isEmpty() && playerCapture == null && !hlsHint &&
                strongMetalinkHash(hashType) && hash.isNotEmpty()) { "O manifesto exige SHA-256 ou SHA-512 e não aceita credenciais da sessão." }
        }
        // A reviewed manifest declares an exact size for its table; that is not an HTTP-confirmed
        // size. Keep the declaration separate from detectedExact and the actual transfer total.
        require(if (metalinkPieceReference == null) metalinkDeclaredSize == null else
            confirmedSources.isNotEmpty() && metalinkDeclaredSize == detectedSize &&
                metalinkPieceReference.matches(metalinkDeclaredSize, hashType, hash)) {
            "A tabela de partes não corresponde ao tamanho e ao hash completo do manifesto."
        }
        if (pausedCopy != null) requireDownloadCopyDirectSource(url, headers.isNotEmpty(), browserProfileBound, hlsHint)
        require(pausedCopy == null || (initialPaused && !automaticName && headers.isEmpty() &&
            playerCapture == null && !hlsHint && sessionWorkspaceId == null && confirmedSources.isEmpty() &&
            initialQueueGroupId == null))
        require(beforePackageInsert == null || initialQueueGroupId != null)
        val id = UUID.randomUUID().toString()
        val effectiveName = if (pausedCopy != null) downloadCopyFilename(name, id)
        else if (detectedExact && SmartDownloadClipboard(context).renamesDistinctFiles()) {
            val names = all().filter { it.state != "CANCELLED" && it.json.optString("destination") == destination }
                .map { item -> item.name to item.bytes.takeIf { item.state == "COMPLETE" && it > 0 } }
            smartDistinctFilename(name, detectedSize, names)
        } else name
        val storedHeaders = downloadHeadersForStorage(headers, browserProfileBound)
        val payload = JSONObject().put("url", url).put("headers", JSONObject(storedHeaders))
            .put("workspaceId", workspaceId).put("browserProfileBound", browserProfileBound)
        if (confirmedSources.isNotEmpty()) payload.put("metalinkSources", org.json.JSONArray(confirmedSources))
        metalinkPieceReference?.let { payload.put(METALINK_PIECE_REFERENCE, it.encode()) }
        webDavScope?.let { payload.put(DOWNLOAD_WEBDAV_SCOPE, it) }
        val signature = if (webDavScope == null) downloadSourceSignature(url, workspaceId, browserProfileBound)
            else digest(("webdav" + '\u0000' + webDavScope + '\u0000' + url).toByteArray())
        val data = JSONObject().put("id", id).put("name", effectiveName).put("state", if (initialPaused) "PAUSED" else "QUEUED").put("bytes", 0)
            .put("total", -1).put("generation", 0).put("destination", destination).put("expectedHash", hash)
            .put("hashType", hashType).put("secret", secretCodec.encrypt(payload.toString())).put("signature", signature)
            .put("created", System.currentTimeMillis()).put("automaticName",automaticName && effectiveName == name)
            .put("hls",hlsHint)
            // Domain-only diagnostics. The URL path, query and tokens stay
            // encrypted with the download request and are never logged here.
            .put("sourceHost",DownloadHttp.validateUrl(url).host.orEmpty().take(255))
            .put("virtualUri", "content://${context.packageName}.downloads/$id/${Uri.encode(effectiveName)}")
            .put("mime", MimeTypeMap.getSingleton().getMimeTypeFromExtension(effectiveName.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream")
        if (webDavScope != null) data.put(DOWNLOAD_WEBDAV_SOURCE, true)
        if (confirmedSources.isNotEmpty() || isUnrelatedHttpTimeoutSource(validatedUrl)) {
            data.put(DOWNLOAD_TIMEOUTS_OTHER_SOURCE, true)
        }
        // Batch placement must be written with the row, before a running worker
        // can claim it. A link already in the store retains its own settings.
        val advancedPreferences = DownloadAdvancedPreferences(context)
        // Snapshot once: a preference change must not retarget an already queued stream.
        data.put(DOWNLOAD_STREAM_OUTPUT_FORMAT, advancedPreferences.streamOutputFormat.name)
        val startsAt = initialQueueStart.takeIf { it > 0L }
            ?: advancedPreferences.queueStart(System.currentTimeMillis())
        if (startsAt > 0L) data.put("earliestStart", startsAt)
        if (initialHighPriority) data.put("priority", 1)
        if (pausedCopy != null) {
            data.put(DOWNLOAD_EXPLICIT_COPY, true)
            if (pausedCopy.connections in downloadConnectionChoices) data.put(DOWNLOAD_ITEM_CONNECTIONS, pausedCopy.connections)
            if (pausedCopy.rateKiB > 0 && pausedCopy.rateKiB in downloadableItemRates) data.put(DOWNLOAD_ITEM_RATE, pausedCopy.rateKiB)
            if (data.hasOrdinaryHttpTimeoutRow()) pausedCopy.httpTimeouts.writeTo(data)
        }
        // Discovered size is display metadata only. Never use an HLS estimate
        // as the transfer's authoritative total or expected byte count.
        detectedSize?.takeIf { it>0L }?.let { size ->
            data.put("detectedSize",size).put("detectedSizeExact",detectedExact)
        }
        if(playerCapture!=null) {val evidence=JSONObject(playerCapture.toString());evidence.remove("url");evidence.remove("page");data.put("playerCapture",evidence)}
        // Sharing the same URL twice must reopen its existing job instead of
        // creating a duplicate file, restarting bytes, or throwing an error.
        // The decision and insertion are atomic in the same SQLite transaction.
        fun insertOrFind(): String? = db.transaction { connection ->
            val duplicate = if (pausedCopy == null) findExistingDownloadId(connection, signature) else null
            if(duplicate==null) {
                connection.insertOrThrow("native_downloads", null, ContentValues().apply {
                    put("id", id); put("data", data.toString()); put("signature", queueSignature(data))
                })
            }
            duplicate
        }
        beforePackageInsert?.invoke()
        val enqueueContext = currentCoroutineContext()
        val existingId = if (pausedCopy == null && initialQueueGroupId == null) insertOrFind() else queueGroups.withState { groups ->
            if (initialQueueGroupId != null) {
                enqueueContext.ensureActive()
                require(groups.any { it.id == initialQueueGroupId && it.held }) { "Pacote de downloads indisponível." }
                data.put(DOWNLOAD_QUEUE_GROUP_ID, initialQueueGroupId)
            }
            pausedCopy?.queueGroupId?.takeIf { groupId -> groups.any { it.id == groupId } }
                ?.let { data.put(DOWNLOAD_QUEUE_GROUP_ID, it) }
            insertOrFind()
        }
        if(existingId!=null) {
            if (initialQueueGroupId != null) throw DownloadPackageDuplicateException()
            // A fresh share can include refreshed headers for the same URL.
            // Wake a waiting/paused job, but never modify an actively writing
            // or already finished download. Keep resumable files and ETag.
            val earlier=get(existingId) ?: error("Download existente não encontrado")
            if (preserveExisting || metalinkPieceReference != null) return@withContext earlier
            if(earlier.state !in setOf("COMPLETE","CANCELLED","CORRUPT","ERROR")) {
                // New metadata from the originating app can improve the displayed
                // size for an existing job. Never change the transfer's total.
                mutate(existingId) {
                    // A reviewed table binds the size and the paired sources as well as the
                    // encrypted request. Do not change any of them on an implicit URL refresh.
                    // If the secret is unreadable, require explicit renewal rather than replacing it.
                    if (it.optBoolean(DOWNLOAD_TIMEOUTS_OTHER_SOURCE) &&
                        runCatching { secret(DownloadItem(it)).has(METALINK_PIECE_REFERENCE) }
                            .getOrDefault(true)
                    ) return@mutate
                    val existing=it.optLong("detectedSize")
                    val isExact=it.optBoolean("detectedSizeExact")
                    if(detectedSize!=null && detectedSize>0L &&
                        (existing<=0L || (detectedExact && !isExact))) {
                        it.put("detectedSize",detectedSize)
                            .put("detectedSizeExact",detectedExact)
                    }
                    if (it.optString("state") in setOf("WAITING","PAUSED")) {
                        val deadline = serverRetryDeadline(it)
                        it.put("secret",secretCodec.encrypt(payload.toString()))
                        if (deadline <= System.currentTimeMillis()) {
                            it.put("state","QUEUED").put("nextAttempt",0)
                                .put("attempts",0).put("message","").remove(DOWNLOAD_SERVER_RETRY_UNTIL)
                        }
                    }
                }
            }
            return@withContext get(existingId) ?: earlier
        }
        val created = get(id)!!
        if (recordQueueActivity) LocalActivityLog.record(context, ActivityKind.DOWNLOAD, "Download adicionado à fila")
        created
    }
    /** Called only after the user authorizes holding this reviewed FTPS request for the queue. */
    internal suspend fun enqueueReviewedFtps(request: FtpsQueuedSecret, destination: String): DownloadItem =
        withContext(Dispatchers.IO) {
            ready()
            val reviewed = request.source.reviewed
            require(reviewed.size > 0L) { "Para arquivos FTPS vazios, use o envio imediato." }
            require(destination.isNotBlank() && Uri.parse(destination).scheme == "content" &&
                DocumentsContract.isTreeUri(Uri.parse(destination))) { "Escolha uma pasta autorizada." }
            val name = reviewed.name
            require(name.length in 1..200) { "O nome de arquivo é longo demais para a fila." }
            val id = UUID.randomUUID().toString()
            val created = System.currentTimeMillis()
            val signature = request.source.queueSignature()
            val encrypted = request.encryptForStorage { encoded ->
                secretCodec.encrypt(JSONObject().put("id", id).put("ftps", JSONObject(encoded)).toString())
            }
            val data = JSONObject().put("id", id).put("name", name).put("state", "QUEUED")
                .put("created", created).put("destination", destination).put("generation", 0)
                .put("bytes", 0).put("total", -1).put("detectedSize", reviewed.size).put("detectedSizeExact", true)
                .put("hashType", "SHA-256").put("secret", encrypted).put("signature", signature)
                .put(DOWNLOAD_FTPS_SOURCE, true).put(DOWNLOAD_TIMEOUTS_OTHER_SOURCE, true)
                .put("mime", MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                    ?: "application/octet-stream")
                .put("virtualUri", "content://${context.packageName}.downloads/$id/${Uri.encode(name)}")
            val startsAt = DownloadAdvancedPreferences(context).queueStart(created)
            if (startsAt > 0L) data.put("earliestStart", startsAt)
            val prior = db.transaction { connection ->
                findExistingDownloadId(connection, signature) ?: run {
                    connection.insertOrThrow("native_downloads", null, ContentValues().apply {
                        put("id", id); put("data", data.toString()); put("signature", signature)
                    })
                    null
                }
            }
            if (prior != null) requireNotNull(get(prior)) else {
                LocalActivityLog.record(context, ActivityKind.DOWNLOAD, "Download FTPS adicionado")
                DownloadItem(data)
            }
        }

    internal fun reviewedFtpsRequest(item: DownloadItem): FtpsQueuedSecret? {
        if (!ReviewedRemoteSource.FTPS.matches(item.json) || item.json.has(DOWNLOAD_SFTP_SOURCE)) return null
        val envelope = try { secret(item) } catch (_: Exception) { return null }
        if (envelope.length() != 2 || envelope.optString("id") != item.id) return null
        val request = envelope.optJSONObject("ftps")?.let(FtpsQueuedSecret::decode) ?: return null
        if (request.source.reviewed.name != item.name ||
            request.source.queueSignature() != item.json.optString("signature")) return null
        return request
    }

    /** Called only after the user authorizes this reviewed request and selected folder. */
    internal suspend fun enqueueReviewedSftp(request: SftpQueuedSecret, destination: String): DownloadItem =
        withContext(Dispatchers.IO) {
            val tree = requireNotNull(sftpTreeUri(destination)) { "Escolha uma pasta autorizada." }
            require(sftpTreePermission(tree)) { "Autorize a leitura e gravação da pasta SFTP." }
            ready()
            val reviewed = request.source.reviewed
            val name = reviewed.name
            val id = UUID.randomUUID().toString()
            val created = System.currentTimeMillis()
            val signature = reviewedSftpSignature(request, destination)
            val encrypted = request.encryptForStorage { encoded ->
                secretCodec.encrypt(JSONObject()
                    .put("version", SFTP_QUEUE_ENVELOPE_VERSION).put("id", id)
                    .put("destination", destination).put("signature", signature)
                    .put("sftp", JSONObject(encoded)).toString())
            }
            val data = JSONObject().put("id", id).put("name", name).put("state", "QUEUED")
                .put("created", created).put("destination", destination).put("generation", 0)
                .put("bytes", 0).put("total", -1).put("detectedSize", requireNotNull(reviewed.size)).put("detectedSizeExact", true)
                .put("hashType", "SHA-256").put("secret", encrypted).put("signature", signature)
                .put(DOWNLOAD_SFTP_SOURCE, true).put(DOWNLOAD_TIMEOUTS_OTHER_SOURCE, true)
                .put("mime", MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                    ?: "application/octet-stream")
                .put("virtualUri", "content://${context.packageName}.downloads/$id/${Uri.encode(name)}")
            val startsAt = DownloadAdvancedPreferences(context).queueStart(created)
            if (startsAt > 0L) data.put("earliestStart", startsAt)
            val prior = db.transaction { connection ->
                val existing = findExistingDownloadId(connection, signature)
                if (existing != null) {
                    val priorData = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(existing)).use {
                        check(it.moveToFirst()) { "A tarefa SFTP mudou. Confira a fila." }
                        JSONObject(it.getString(0))
                    }
                    check(priorData.isReviewedSftpRow() && priorData.optString("id") == existing &&
                        priorData.optString("destination") == destination && priorData.optString("signature") == signature &&
                        priorData.optString("name") == name) { "A tarefa SFTP mudou. Confira a fila." }
                    DownloadItem(priorData)
                } else {
                    connection.insertOrThrow("native_downloads", null, ContentValues().apply {
                        put("id", id); put("data", data.toString()); put("signature", signature)
                    })
                    null
                }
            }
            prior ?: DownloadItem(data).also {
                LocalActivityLog.record(context, ActivityKind.DOWNLOAD, "Download SFTP adicionado")
            }
        }

    internal fun reviewedSftpRequest(item: DownloadItem): SftpQueuedSecret? {
        val row = item.json
        val id = row.opt("id") as? String ?: return null
        if (!row.isReviewedSftpRow() || !id.isCanonicalDownloadId() ||
            item.state in setOf("COMPLETE", "CANCELLED") || row.optString("transferUri").isNotBlank()) return null
        val destination = row.opt("destination") as? String ?: return null
        if (sftpTreeUri(destination) == null) return null
        val signature = row.opt("signature") as? String ?: return null
        val envelope = runCatching { decodeRequestSecret(item) }.getOrNull() ?: return null
        if (envelope.length() != 5 || envelope.opt("version") != SFTP_QUEUE_ENVELOPE_VERSION ||
            envelope.opt("id") != id || envelope.opt("destination") != destination ||
            envelope.opt("signature") != signature) return null
        val request = envelope.optJSONObject("sftp")?.let(SftpQueuedSecret::decode) ?: return null
        return request.takeIf {
            it.source.reviewed.name == row.opt("name") && it.source.reviewed.name == item.name &&
                reviewedSftpSignature(it, destination) == signature
        }
    }

    /** The grant may have been revoked since this task was committed. Check again before network I/O. */
    internal fun sftpQueueDestinationPermitted(item: DownloadItem): Boolean =
        item.json.isReviewedSftpRow() && sftpTreeUri(item.json.optString("destination"))?.let(::sftpTreePermission) == true

    private fun sftpTreePermission(tree: Uri): Boolean = runCatching {
        context.contentResolver.persistedUriPermissions.any {
            it.uri == tree && it.isReadPermission && it.isWritePermission
        }
    }.getOrDefault(false)

    private fun requireReviewedSftpRetry(item: DownloadItem) {
        check(reviewedSftpRequest(item) != null) {
            "Revise o arquivo na ferramenta SFTP para autorizar outra tarefa."
        }
        check(item.output.isBlank()) {
            "Uma saída SFTP anterior foi preservada. Confira a pasta e crie outra tarefa se necessário."
        }
        check(sftpQueueDestinationPermitted(item)) { "Autorize novamente a pasta SFTP." }
    }

    internal suspend fun duplicatePaused(selection: DownloadItem): DownloadItem = withContext(Dispatchers.IO) {
        require(!selection.json.hasReviewedRemoteMarker()) { "Selecione o arquivo na ferramenta de origem para criar outra tarefa." }
        val original = get(selection.id) ?: throw IllegalArgumentException("A tarefa não está mais na fila.")
        require(!original.json.hasReviewedRemoteMarker() && original.generation == selection.generation &&
            original.json.optString("signature") == selection.json.optString("signature") &&
            original.json.optString("destination") == selection.json.optString("destination")) {
            "A tarefa mudou. Feche e confira os dados novamente."
        }
        require(serverRetryDeadline(original.json) <= System.currentTimeMillis()) {
            "Aguarde o prazo de nova tentativa informado pelo servidor."
        }
        val source = secret(original)
        val binding = downloadSessionBinding(source)
        val url = source.optString("url")
        require(downloadSourceMayBeCopied(original.json, source, binding.browserProfileBound, url)) {
            "Só é possível duplicar downloads HTTP diretos sem sessão, cabeçalhos ou parâmetros de acesso."
        }
        // Enqueue a clean record, without old URI, bytes, attempts, auth or media state.
        enqueue(url, original.name, original.json.optString("destination"), original.json.optString("expectedHash"),
            original.json.optString("hashType", "SHA-256"), emptyMap(),
            initialHighPriority = original.json.optInt("priority") > 0,
            initialPaused = true,
            pausedCopy = DownloadCopySettings(original.queueGroupId,
                original.json.optInt(DOWNLOAD_ITEM_CONNECTIONS), original.json.optInt(DOWNLOAD_ITEM_RATE),
                DownloadHttpTimeoutOverrides.readFrom(original.json)))
    }

    internal fun existingForUrl(
        url: String,
        sessionWorkspaceId: String = DEFAULT_BROWSER_PROFILE_ID,
        browserProfileBound: Boolean = false,
    ): DownloadItem? {
        val signature = downloadSourceSignature(url, sessionWorkspaceId, browserProfileBound)
        val id = db.read { findExistingDownloadId(it, signature) } ?: return null
        return get(id)
    }
    fun profile(url: String): JSONObject = db.read { c ->
        c.rawQuery("SELECT secret FROM native_download_profiles WHERE id=?",arrayOf(digest(url.trim().toByteArray()))).use {
            if(it.moveToFirst()) JSONObject(secretCodec.decrypt(it.getString(0))) else JSONObject()
        }
    }
    fun saveProfile(url: String,data: JSONObject) {
        DownloadHttp.validateUrl(url)
        require(data.toString().length<65536)
        val hash=data.optString("hash").trim().lowercase()
        require(hash.isBlank() ||
            normalizeExpectedDownloadDigest(hash, data.optString("hashType", "SHA-256")) != null) { "Hash de referência inválido" }
        db.transaction { c -> c.insertWithOnConflict("native_download_profiles",null,ContentValues().apply {
            put("id",digest(url.trim().toByteArray())); put("secret",secretCodec.encrypt(data.toString()))
        },android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE) }
    }
    private fun decodeRequestSecret(item: DownloadItem): JSONObject =
        JSONObject(secretCodec.decrypt(item.json.getString("secret")))

    fun secret(item: DownloadItem): JSONObject {
        require(!item.json.has(DOWNLOAD_SFTP_SOURCE)) { "Use a autorização SFTP revisada." }
        return decodeRequestSecret(item)
    }

    internal fun sessionBinding(item:DownloadItem):DownloadSessionBinding =
        if (item.json.hasReviewedRemoteMarker()) DownloadSessionBinding(DEFAULT_BROWSER_PROFILE_ID, false)
        else downloadSessionBinding(secret(item))
    fun sessionWorkspaceId(item: DownloadItem): String = sessionBinding(item).workspaceId
    fun browserProfileBound(item: DownloadItem): Boolean = sessionBinding(item).browserProfileBound
    fun complete(id: String, output: Uri, finalBytes: Long = -1L) {
        db.transaction { connection ->
            val data = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(id)).use {
                it.moveToFirst(); JSONObject(it.getString(0))
            }
            check(data.optString("state")=="SAVING") { "O download não está na etapa de publicação" }
            check(!data.has(DOWNLOAD_SFTP_SOURCE)) { "Use a publicação SFTP revisada." }
            check(connection.update("native_downloads", completedDownloadValues(data, output, finalBytes),
                "id=?", arrayOf(id)) == 1)
        }
        LocalActivityLog.record(context, ActivityKind.DOWNLOAD, "Download concluído")
    }

    /** Finish only the reviewed attempt that owns this confirmed, already-published SAF document. */
    internal fun completeReviewedSftp(id: String, generation: Long, output: Uri, total: Long): Boolean {
        if (!id.isCanonicalDownloadId() || generation < 0L || output.scheme != "content" || total <= 0L) return false
        val completed = db.transaction { connection ->
            val row = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(id)).use {
                if (it.moveToFirst()) JSONObject(it.getString(0)) else return@transaction false
            }
            if (!row.isReviewedSftpRow() || !ReviewedRemoteSource.SFTP.matchesAttempt(row, generation, "SAVING") ||
                row.opt("id") != id || row.opt("output") != output.toString() ||
                row.optLong("outputKeysAt") <= 0L || row.optLong("bytes") != total ||
                row.optLong("detectedSize") != total) return@transaction false
            val item = DownloadItem(row)
            if (reviewedSftpRequest(item) == null || !sftpQueueDestinationPermitted(item)) return@transaction false
            connection.update("native_downloads", completedDownloadValues(row, output, total), "id=?", arrayOf(id)) == 1
        }
        if (completed) LocalActivityLog.record(context, ActivityKind.DOWNLOAD, "Download concluído")
        return completed
    }

    private fun completedDownloadValues(data: JSONObject, output: Uri, finalBytes: Long): ContentValues {
        data.put("state", "COMPLETE").put("output", output.toString()).put("message", "Concluído")
            .put("completedAtEpochMillis", System.currentTimeMillis()).put("name", DownloadItem(data).name)
        if (data.hasReviewedRemoteMarker()) data.remove("secret")
        // The exported MP4 can have a different byte length from its TS source.
        if (finalBytes > 0L) data.put("bytes", finalBytes).put("total", finalBytes)
        return ContentValues().apply { put("data", data.toString()) }
    }

    internal fun downloadQueues(): List<DownloadQueueGroup> = queueGroups.all()

    internal fun heldDownloadQueueIds(): Set<String> =
        downloadQueues().filter { it.held }.mapTo(mutableSetOf()) { it.id }

    internal fun createDownloadQueue(name: String, held: Boolean = false): DownloadQueueGroup = queueGroups.create(name, held)

    internal fun downloadQueueTemplate(id: String): DownloadQueueTemplate = queueGroups.template(id)

    internal fun createDownloadQueueFromTemplate(name: String, template: DownloadQueueTemplate): DownloadQueueGroup =
        queueGroups.createHeldFromTemplate(name, template)

    internal fun downloadQueueTemplates(): List<DownloadQueueTemplate> = queueGroups.templates()

    internal fun createDownloadQueuesFromTemplates(templates: List<DownloadQueueTemplate>): List<DownloadQueueGroup> =
        queueGroups.createHeldFromTemplates(templates)

    internal fun renameDownloadQueue(id: String, name: String) = queueGroups.rename(id, name)

    internal fun setDownloadQueueHeld(id: String, held: Boolean) = queueGroups.setHeld(id, held)
    internal fun setDownloadQueueScheduling(id: String, parallelLimit: Int, highPriority: Boolean, rateKiB: Int = 0) =
        queueGroups.updateScheduling(id, parallelLimit, highPriority, rateKiB)
    internal fun setDownloadQueueWindow(id: String, window: DownloadQueueWindow?) = queueGroups.setWindow(id, window)


    internal fun createRegisteringPackageQueue(name: String): DownloadQueueGroup =
        queueGroups.create(name, held = true, registeringPackage = true)
    internal fun finishPackageQueueRegistration(id: String, release: Boolean): Boolean =
        queueGroups.finishPackageRegistration(id, release)
    internal fun abandonPackageQueueRegistration(id: String) = queueGroups.abandonPackageRegistration(id)

    internal fun removeEmptyHeldDownloadQueue(id: String) = queueGroups.removeEmptyHeld(id) {
        db.read { connection ->
            connection.rawQuery("SELECT data FROM native_downloads", null).use { cursor ->
                while (cursor.moveToNext()) {
                    if (JSONObject(cursor.getString(0)).downloadQueueGroupId() == id) return@read true
                }
                false
            }
        }
    }

    internal fun assignDownloadQueue(id: String, groupId: String) = queueGroups.withState { groups ->
        require(groups.any { it.id == groupId }) { "Fila não encontrada." }
        queueGroups.requireNotRegistering(groupId)
        mutate(id) {
            queueGroups.requireNotRegistering(it.downloadQueueGroupId())
            check(it.optString("state") !in setOf("DOWNLOADING", "VERIFYING", "SAVING")) {
                "Aguarde a transferência atual ou pause-a antes de mover."
            }
            it.put(DOWNLOAD_QUEUE_GROUP_ID, groupId)
        }
    }

    internal fun assignDownloadQueues(ids: Set<String>, groupId: String): Int = queueGroups.withState { groups ->
        require(ids.size in 1..MAX_QUEUE_BATCH_MOVE) { "Selecione de 1 a $MAX_QUEUE_BATCH_MOVE downloads." }
        require(groups.any { it.id == groupId }) { "A fila de destino foi removida." }
        queueGroups.requireNotRegistering(groupId)
        // The same lock also protects runner claims and package registration.
        // All moves succeed together, or no row changes.
        db.transaction { connection ->
            val rows = ids.map { id ->
                val row = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(id))
                    .use { cursor -> if (cursor.moveToFirst()) JSONObject(cursor.getString(0)) else null }
                require(row != null && canMoveDownloadInBatch(row.optString("state"))) {
                    "Algum download mudou de estado ou saiu da fila. Atualize a seleção e tente novamente."
                }
                queueGroups.requireNotRegistering(row.downloadQueueGroupId())
                id to row
            }
            rows.count { (id, row) ->
                if (row.downloadQueueGroupId() == groupId) return@count false
                row.put(DOWNLOAD_QUEUE_GROUP_ID, groupId)
                check(connection.update("native_downloads", ContentValues().apply {
                    put("data", row.toString())
                }, "id=?", arrayOf(id)) == 1)
                true
            }
        }
    }

    internal fun deleteDownloadQueue(groupId: String) = queueGroups.delete(groupId) {
        db.transaction { connection ->
            val members = connection.rawQuery("SELECT id, data FROM native_downloads", null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val data = JSONObject(cursor.getString(1))
                        if (data.downloadQueueGroupId() == groupId) add(cursor.getString(0) to data)
                    }
                }
            }
            for ((id, data) in members) {
                // Keep the record, partial file, user pause and retry/schedule intact.
                data.put(DOWNLOAD_QUEUE_GROUP_ID, DEFAULT_DOWNLOAD_QUEUE_GROUP_ID)
                connection.update("native_downloads", ContentValues().apply {
                    put("data", data.toString())
                }, "id=?", arrayOf(id))
            }
        }
    }

    internal fun claimPending(
        id: String, now: Long, planned: DownloadQueueAdmission? = null, liveClock: (() -> Long)? = null,
        canAdmit: (JSONObject) -> Boolean = { true },
    ): DownloadItem? = queueGroups.withState { groups ->
        var claimed = false
        val item = mutate(id) {
            val groupId = it.downloadQueueGroupId()
            val group = groups.firstOrNull { group -> group.id == groupId }
            val planStillValid = planned == null || (planned.id == id && planned.groupId == groupId &&
                ((group?.parallelLimit ?: 0) == 0 || planned.activeBefore < checkNotNull(group).parallelLimit))
            val admittedAt = liveClock?.invoke() ?: now
            if (planStillValid && group.allowsQueueStart(admittedAt) && downloadQueueEligible(it, admittedAt) &&
                it.capacityQueueHold() == null && canAdmit(it)) {
                it.put("state", "DOWNLOADING").put("message", "").put("speed", 0)
                claimed = true
            }
        }
        item.takeIf { claimed }
    }

    fun setQueueEarliestStart(id: String, start: Long) {
        mutate(id) {
            require(it.optString("state") in setOf("QUEUED", "WAITING", "PAUSED")) { "O download já saiu da fila" }
            it.put("earliestStart", start.coerceAtLeast(0L))
        }
    }

    fun setQueuePriority(id: String, high: Boolean) {
        mutate(id) {
            require(it.optString("state") in setOf("QUEUED", "WAITING", "PAUSED")) { "O download já saiu da fila" }
            it.put("priority", if (high) 1 else 0)
        }
    }

    internal fun setIndividualRate(id: String, rateKiB: Int) {
        require(rateKiB in downloadableItemRates)
        mutate(id) {
            require(it.optString("state") in editableItemRateStates) { "O download já saiu da fila" }
            if (rateKiB == 0) it.remove(DOWNLOAD_ITEM_RATE) else it.put(DOWNLOAD_ITEM_RATE, rateKiB)
        }
    }

    internal fun setIndividualConnections(id: String, connections: Int) {
        require(connections == 0 || connections in downloadConnectionChoices)
        mutate(id) {
            require(it.optString("state") in editableItemRateStates) { "O download já saiu da fila" }
            if (connections == 0) it.remove(DOWNLOAD_ITEM_CONNECTIONS)
            else it.put(DOWNLOAD_ITEM_CONNECTIONS, connections)
        }
    }

    private fun isSameHttpTimeoutSelection(row: JSONObject, selected: DownloadItem): Boolean =
        row.optLong("generation") == selected.generation &&
            row.optString("signature") == selected.json.optString("signature")

    internal fun reviewIndividualHttpTimeouts(selected: DownloadItem): DownloadItem {
        val current = get(selected.id) ?: error("Download não encontrado.")
        require(isSameHttpTimeoutSelection(current.json, selected) && current.json.canEditOrdinaryHttpTimeouts()) {
            "O download mudou. Abra suas opções novamente ou pause-o antes de editar."
        }
        require(current.json.supportsOrdinaryHttpTimeouts(secret(current))) {
            "O tempo limite individual só vale para arquivos HTTP/HTTPS diretos."
        }
        return current
    }

    internal fun setIndividualHttpTimeouts(selected: DownloadItem, overrides: DownloadHttpTimeoutOverrides) {
        val reviewed = reviewIndividualHttpTimeouts(selected)
        mutate(selected.id) {
            require(isSameHttpTimeoutSelection(it, selected) && it.canEditOrdinaryHttpTimeouts() &&
                it.optString("secret") == reviewed.json.optString("secret") &&
                DownloadHttpTimeoutOverrides.readFrom(it) == DownloadHttpTimeoutOverrides.readFrom(selected.json)) {
                "O download mudou. Abra suas opções novamente."
            }
            overrides.writeTo(it)
        }
    }

    private fun checkServerRetryDeadline(row: JSONObject) {
        if (serverRetryDeadline(row) > System.currentTimeMillis()) throw DownloadRetryWait()
    }

    fun control(id: String, action: String) = withTransferMaintenanceLock(id) { controlLocked(id, action) }

    internal fun pauseReviewedHostTransfer(queueId: String, target: TransferHostPauseTarget): Boolean =
        withTransferMaintenanceLock(target.id) {
            if (get(target.id) == null) false
            else pauseLocked(target.id) { TransferHostPausePolicy.stillMatches(it, queueId, target) }
        }

    private fun pauseLocked(id: String, scopeMatches: (JSONObject) -> Boolean = { true }): Boolean {
        var changed = false
        mutate(id) { row ->
            if (TransferQueueAction.PAUSE.accepts(row.optString("state")) && scopeMatches(row)) {
                row.put("state", "PAUSED")
                changed = true
            }
        }
        return changed
    }

    internal fun retryReviewedTransfer(target: ReviewedTransferRetry): Boolean = withTransferMaintenanceLock(target.id) {
        val before = get(target.id) ?: return@withTransferMaintenanceLock false
        if (!target.matches(before.json, System.currentTimeMillis())) return@withTransferMaintenanceLock false
        checkReviewedSftpResume(before)
        var changed = false
        mutateTransferIfPresent(target.id) { row ->
            if (target.matches(row, System.currentTimeMillis())) {
                resumeTransferRow(row, before)
                changed = true
            }
        }
        changed
    }

    private fun checkReviewedSftpResume(before: DownloadItem) {
        if (before.json.has(DOWNLOAD_SFTP_SOURCE) && before.state in setOf("PAUSED", "ERROR", "WAITING")) {
            requireReviewedSftpRetry(before)
            check(!DownloadEngine.isTransferActive(before.id)) {
                "Aguarde a transferência SFTP encerrar antes de retomar."
            }
        }
    }

    private fun resumeTransferRow(row: JSONObject, before: DownloadItem) {
        check(!row.optBoolean("transferCleanupPending")) { "Aguarde a limpeza antes de retomar." }
        checkServerRetryDeadline(row)
        if (row.has(DOWNLOAD_SFTP_SOURCE)) {
            check(row.isSameReviewedSftpAttempt(before)) { "A tarefa SFTP mudou. Confira a fila." }
            row.put("bytes", 0).put("total", -1).put("speed", 0)
        }
        row.put("state", "QUEUED").put("attempts", 0).put("nextAttempt", 0)
            .remove(DOWNLOAD_SERVER_RETRY_UNTIL)
    }

    private fun controlLocked(id: String, action: String) {
        val before=get(id) ?: return
        if(before.state=="SAVING") throw IllegalStateException("Aguarde o salvamento final")
        when(action) {
            "pause" -> pauseLocked(id)
            "resume" -> {
                checkReviewedSftpResume(before)
                mutate(id) {
                    if (it.optString("state") in setOf("PAUSED", "ERROR", "WAITING")) resumeTransferRow(it, before)
                }
            }
            "cancel" -> {
                var output=""
                val cancelled=mutate(id) {
                    if (markDownloadCancelled(it)) {
                        output=it.optString("output")
                    }
                }
                if(cancelled.state!="CANCELLED") return
                if(output.isNotBlank()) {
                    val reviewedRemote = cancelled.json.hasReviewedRemoteMarker()
                    val removed = runCatching {
                        val uri = Uri.parse(output)
                        when {
                            cancelled.json.has(DOWNLOAD_SFTP_SOURCE) ->
                                cancelled.json.isReviewedSftpRow() && cancelled.json.optString("transferUri").isBlank() &&
                                    confirmedReviewedRemotePendingOutput(context, cancelled, uri, ReviewedRemoteSource.SFTP)
                                        ?.delete() == true
                            reviewedRemote -> confirmedFtpsPendingOutput(context, cancelled, uri)?.delete() == true
                            uri.scheme == "file" -> File(uri.path!!).delete()
                            else -> context.contentResolver.delete(uri, null, null) > 0
                        }
                    }.getOrDefault(false)
                    mutate(id) {
                        if (it.has(DOWNLOAD_SFTP_SOURCE) && (it.optString("state") != "CANCELLED" ||
                                it.optLong("generation") != cancelled.generation || it.optString("output") != output)
                        ) return@mutate
                        if (removed) it.put("output", "")
                        else it.put("message", if (reviewedRemote) "A saída anterior foi preservada. Confira a pasta."
                            else "Autorize novamente a pasta para remover o arquivo temporário.")
                    }
                }
                if (DownloadEngine.isTransferActive(id)) {
                    mutate(id) {
                        if (it.optString("state") == "CANCELLED")
                            it.put("message", "Transferência cancelada; o arquivo parcial será limpo quando o worker liberar o acesso.")
                    }
                } else {
                    cleanupCancelledTransferLocked(id)
                }
            }
            "restart" -> {
                check(!before.json.hasVerifiedMetalinkOutput()) {
                    "Para começar de novo, cancele e importe o manifesto Metalink novamente."
                }
                require(before.state !in setOf("DOWNLOADING","SAVING","VERIFYING","COMPLETE"))
                check(!DownloadEngine.isTransferActive(id)) {
                    "Aguarde o worker encerrar a pausa antes de reiniciar."
                }
                if (before.json.has(DOWNLOAD_SFTP_SOURCE)) {
                    require(before.state in setOf("PAUSED", "ERROR", "CORRUPT", "CANCELLED"))
                    requireReviewedSftpRetry(before)
                    val stage = sftpPrivateStage(before)
                    check(!stage.exists() || stage.delete()) { "Não foi possível limpar o arquivo SFTP anterior." }
                } else if (before.json.optBoolean(DOWNLOAD_FTPS_SOURCE)) {
                    check(reviewedFtpsRequest(before) != null) { "Revise o arquivo na ferramenta FTPS para autorizar outra tarefa." }
                    val stage = ftpsPrivateStage(before)
                    check(!stage.exists() || stage.delete()) { "Não foi possível limpar o arquivo FTPS anterior." }
                }
                if (shouldRetryCancelledTransferCleanup(before.state,
                        before.json.optBoolean("transferCleanupPending"), active = false)) {
                    cleanupCancelledTransferLocked(id)
                }
                mutate(id) {
                    require(it.optString("state") in setOf("PAUSED","ERROR","CORRUPT","CANCELLED"))
                    check(!it.optBoolean("transferCleanupPending")) {
                        "O arquivo parcial ainda está na pasta. Autorize novamente a pasta antes de reiniciar."
                    }
                    checkServerRetryDeadline(it)
                    if (it.has(DOWNLOAD_SFTP_SOURCE)) {
                        check(it.isSameReviewedSftpAttempt(before) && before.generation < Long.MAX_VALUE) {
                            "A tarefa SFTP mudou. Confira a fila."
                        }
                        it.put("speed", 0)
                    }
                    it.put("generation",it.optLong("generation")+1).put("restart",true).put("state","QUEUED").put("bytes",0).put("total",-1)
                        .put("attempts",0).put("nextAttempt",0).remove(DOWNLOAD_SERVER_RETRY_UNTIL)
                }
            }
        }
    }
    fun updateSource(
        id: String, url: String, headers: Map<String,String>, hash: String, hashType: String, destination: String,
        newHlsHint: Boolean = false, selectedTask: DownloadItem? = null,
        sessionWorkspaceId: String? = null,
    ) {
        val validatedUrl = DownloadHttp.validateUrl(url)
        val item=get(id) ?: error("Download não encontrado")
        require(!item.json.hasReviewedRemoteMarker()) { "Revise a origem novamente na ferramenta de origem." }
        require(!item.json.hasVerifiedMetalinkOutput()) {
            "Para trocar as fontes, cancele e importe o manifesto Metalink novamente."
        }
        require(BrowserLinkRenewalPolicy.canReplace(item.state)) { "Pause o download antes de trocar o link." }
        require(hashType in downloadReferenceHashChoices)
        val normalized=hash.trim().lowercase()
        require(normalized.isBlank() || normalizeExpectedDownloadDigest(normalized, hashType) != null) { "Hash inválido" }
        require(url.length<=16384 && headers.values.all { it.length<=16384 && it.none { c -> c=='\r' || c=='\n' } }) { "Link ou cabeçalho inválido" }
        val previousPayload = secret(item)
        require(!previousPayload.has(DOWNLOAD_WEBDAV_SCOPE)) {
            "Para trocar a origem ou as credenciais deste download, revise o arquivo novamente no WebDAV."
        }
        if (item.json.isExplicitDownloadCopy()) {
            requireDownloadCopyDirectSource(url, headers.isNotEmpty(), sessionWorkspaceId != null ||
                downloadSessionBinding(previousPayload).browserProfileBound, newHlsHint)
        }
        val previousUrl = previousPayload.optString("url").takeIf { it.isNotBlank() }
        val previousBinding = downloadSessionBinding(previousPayload)
        val previousWorkspaceId = previousBinding.workspaceId
        val previousProfileBound = previousBinding.browserProfileBound
        val workspaceId = sessionWorkspaceId ?: previousWorkspaceId
        val browserProfileBound = sessionWorkspaceId != null || previousProfileBound
        if (sessionWorkspaceId != null && sessionWorkspaceId != previousWorkspaceId)
            throw DownloadProfileMismatchException()
        validateDownloadWorkspace(context, workspaceId, browserProfileBound)
        val sourceChanged = previousUrl != url || previousWorkspaceId != workspaceId ||
            previousProfileBound != browserProfileBound ||
            (previousPayload.has("metalinkSources") && item.json.optInt("metalinkMirrorIndex") > 0)
        val newSignature = downloadSourceSignature(url, workspaceId, browserProfileBound)
        val storedHeaders=downloadHeadersForStorage(headers,browserProfileBound)
        // Explicit renewal starts an ordinary request: never carry old mirror URLs or piece hashes.
        val encrypted=secretCodec.encrypt(JSONObject().put("url",url).put("headers",JSONObject(storedHeaders))
            .put("workspaceId",workspaceId).put("browserProfileBound",browserProfileBound).toString())
        var previousOutput=""
        var previousTransfer=""
        var destinationChanged=false
        mutate(id) {
            require(item.json.isExplicitDownloadCopy() == it.isExplicitDownloadCopy()) {
                "O tipo da tarefa mudou. Abra a lista e escolha novamente."
            }
            require(!it.hasReviewedRemoteMarker()) { "Revise a origem novamente na ferramenta de origem." }
            require(!it.hasVerifiedMetalinkOutput()) {
                "A transferência agora está vinculada ao manifesto Metalink."
            }
            require(BrowserLinkRenewalPolicy.canReplace(it.optString("state"))) { "O download mudou de estado. Pause-o antes de trocar o link." }
            check(!it.optBoolean("transferCleanupPending")) {
                "Aguarde a tentativa de limpeza terminar antes de trocar o link."
            }
            require(selectedTask==null || (selectedTask.id==id && BrowserLinkRenewalPolicy.hasSameSourceAndGeneration(
                it.optString("signature"),it.optLong("generation"),
                selectedTask.json.optString("signature"),selectedTask.generation,
            ))) { "A tarefa mudou desde a seleção. Abra a lista e escolha novamente." }
            if(it.optString("destination")!=destination) {
                destinationChanged=true
                previousOutput=it.optString("output")
                previousTransfer=it.optString("transferUri")
                it.setCapacityQueueHold(null)
                it.put("destination",destination).put("output","").remove("transferUri")
                it.put("restart",true).put("bytes",0).put("total",-1)
            }
            if(sourceChanged) {
                it.setCapacityQueueHold(null)
                it.remove(DOWNLOAD_ADAPTIVE_CONNECTION_CAP)
                it.put("restart",true).put("bytes",0).put("total",-1).put("parallelDisabled",false)
                it.remove("hls");it.remove("adaptiveDash");it.remove("playerCapture");it.remove("captureApproved");it.remove("captureProbeStage")
                // The editor probe described the old URL; never show it as
                // the byte count of an entirely different source.
                it.remove("detectedSize");it.remove("detectedSizeExact")
            }
            it.remove("metalinkMirrorIndex")
            it.remove("metalinkFallbackAttempts")
            if (isUnrelatedHttpTimeoutSource(validatedUrl)) it.put(DOWNLOAD_TIMEOUTS_OTHER_SOURCE, true)
            else it.remove(DOWNLOAD_TIMEOUTS_OTHER_SOURCE)
            if(newHlsHint) it.put("hls",true)
            val deadline = serverRetryDeadline(it).takeIf { at -> at > System.currentTimeMillis() } ?: 0L
            it.put("secret",encrypted).put("signature",newSignature).put("expectedHash",normalized)
                .put("hashType",hashType).put("state","QUEUED").put("attempts",0).put("nextAttempt",deadline)
                .put(DOWNLOAD_SERVER_RETRY_UNTIL,deadline)
            if (deadline == 0L) it.put("lastHttpStatus",-1)
        }
        if(previousOutput.isNotBlank()) runCatching {
            val uri=Uri.parse(previousOutput)
            if(uri.scheme=="file") java.io.File(uri.path!!).delete() else context.contentResolver.delete(uri,null,null)
        }
        if(previousTransfer.isNotBlank() && previousTransfer!=previousOutput) runCatching {
            context.contentResolver.delete(Uri.parse(previousTransfer),null,null)
        }
        if(destinationChanged) partial(id).delete()
    }
    internal fun cleanupCancelledTransfer(id: String) =
        withTransferMaintenanceLock(id) { cleanupCancelledTransferLocked(id) }

    private fun cleanupCancelledTransferLocked(id: String) {
        val item = get(id) ?: return
        if (item.state != "CANCELLED" || !item.json.optBoolean("transferCleanupPending")) return
        if (item.json.has(DOWNLOAD_SFTP_SOURCE)) {
            if (DownloadEngine.isTransferActive(id)) return
            val removed = runCatching { sftpPrivateStage(item).let { !it.exists() || it.delete() } }.getOrDefault(false)
            mutateTransferIfPresent(id) { row ->
                if (!row.has(DOWNLOAD_SFTP_SOURCE) || row.optString("state") != "CANCELLED" ||
                    row.optLong("generation") != item.generation) return@mutateTransferIfPresent
                if (removed) row.remove("transferCleanupPending")
                else row.put("message", "Não foi possível confirmar ou limpar o arquivo temporário SFTP.")
            }
            return
        }
        if (item.json.optBoolean(DOWNLOAD_FTPS_SOURCE)) {
            if (DownloadEngine.isTransferActive(id)) return
            val removed = runCatching { ftpsPrivateStage(item).let { !it.exists() || it.delete() } }.getOrDefault(false)
            mutateTransferIfPresent(id) {
                if (it.optString("state") != "CANCELLED" || it.optLong("generation") != item.generation) return@mutateTransferIfPresent
                if (removed) it.remove("transferCleanupPending")
                else it.put("message", "Não foi possível limpar o arquivo temporário FTPS.")
            }
            return
        }
        if (item.json.hasVerifiedMetalinkOutput()) {
            val removed = deleteVerifiedMetalinkPartial(item)
            mutate(id) {
                if (it.optString("state") != "CANCELLED" || it.optLong("generation") != item.generation) return@mutate
                if (removed) it.remove("transferCleanupPending")
                else it.put("message", "Não foi possível confirmar ou limpar o arquivo Metalink temporário.")
            }
            return
        }
        val transfer = item.json.optString("transferUri").takeIf(String::isNotBlank)
        if (transfer == null) {
            mutate(id) { if (it.optString("state") == "CANCELLED") it.remove("transferCleanupPending") }
            return
        }
        val result = DownloadTransferFile(context, this, id).discardForCleanup(Uri.parse(transfer))
        mutate(id) {
            if (it.optString("state") != "CANCELLED" ||
                it.optString("transferUri") != transfer) return@mutate
            if (result.resolved) {
                it.remove("transferCleanupPending")
                it.remove("transferUri")
            } else {
                it.put("message", "O arquivo parcial ainda está na pasta. Autorize novamente a pasta para removê-lo.")
            }
        }
    }

    fun forget(id: String) = withTransferMaintenanceLock(id) { forgetLocked(id) }

    /** Hide one completed row for a short undo window. Keep its file and encrypted payload unchanged. */
    internal fun hideCompletedRecord(
        item: DownloadItem,
        scopeProfileId: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): CompletedDownloadRecordUndo = withTransferMaintenanceLock(item.id) {
        require(item.state == "COMPLETE" && item.output.isNotBlank()) { "Somente downloads concluídos podem ser removidos temporariamente." }
        require(scopeProfileId == DEFAULT_BROWSER_PROFILE_ID || isProfileId(scopeProfileId)) { "Perfil de histórico inválido." }
        check(!item.json.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY)) { "Este registro já foi removido." }
        check(!DownloadEngine.isTransferActive(item.id)) { "Aguarde o worker liberar o download." }
        val rowBinding = sessionBinding(item)
        val secretFingerprint = digest(item.json.optString("secret").toByteArray(Charsets.UTF_8))
        val token = UUID.randomUUID().toString()
        val expiresAt = nowMillis + CompletedDownloadRecordUndoPolicy.WINDOW_MILLIS
        val signature = item.json.optString("signature")
        db.transaction { connection ->
            val data = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(item.id)).use {
                check(it.moveToFirst()) { "Download não encontrado" }; JSONObject(it.getString(0))
            }
            check(data.optString("state") == "COMPLETE" &&
                !data.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) &&
                data.optString("signature") == signature && data.optLong("generation") == item.generation &&
                data.optString("output") == item.output &&
                digest(data.optString("secret").toByteArray(Charsets.UTF_8)) == secretFingerprint) {
                "O download mudou; atualize a lista antes de removê-lo."
            }
            data.put(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY, true)
                .put(CompletedDownloadRecordUndoPolicy.TOKEN_KEY, token)
                .put(CompletedDownloadRecordUndoPolicy.EXPIRES_KEY, expiresAt)
                .put(CompletedDownloadRecordUndoPolicy.SCOPE_KEY, scopeProfileId)
            check(connection.update("native_downloads", ContentValues().apply {
                put("data", data.toString())
                putNull("signature")
            }, "id=?", arrayOf(item.id)) == 1)
        }
        LocalActivityLog.record(context, ActivityKind.DOWNLOAD, "Registro de download removido temporariamente")
        CompletedDownloadRecordUndo(
            id = item.id, token = token, scopeProfileId = scopeProfileId,
            recordProfileId = rowBinding.workspaceId, generation = item.generation,
            output = item.output, signature = signature, secretFingerprint = secretFingerprint,
            expiresAtMillis = expiresAt,
        )
    }

    /** Restore only the original completed row. Never enqueue, reopen, or touch its output file. */
    internal fun undoCompletedRecord(
        undo: CompletedDownloadRecordUndo,
        currentScopeProfileId: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): DownloadItem = withTransferMaintenanceLock(undo.id) {
        var restored: DownloadItem? = null
        db.transaction { connection ->
            val data = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(undo.id)).use {
                check(it.moveToFirst()) { "O registro não está mais disponível para desfazer." }
                JSONObject(it.getString(0))
            }
            val rowBinding = sessionBinding(DownloadItem(data))
            val duplicateSource = data.optString("signature").let { signature ->
                signature.isNotBlank() && findExistingDownloadId(connection, signature)?.let { it != undo.id } == true
            }
            val duplicateOutput = connection.rawQuery(
                "SELECT data FROM native_downloads WHERE id<>?", arrayOf(undo.id),
            ).use { cursor ->
                var found = false
                while (cursor.moveToNext() && !found) {
                    val other = JSONObject(cursor.getString(0))
                    found = !other.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) &&
                        other.optString("output") == undo.output
                }
                found
            }
            check(CompletedDownloadRecordUndoPolicy.canRestore(
                state = data.optString("state"),
                hidden = data.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY),
                tokenMatches = data.optString(CompletedDownloadRecordUndoPolicy.TOKEN_KEY) == undo.token &&
                    data.optString(CompletedDownloadRecordUndoPolicy.SCOPE_KEY) == undo.scopeProfileId,
                generationMatches = data.optLong("generation") == undo.generation,
                outputMatches = data.optString("output") == undo.output,
                signatureMatches = data.optString("signature") == undo.signature &&
                    digest(data.optString("secret").toByteArray(Charsets.UTF_8)) == undo.secretFingerprint,
                recordProfileMatches = rowBinding.workspaceId == undo.recordProfileId,
                scopeProfileId = undo.scopeProfileId,
                currentScopeProfileId = currentScopeProfileId,
                expiresAtMillis = data.optLong(CompletedDownloadRecordUndoPolicy.EXPIRES_KEY),
                nowMillis = nowMillis,
                duplicateRecordExists = duplicateSource || duplicateOutput,
            )) { "O histórico mudou, o prazo expirou ou o perfil atual é diferente; este registro não pode ser restaurado." }
            validateDownloadWorkspace(context, rowBinding.workspaceId, rowBinding.browserProfileBound)
            data.remove(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY)
            data.remove(CompletedDownloadRecordUndoPolicy.TOKEN_KEY)
            data.remove(CompletedDownloadRecordUndoPolicy.EXPIRES_KEY)
            data.remove(CompletedDownloadRecordUndoPolicy.SCOPE_KEY)
            check(connection.update("native_downloads", ContentValues().apply {
                put("data", data.toString())
                val signature = queueSignature(data)
                if (signature == null) putNull("signature") else put("signature", signature)
            }, "id=?", arrayOf(undo.id)) == 1)
            restored = DownloadItem(data)
        }
        LocalActivityLog.record(context, ActivityKind.DOWNLOAD, "Registro de download restaurado")
        checkNotNull(restored)
    }

    private fun forgetLocked(id: String) {
        val item=get(id) ?: return
        require(item.state in setOf("COMPLETE", "CANCELLED", "ERROR", "CORRUPT"))
        require(item.state=="COMPLETE" || item.output.isBlank() || item.json.hasReviewedRemoteMarker()) {
            "Conclua ou retome o salvamento antes de remover o registro"
        }
        check(!DownloadEngine.isTransferActive(id)) { "Aguarde o worker liberar o arquivo antes de remover o registro." }
        if (item.json.has(DOWNLOAD_SFTP_SOURCE)) {
            val stage = sftpPrivateStage(item)
            check(!stage.exists() || stage.delete()) { "Não foi possível limpar o arquivo temporário SFTP." }
            if (item.state != "COMPLETE" && item.output.isNotBlank()) {
                // A SAF provider can keep the URI after rename. Only the still-owned pending name is removable.
                val pending = confirmedReviewedRemotePendingOutput(context, item, Uri.parse(item.output), ReviewedRemoteSource.SFTP)
                check(pending == null || pending.delete()) { "Não foi possível remover o arquivo temporário SFTP da pasta." }
            }
        } else if (item.json.optBoolean(DOWNLOAD_FTPS_SOURCE)) {
            val stage = ftpsPrivateStage(item)
            check(!stage.exists() || stage.delete()) { "Não foi possível limpar o arquivo temporário FTPS." }
        }
        if (item.json.hasVerifiedMetalinkOutput()) {
            check(deleteVerifiedMetalinkPartial(item)) {
                "Não foi possível confirmar ou limpar o arquivo Metalink temporário."
            }
        }
        if (item.state != "COMPLETE") {
            val transfer = item.json.optString("transferUri").takeIf(String::isNotBlank)
            if (transfer != null) {
                mutate(id) {
                    check(it.optString("state") == item.state &&
                        it.optString("signature") == item.json.optString("signature") &&
                        it.optLong("generation") == item.generation) {
                        "A tarefa mudou; atualize a lista antes de remover o registro."
                    }
                    it.put("transferCleanupPending", true)
                }
                val result = DownloadTransferFile(context, this, id).discardForCleanup(Uri.parse(transfer))
                if (!result.resolved) {
                    mutate(id) {
                        if (it.optString("transferUri") == transfer) {
                            if (it.optString("state") != "CANCELLED") it.remove("transferCleanupPending")
                            it.put("message", "Não foi possível remover o arquivo parcial. Autorize novamente a pasta e tente remover o registro outra vez.")
                        }
                    }
                    throw IllegalStateException("O arquivo parcial ainda está na pasta; a permissão necessária pode ter sido revogada.")
                }
            }
        }
        db.transaction { connection ->
            val data = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(id)).use {
                check(it.moveToFirst()) { "Download não encontrado" }
                JSONObject(it.getString(0))
            }
            check(data.optString("state") == item.state &&
                data.optString("signature") == item.json.optString("signature") &&
                data.optLong("generation") == item.generation) {
                "A tarefa mudou; atualize a lista antes de remover o registro."
            }
            connection.delete("native_downloads","id=?",arrayOf(id))
        }
        if (!item.json.has(DOWNLOAD_SFTP_SOURCE) && !item.json.hasVerifiedMetalinkOutput()) partial(id).delete()
        LocalActivityLog.record(context, ActivityKind.DOWNLOAD, "Registro de download removido")
    }
    companion object {
        private val transferMaintenanceLocks = Array(64) { Any() }
        private fun <T> withTransferMaintenanceLock(id: String, action: () -> T): T {
            val lock = transferMaintenanceLocks[(id.hashCode() and Int.MAX_VALUE) % transferMaintenanceLocks.size]
            return synchronized(lock) { action() }
        }
        fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

/** Mark pending even before a worker has created and attached its destination URI. */
internal fun JSONObject.canFinishFtpsAttempt(generation: Long, vararg states: String): Boolean =
    !has(DOWNLOAD_SFTP_SOURCE) && ReviewedRemoteSource.FTPS.matchesAttempt(this, generation, *states)

internal fun markDownloadCancelled(row: JSONObject): Boolean {
    if (row.optString("state") in setOf("SAVING", "COMPLETE")) return false
    row.put("state", "CANCELLED").put("speed", 0).put("transferCleanupPending", true)
    if (row.hasReviewedRemoteMarker()) row.remove("secret")
    return true
}

private const val SFTP_QUEUE_ENVELOPE_VERSION = 1

private fun JSONObject.isReviewedSftpRow(): Boolean =
    opt(DOWNLOAD_SFTP_SOURCE) == true && !has(DOWNLOAD_FTPS_SOURCE)

private fun JSONObject.isSameReviewedSftpAttempt(snapshot: DownloadItem): Boolean =
    isReviewedSftpRow() && optLong("generation") == snapshot.generation && optString("state") == snapshot.state &&
        optString("signature") == snapshot.json.optString("signature") &&
        optString("destination") == snapshot.json.optString("destination") &&
        optString("secret") == snapshot.json.optString("secret") &&
        optString("transferUri").isBlank() && optString("output").isBlank()

private fun String.isCanonicalDownloadId(): Boolean =
    runCatching { UUID.fromString(this).toString() == this }.getOrDefault(false)

private fun sftpTreeUri(value: String): Uri? {
    if (value.isBlank() || value.length > 4096 || value.any(Char::isISOControl)) return null
    val uri = Uri.parse(value)
    return uri.takeIf { it.scheme == "content" && !it.authority.isNullOrBlank() &&
        it.userInfo == null && it.query == null && it.fragment == null &&
        DocumentsContract.isTreeUri(it) && it.pathSegments.size == 2 && it.pathSegments[1].isNotBlank() }
}

private fun reviewedSftpSignature(request: SftpQueuedSecret, destination: String): String =
    DownloadStore.digest(("reivex:sftp-destination:v1\u0000" + request.source.queueSignature() + "\u0000" + destination)
        .toByteArray(Charsets.UTF_8))

internal fun downloadSourceSignature(url: String, workspaceId: String, browserProfileBound: Boolean): String =
    if (workspaceId == DEFAULT_BROWSER_PROFILE_ID && !browserProfileBound)
        DownloadStore.digest(url.toByteArray())
    else DownloadStore.digest((url + "\u0000" + workspaceId).toByteArray())

/** Browser cookies are resolved from the encrypted profile reference per URL. */
internal fun downloadHeadersForStorage(
    headers: Map<String, String>,
    browserProfileBound: Boolean,
): Map<String, String> = if (!browserProfileBound) headers.toMap()
    else headers.filterKeys { !it.equals("Cookie", ignoreCase = true) }

private fun validateDownloadWorkspace(context: Context, workspaceId: String, browserProfileBound: Boolean) {
    if (workspaceId == DEFAULT_BROWSER_PROFILE_ID) return
    if (!browserProfileBound || !isProfileId(workspaceId) || BrowserProfileRepository(context).profile(workspaceId) == null)
        throw DownloadSessionUnavailableException()
}

internal interface DownloadSecretCodec {
    fun encrypt(text: String): String
    fun decrypt(text: String): String
}

/** Credential-bearing URLs and headers never appear in logs, WorkData or plaintext preferences. */
internal object DownloadSecrets : DownloadSecretCodec {
    @Synchronized private fun key(): SecretKey {
        val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val currentAlias = "reivex.downloads"
        (store.getKey(currentAlias,null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("reivex.downloads",KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    override fun encrypt(text: String): String {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE,key())
        return Base64.encodeToString(cipher.iv+cipher.doFinal(text.toByteArray(Charsets.UTF_8)),Base64.NO_WRAP)
    }
    override fun decrypt(text: String): String {
        val bytes=Base64.decode(text,Base64.NO_WRAP)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,bytes.copyOfRange(0,12)))
        return String(cipher.doFinal(bytes.copyOfRange(12,bytes.size)),Charsets.UTF_8)
    }
}
